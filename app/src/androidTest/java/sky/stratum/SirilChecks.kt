package sky.stratum

import android.content.Context
import java.io.File
import kotlinx.coroutines.*
import kotlin.math.abs

internal suspend fun sirilChecks(r:Rig,context:Context,report:(String)->Unit){
    check(android.os.Build.HARDWARE.contains("ranchu")&&!r.online&&!r.busy)
    val p=r.deep
    val s=p.siril
    val stamp=System.currentTimeMillis()
    val photos=(1..3).map{i->
        val f=File(r.dir,"S"+stamp+"_"+i.toString().padStart(5,'0')+".fits")
        context.assets.open("field.fits").use{src->f.outputStream().use{src.copyTo(it)}}
        Photo(f.name,f.lastModified(),f.length())
    }
    suspend fun done(){
        withTimeout(150000){while(p.running)delay(80)}
        report(p.status+" · "+s.message+" · "+s.outputs.take(4).map{it.name})
        if(p.status.startsWith("!"))report(s.log.takeLast(1400))
    }
    suspend fun run(script:String){
        s.script=script;p.runSiril();done()
        check(p.status.startsWith("✓"))
        check(s.log.contains("finished successfully"))
    }
    val input=File(r.dir,photos.first().name)
    val original=input.readBytes()
    s.open(photos.take(1))
    run(defaultSsf)
    val result=s.outputs.single{it.name=="result.fit"}
    ScienceFits(input).use{a->ScienceFits(result).use{b->
        check(b.header["BITPIX"]=="-32"&&a.w==b.w&&a.h==b.h)
        var worst=0.0
        for(y in 0 until a.h step 32){
            val src=a.row(y);val dst=b.row(y)
            for(x in src.indices)worst=maxOf(worst,abs(src[x]/131070.0-dst[x]))
        }
        report("PixelMath · normalized max error $worst")
        check(worst<1e-6)
    }}
    s.export(null)
    withTimeout(10000){while(s.exporting)delay(50)}
    check(File(r.dir,s.message.removePrefix("✓ ")).readBytes().contentEquals(result.readBytes()))
    // Use Siril's own Little CMS paths, including a second run with fresh staging.
    run("requires 1.4.5\nload input.fit\nicc_assign srgblinear\nicc_convert_to graysrgb relative\nsave gray_icc")
    check(ScienceFits(s.outputs.single{it.name=="gray_icc.fit"}).use{it.planes==1})
    check(s.log.contains("Color space conversion complete"))
    report("ICC · linear gray to gray sRGB")
    // Exercise astronomical SER through both the CLI and STRATUM's own reader.
    s.open(photos)
    run("requires 1.4.5\nconvert frames -ser -out=process\ncd process\nstack frames sum -out=combined")
    val ser=s.outputs.single{it.extension=="ser"}
    val combined=s.outputs.single{it.name=="combined.fit"}
    ScienceFits(combined).use{check(it.w==1280&&it.h==1024&&it.planes==1)}
    val extracted=java.nio.file.Files.createTempDirectory(r.app.cacheDir.toPath(),"ser-check").toFile()
    try{
        ser.inputStream().use{stream->
            val sequence=SerSequence(stream)
            check(sequence.count==3&&sequence.width==1280&&sequence.height==1024)
            val frames=sequence.extract(extracted,3,3){_,_->}
            check(frames.size==3)
            for(frame in frames)ScienceFits(frame).use{check(it.w==1280&&it.h==1024)}
        }
    }finally{extracted.deleteRecursively()}
    report("SER · 3 FITS converted, stacked and extracted")
    // Optional local RAW sample, never packaged with the app or test APK.
    val raw=File(r.dir,"stratum-raw-check.ARW")
    if(raw.isFile){
        val originalRaw=raw.readBytes()
        val preview=Frame.load(raw)
        s.open(listOf(Photo(raw.name,raw.lastModified(),raw.length())))
        s.mode=SirilSource.FILES
        run("requires 1.4.5\nconvertraw camera -debayer -out=process")
        ScienceFits(s.outputs.single{it.extension=="fit"}).use{
            check(it.w>0&&it.h>0&&it.planes==3&&preview.w>0&&preview.h>0)
            report("RAW · ARW to RGB FITS "+it.w+"x"+it.h)
        }
        check(raw.readBytes().contentEquals(originalRaw))
    }else report("RAW check skipped · no stratum-raw-check.ARW")
    s.open(photos.take(1))
    run("requires 1.4.5\nspcc_list oscsensor")
    report("SPCC "+s.log.takeLast(480))
    r.refresh();p.begin(photos);done();p.select(100)
    s.open();s.mode=SirilSource.RGB
    val rgb=r.app.assets.open("ssf/RGB_Composition.ssf").bufferedReader().use{it.readText()}
    run(rgb+"\nload ../rgb.fit\nicc_assign srgblinear\nicc_convert_to rec2020 perceptual\nsave ../wide_icc")
    check(ScienceFits(s.outputs.single{it.name=="rgb.fit"}).use{it.planes==3})
    check(ScienceFits(s.outputs.single{it.name=="wide_icc.fit"}).use{it.planes==3})
    check(s.log.contains("Color space conversion complete"))
    report("ICC · linear sRGB to Rec. 2020")
    s.mode=SirilSource.PROJECT
    run("requires 1.4.5\ncd lights\nconvert light -out=../process\ncd ../process\nregister light\nstack r_light rej 3 3 -norm=addscale -32b -out=../stack")
    check(ScienceFits(s.outputs.single{it.name=="stack.fit"}).use{it.planes==1})
    val wcs=File(r.dir,"model$stamp.wcs")
    val model=mapOf("CTYPE1" to "RA---TAN-SIP","CTYPE2" to "DEC--TAN-SIP",
        "CRPIX1" to "640.5","CRPIX2" to "512.5","CRVAL1" to "120.0","CRVAL2" to "32.0",
        "CD1_1" to "-0.001","CD1_2" to "0.0","CD2_1" to "0.0","CD2_2" to "0.001",
        "A_ORDER" to "2","B_ORDER" to "2","A_2_0" to "0.000001","B_0_2" to "-0.000001",
        "AP_ORDER" to "2","BP_ORDER" to "2","AP_2_0" to "-0.000001","BP_0_2" to "0.000001")
    writeScience(wcs,1280,1024,1,model){_,_,line->line.fill(0.01f)}
    s.open(photos+Photo(wcs.name,wcs.lastModified(),wcs.length()))
    run("requires 1.4.5\nconvert light -out=process\ncd process\nregister light -disto=file ../"+wcs.name)
    check(s.outputs.count{it.name.startsWith("r_light")&&it.extension=="fit"}==3)
    report("External SIP model · 3 registered frames")
    for(cfa in listOf(false,true)){
        val frames=ScienceFits(input).use{field->
            (0..3).flatMap{k->(1..3).map{i->
                val f=File(r.dir,"Test_"+stamp+"_"+cfa+"_"+k+"_"+i+".fits")
                val tags=mutableMapOf("INSTRUME" to "SC$stamp","OBJECT" to "M31","IMAGETYP" to deepTypes[k],
                    "EXPTIME" to listOf("30","30","0.01","2")[k],"GAIN" to "100","FILTER" to "L","CCD-TEMP" to "-5")
                if(cfa)tags["BAYERPAT"]="RGGB"
                val random=java.util.Random((i+10*k).toLong())
                writeScience(f,800,640,1,tags){_,y,line->
                    val row=field.row(y)
                    for(x in line.indices)line[x]=when(k){
                        0->row[x]/65535f
                        1->0.0005f
                        2->0.0001f
                        else->0.45f+x*0.00001f
                    }+random.nextFloat()*0.00008f
                }
                Photo(f.name,f.lastModified(),f.length())
            }}
        }
        r.refresh();p.begin(frames);done();p.select(100)
        report("Frames "+p.all.groupingBy{it.kind}.eachCount())
        val errors=mutableListOf<String>()
        for(file in r.app.assets.list("ssf").orEmpty().filter {it.startsWith(if(cfa)"OSC_" else "Mono_")}){
            s.mode=SirilSource.PROJECT
            s.script=r.app.assets.open("ssf/$file").bufferedReader().use{it.readText()}
            report(file)
            p.runSiril();done()
            val finals=s.outputs.filter{it.name.startsWith("result_")&&it.extension=="fit"}
            report("Final outputs "+finals.map{it.name})
            if(!p.status.startsWith("✓")||finals.size!=(if("HaOIII" in file)2 else 1))errors+=file
            for(f in finals)ScienceFits(f).use{check(it.row(it.h/2).any{v->v.isFinite()&&v>0f})}
        }
        check(errors.isEmpty()){errors.toString()}
    }
    val history=s.runs.size
    s.script="requires 1.4.5\nload missing.fit"
    p.runSiril();done()
    check(p.status.startsWith("!")&&s.runs.size>history&&result.isFile)
    s.script="requires 1.4.5\ncd lights\nconvert light -out=../process\ncd ../process\n"+"register light\n".repeat(100)
    p.runSiril()
    withTimeout(10000){while(p.running&&(!s.log.contains("Running command")||s.log.contains("missing.fit")))delay(50)}
    check(p.running);p.stop();done()
    check(!s.message.startsWith("!")&&!s.message.startsWith("✓"))
    check(!File(r.app.noBackupFilesDir,"siril-staging").exists())
    check(input.readBytes().contentEquals(original))
    report("Siril checks OK · original retained, no staging left")
}
