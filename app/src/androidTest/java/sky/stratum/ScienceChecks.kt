package sky.stratum

import android.content.Context
import java.io.File
import kotlinx.coroutines.*

internal suspend fun scienceChecks(r:Rig,context:Context,report:(String)->Unit){
    check(android.os.Build.HARDWARE.contains("ranchu")&&!r.online&&!r.busy)
    val p=r.deep
    suspend fun done(){
        withTimeout(100000){while(p.running)delay(50)}
        report(p.status)
        check(!p.status.startsWith("!"))
    }
    fun script(name:String)=r.app.assets.open("ssf/$name.ssf").bufferedReader().use{parseProcessingScript(it.readText())}
    val stamp=System.currentTimeMillis()
    val colors=(1..3).map{i->
        val f=File(r.dir,"C"+stamp+"_"+i.toString().padStart(5,'0')+".fits")
        context.assets.open("field.fits").use{src->f.outputStream().use{src.copyTo(it)}}
        Photo(f.name,f.lastModified(),f.length())
    }
    r.refresh();p.begin(colors);done()
    p.select(100)
    val ref=requireNotNull(p.ref)
    val seq=selectionText(p.group,ref.id).second+"R0 1 1 1 1 1 8 H 1 0 0 0 1 0 0 0 1\n".repeat(3)
    val decoded=selectionFile(seq,p.group)
    p.reference=decoded.reference;p.update(decoded.rows)
    p.integrate(p.plan31(ref,script=ProcessingRecipe(scriptedLights=true)));done()
    check(p.chosen.all{it.fitRef==ref.id&&it.fit?.homography!=null})
    report("SEQ imported matrices retained ×3")
    val stars=ref.photometryStars()
    val ids=stars.indices.filter{stars[it].x in 32.0..1248.0&&stars[it].y in 32.0..992.0}
    val a=ids.first();val b=ids.first{(stars[it]-stars[a]).len>60}
    p.measureCurve(listOf(a,b),5);done()
    check(p.curve!!.points.size==3)
    report(p.curve!!.csv().take(600))
    p.automatic(script("RGB_Composition"));done()
    check(ScienceFits(p.output!!).use{it.planes==3})
    report("RGB script "+p.output!!.name)
    val frames=(0..3).map{k->
        val f=File(r.dir,"N"+stamp+"_$k.fits")
        val headers=mapOf("INSTRUME" to "Bayer$stamp","OBJECT" to "M31","IMAGETYP" to deepTypes[k],
            "EXPTIME" to listOf("30","30","0.01","2")[k],"BAYERPAT" to "RGGB","GAIN" to "100","OFFSET" to "10","FILTER" to "L","CCD-TEMP" to "-5")
        writeScience(f,128,96,1,headers){_,y,line->
            for(x in line.indices)line[x]=listOf(1000f,120f,45f,16000f)[k]+(x+3*y)%17+(if(k==0&&y%2==0&&x%2==0)200f else 0f)
        }
        Photo(f.name,f.lastModified(),f.length())
    }
    r.refresh();p.begin(frames);done()
    p.select(100)
    for(name in listOf("OSC_Extract_Ha","OSC_Extract_HaOIII")){
        val recipe=script(name)
        val plan=p.plan31(requireNotNull(p.ref),script=recipe)
        report("$name · "+plan.picks.keys)
        p.automatic(recipe,plan);done()
        val ha=p.output!!
        check(ha.name.startsWith("Deep-Ha-")&&ScienceFits(ha).use{it.planes==1})
        val oxygen=File(r.dir,ha.name.replace("Deep-Ha-","Deep-OIII-"))
        check(oxygen.exists()==name.endsWith("OIII"))
        report(p.report)
    }
    val tiles=(0..1).map{idx->
        val f=File(r.dir,"T"+stamp+"_$idx.fits")
        val meta=mapOf("CRPIX1" to (48-48*idx).toString(),"CRPIX2" to "40","CTYPE1" to "RA---TAN","CTYPE2" to "DEC--TAN",
            "CRVAL1" to "359.99","CRVAL2" to "22","CDELT1" to "-0.01","CDELT2" to "0.01","IMAGETYP" to "LIGHT")
        writeScience(f,96,80,1,meta){_,y,v->for(x in v.indices)v[x]=100f+idx*10+(x+y)%3}
        Photo(f.name,f.lastModified(),f.length())
    }
    r.refresh();p.begin(tiles);done()
    p.select(100);p.mosaic(20);done()
    check(ScienceFits(p.output!!).use{it.w==144&&it.h==80})
    check(responseGrid(r.app.assets.open("spcc.bin")).size==409)
    report("Mosaic 144 × 80 · 409 curves · SCIENCE325 OK")
}
