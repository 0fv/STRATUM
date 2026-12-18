package sky.stratum

import kotlin.math.*

// Accept a solved tangent plane. Never silently treat an unsolved mount
// coordinate, decimal OBJCTRA or a path in desktop XML as a WCS centre.
internal fun referenceCenter(name:String,h:Map<String,String>):Target{
    fun number(key:String)=h[key]?.replace('D','E')?.toDoubleOrNull()?.takeIf {it.isFinite()}?:error("WCS · $key")
    require(h["CTYPE1"]=="RA---TAN"&&h["CTYPE2"]=="DEC--TAN"&&
        h["RADESYS"].orEmpty().uppercase() in listOf("","ICRS","FK5") &&
        (h["EQUINOX"]==null||number("EQUINOX")==2000.0) &&
        listOf("CUNIT1","CUNIT2").all {h[it].orEmpty().lowercase() in listOf("","deg","degree")}){"WCS · J2000 TAN"}
    val origin=Target(name,number("CRVAL1"),number("CRVAL2"))
    require(origin.ra in 0.0..360.0&&origin.dec in -90.0..90.0)
    val dx=(number("NAXIS1")+1)*.5-number("CRPIX1")
    val dy=(number("NAXIS2")+1)*.5-number("CRPIX2")
    if(dx==0.0&&dy==0.0)return origin
    fun cd(i:Int,j:Int):Double {
        val key="CD${i}_$j"
        if(h.keys.any {it.startsWith("CD1_")||it.startsWith("CD2_")})return if(key in h)number(key) else 0.0
        require("CROTA2" !in h && "CROTA1" !in h){"WCS · CROTA"}
        val pc="PC${i}_$j"
        return number("CDELT$i")*(if(pc in h)number(pc) else if(i==j)1.0 else 0.0)
    }
    val a=cd(1,1);val b=cd(1,2);val c=cd(2,1);val d=cd(2,2)
    require(abs(a*d-b*c)>1e-16){"WCS · CD"}
    val x=(a*dx+b*dy)*rad;val y=(c*dx+d*dy)*rad
    require(hypot(x,y)<1.0){"WCS · field"}
    return Chart(origin).offset(x,y,name)
}
