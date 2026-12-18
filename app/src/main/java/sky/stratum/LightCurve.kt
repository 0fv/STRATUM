package sky.stratum

import java.io.File
import java.time.Instant
import kotlin.math.*

internal data class FluxPoint(val name:String,val mid:Long,val target:Double,val refs:List<Double>,val delta:Double,val error:Double,val fallback:Boolean)
internal data class LightCurve(val points:List<FluxPoint>,val skipped:List<String>,val radius:Int,val selection:List<Int> = emptyList()){
    fun csv()=buildString{
        val count=points.first().refs.size
        appendLine("file,utc_mid,jd_utc,time_source,radius_px,target_flux,"+(1..count).joinToString(","){"ref_"+it}+",delta_mag,sky_noise_mag")
        for(p in points){
            val name=p.name.let{if(it.firstOrNull() in listOf('=','+','-','@'))"'"+it else it}.replace("\"","\"\"")
            appendLine("\"$name\","+Instant.ofEpochMilli(p.mid)+","+(2440587.5+p.mid/86400000.0)+","+
                (if(p.fallback)"file_time" else "DATE-OBS")+",$radius,"+p.target+","+p.refs.joinToString(",")+","+p.delta+","+p.error)
        }
    }
}

internal fun ScienceFits.aperture(star:Star,radius:Int):Pair<Double,Double>{
    require(radius in 2..40)
    val outer=radius*3
    val x=star.x.roundToInt();val y=star.y.roundToInt()
    require(x-outer>=0&&y-outer>=0&&x+outer<w&&y+outer<h){"aperture · edge"}
    var sum=0.0;var count=0
    val sky=ArrayList<Double>()
    for(j in y-outer..y+outer){
        val row=row(j,if(planes==3)1 else 0)
        for(i in x-outer..x+outer){
            val d=(j-star.y).pow(2)+(i-star.x).pow(2)
            val sample=row[i].toDouble()
            if(d<=radius*radius){
                require(sample.isFinite()){"aperture · NaN"}
                sum+=sample;count++
            }else if(d>=4*radius*radius&&d<=outer*outer&&sample.isFinite())sky+=sample
        }
    }
    require(sky.size>count){"sky"}
    val bg=sky.median()
    val flux=sum-bg*count
    require(flux>0){"flux ≤ 0"}
    val noise=1.4826*sky.map{abs(it-bg)}.median()*sqrt(count*(1.0+count.toDouble()/sky.size))
    return flux to noise
}

internal fun curvePoint(file:File,positions:List<Star>,radius:Int,time:Long,exposure:Double):FluxPoint=ScienceFits(file).use{src->
    require(positions.size in 2..11)
    val date=src.header["DATE-OBS"]
    val mid=if(date==null)time else cometTime(date)+(exposure*500).roundToLong()
    val measurements=positions.map{src.aperture(it,radius)}
    val target=measurements.first()
    val refs=measurements.drop(1)
    val sum=refs.sumOf{it.first}
    // Ensemble comparison magnitude relative to the mean comparison flux.
    val error=2.5/ln(10.0)*hypot(target.second/target.first,sqrt(refs.sumOf{it.second*it.second})/sum)
    FluxPoint(file.name,mid,target.first,refs.map{it.first},-2.5*log10(target.first*refs.size/sum),error,date==null)
}

internal fun Shot.photometryStars()=stars.map{Star((it.x+.5)*bin-.5,(it.y+.5)*bin-.5)}

