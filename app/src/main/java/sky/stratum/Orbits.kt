package sky.stratum

import java.time.*
import kotlin.math.*

private fun Ray.asTarget(name:String)=Target(name,(atan2(y,x)/rad).mod(360.0),alt)
private val pole=Ray(0.0,0.0,1.0)
private val xAxis=Ray(1.0,0.0,0.0)

data class SmallBody(val name:String,val epoch:Double,val q:Double,val e:Double,val incl:Double,
                     val peri:Double,val node:Double,val tp:Double) {
    init {
        require(name.isNotBlank() && name.length<=150 && q in .000001..10000.0 && e in 0.0..100.0 &&
            incl in 0.0..180.0 && abs(peri)<=720 && abs(node)<=720 && tp.isFinite() && epoch.isFinite())
    }
    fun heliocentric(time:Double):Ray {
        val dt=(time-tp)*.01720209895
        fun root(l:Double,h:Double,func:(Double)->Double):Double {
            var lo=l;var hi=h
            repeat(54) {
                val mid=(lo+hi)*.5
                if(func(mid)>0)hi=mid else lo=mid
            }
            return (lo+hi)*.5
        }
        val plane=when {
            e<1.0 -> {
                val a=q/(1-e)
                val mean=(dt/a.pow(1.5)+PI).mod(2*PI)-PI
                val u=root(-PI,PI){ it-e*sin(it)-mean }
                Ray(a*(cos(u)-e),a*sqrt(1-e*e)*sin(u),0.0)
            }
            e>1.0 -> {
                val a=q/(e-1)
                val mean=dt/a.pow(1.5)
                val u=root(-60.0,60.0){ e*sinh(it)-it-mean }
                Ray(a*(e-cosh(u)),a*sqrt(e*e-1)*sinh(u),0.0)
            }
            else -> {
                val u=2*sinh(asinh(1.5*dt/sqrt(2*q*q*q))/3)
                Ray(q*(1-u*u),2*q*u,0.0)
            }
        }
        return plane.rotate(pole,peri).rotate(xAxis,incl).rotate(pole,node).rotate(xAxis,23.439291111)
    }
    fun position(ms:Long):Target {
        val data=requireNotNull(Native.earth(jd(ms)))
        val earth=Ray(data[0],data[1],data[2])
        var relative=heliocentric(data[3])-earth
        repeat(2) { relative=heliocentric(data[3]-relative.norm/173.1446327)-earth }
        return relative.unit().asTarget(name)
    }
    companion object {
        fun parse(row:String):SmallBody {
            val fields=row.split('\t')
            require(fields.size==8)
            val v=fields.drop(1).map { it.toDouble() }
            return SmallBody(fields[0],v[0],v[1],v[2],v[3],v[4],v[5],v[6])
        }
    }
}

data class OrbitalElements(val name:String,val values:DoubleArray,val tle:String?) {
    init {
        require(name.isNotBlank() && name.length<=150 && name.none { it.isISOControl() })
        require(values.size==8 && values.all { it.isFinite() } &&
            values[0] in 2435000.0..2500000.0 && abs(values[1])<=10 &&
            values[2] in 0.0..180.0 && values[3] in 0.0..360.0 &&
            values[4]>=0.0 && values[4]<1 && values[5] in 0.0..360.0 && values[6] in 0.0..360.0 && values[7] in .05..18.0)
    }
    fun age(ms:Long)=jd(ms)-values[0]
    fun topocentric(ms:Long,lat:Double,lon:Double,height:Double=0.0):Target {
        require(lat in -90.0..90.0 && lon in -180.0..180.0 && height in -500.0..9000.0)
        val p=requireNotNull(Native.teme(values,jd(ms))) { "SGP4 · epoch / orbit" }
        val s=sin(lat*rad)
        val th=Target("",0.0,0.0).ha(lon,ms)*rad
        val ecc2=.00669437999014
        val c=6378.137/sqrt(1-ecc2*s*s)
        val r=(c+height*.001)*cos(lat*rad)
        return Ray(p[0]-r*cos(th),p[1]-r*sin(th),p[2]-(c*(1-ecc2)+height*.001)*s).asTarget(name)
    }
}
fun readTle(text:String):List<OrbitalElements> {
    val lines=text.lineSequence().map { it.trimEnd() }.filter { it.isNotBlank() && !it.startsWith("#") }.toList()
    fun good(s:String)=s.length==69 && s.all { it.code in 32..126 } &&
        s.take(68).sumOf { it.digitToIntOrNull()?:if(it=='-')1 else 0 }%10==s.last().digitToIntOrNull()
    val out=mutableListOf<OrbitalElements>()
    var i=0
    while(i<lines.size) {
        val title=if(lines[i].startsWith("1 "))"" else lines[i++].removePrefix("0 ").trim()
        require(i+1<lines.size) { "TLE · line "+(i+1) }
        val a=lines[i++];val b=lines[i++]
        require(a.startsWith("1 ") && b.startsWith("2 ") && good(a) && good(b) && a.substring(2,7)==b.substring(2,7)) { "TLE · checksum / ID · $i" }
        val name=title.ifEmpty { "NORAD "+a.substring(2,7) }
        val y=a.substring(18,20).toInt()
        val year=if(y>=57)y+1900 else y+2000
        val day=a.substring(20,32).toDouble()
        require(day>=1 && day<Year.of(year).length()+1)
        val epoch=2440587.5+LocalDate.of(year,1,1).toEpochDay()+day-1
        val drag=a.substring(53,59).trim().toDouble()*1e-5*10.0.pow(a.substring(59,61).trim().toInt())
        val v=doubleArrayOf(epoch,drag,b.substring(8,16).toDouble(),b.substring(17,25).toDouble(),
            b.substring(26,33).toInt()*1e-7,b.substring(34,42).toDouble(),b.substring(43,51).toDouble(),b.substring(52,63).toDouble())
        out.add(OrbitalElements(name,v,"$name\n$a\n$b"))
        require(out.size<=30000)
    }
    return out.also { require(it.isNotEmpty()) }
}

data class Pass(val start:Long,val end:Long,val peak:Double)
fun passes(start:Long,length:Long=86400000,step:Long=15000,height:(Long)->Double):List<Pass> {
    require(step>=1000 && length in step..172800000L)
    var first:Long?=null
    var peak=0.0
    val intervals=mutableListOf<Pass>()
    for(ms in start..start+length step step) {
        val alt=height(ms)
        if(alt>0) {
            if(first==null)first=ms
            peak=max(peak,alt)
        } else if(first!=null) {
            intervals.add(Pass(first,ms-step,peak));first=null;peak=0.0
        }
    }
    if(first!=null)intervals.add(Pass(first,start+length,peak))
    return intervals
}

fun OrbitalElements.safeWindow(pass:Pass,site:Limits,height:Double,now:Long):Pass? {
    if(tle==null || abs(age(now))>7 || abs(age(pass.end))>7)return null
    val start=max(now+30000,pass.start)
    if(start+30000>pass.end || start-now>900000)return null
    var sun=solarSystem(start)[0].date(start)
    var best:Pass?=null
    var from:Long?=null
    var peak=0.0
    for(t in start..minOf(pass.end,start+1800000L) step 1000L) {
        val p=topocentric(t,site.lat,site.lon,height)
        if((t-start)%60000L==0L)sun=solarSystem(t)[0].date(t)
        val alt=p.alt(site.lat,site.lon,t)
        if(site.reject(p,t)==null && p.distance(sun)>16 && alt<85) {
            val begin=from?:t
            from=begin
            peak=max(alt,peak)
            if(t-begin>=30000 && t-begin>(best?.let { it.end-it.start }?:0))best=Pass(begin,t,peak)
        } else { from=null;peak=0.0 }
    }
    return best
}
