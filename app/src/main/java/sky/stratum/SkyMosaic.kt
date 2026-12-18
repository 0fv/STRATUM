package sky.stratum

import java.io.File
import kotlin.math.*

// TAN plane with optional forward SIP coefficients. FITS CRPIX is one-based.
internal class TangentTile(private val keys:Map<String,String>){
    private fun number(k:String)=keys[k]?.replace('D','E')?.toDoubleOrNull()?.takeIf{it.isFinite()}?:error("WCS · $k")
    private val sip=keys["CTYPE1"]=="RA---TAN-SIP"
    private val origin=referenceCenter("",if(sip)keys+mapOf("CTYPE1" to "RA---TAN","CTYPE2" to "DEC--TAN")else keys)
    private val ra=number("CRVAL1")*rad;private val dec=number("CRVAL2")*rad
    private val cx=number("CRPIX1")-1;private val cy=number("CRPIX2")-1
    private val cd=keys.keys.any{it.startsWith("CD1_")||it.startsWith("CD2_")}
    private fun axis(i:Int,j:Int):Double{
        val key=(if(cd)"CD" else "PC")+i+"_"+j
        val v=if(key in keys)number(key) else if(!cd&&i==j)1.0 else 0.0
        return v*rad*if(cd)1.0 else number("CDELT$i")
    }
    private val a=axis(1,1);private val b=axis(1,2);private val c=axis(2,1);private val d=axis(2,2)
    private val det=a*d-b*c
    private class Term(val x:Int,val y:Int,val v:Double)
    private fun poly(k:String):List<Term>{
        if(!sip)return emptyList()
        val order=number(k+"_ORDER").toInt()
        require(order in 2..9){"SIP · order"}
        return buildList{for(i in 0..order)for(j in 0..order-i){
            val key=k+"_"+i+"_"+j
            if(key in keys)add(Term(i,j,number(key)))
        }}
    }
    private val u=poly("A");private val v=poly("B")
    private fun List<Term>.value(x:Double,y:Double)=sumOf{it.v*x.pow(it.x)*y.pow(it.y)}
    init{
        require(abs(det)>1e-20&&keys["CTYPE2"]==(if(sip)"DEC--TAN-SIP" else "DEC--TAN")&&
            keys.keys.none{it.startsWith("PV1_")||it.startsWith("PV2_")||it.startsWith("CPDIS")}&&
            (cd||"CROTA2" !in keys&&"CROTA1" !in keys)){"WCS · CD / TAN-SIP"}
    }
    fun output(left:Int,top:Int)=mapOf("CTYPE1" to "RA---TAN","CTYPE2" to "DEC--TAN",
        "CRVAL1" to (ra/rad).toString(),"CRVAL2" to (dec/rad).toString(),
        "CRPIX1" to (cx+1-left).toString(),"CRPIX2" to (cy+1-top).toString(),
        "CD1_1" to (a/rad).toString(),"CD1_2" to (b/rad).toString(),
        "CD2_1" to (c/rad).toString(),"CD2_2" to (d/rad).toString(),
        "RADESYS" to (keys["RADESYS"]?:"ICRS"),"IMAGETYP" to "LIGHT")
    // Rotate tangent-plane basis vectors once per pair, including RA wrap.
    fun projection(to:TangentTile):(Double,Double,DoubleArray)->Boolean{
        val cr=cos(ra-to.ra);val sr=sin(ra-to.ra)
        val s=sin(dec);val t=sin(to.dec);val q=cos(dec);val r=cos(to.dec)
        return project@{x,y,out->
            val i=x-cx;val j=y-cy
            val dx=if(sip)i+u.value(i,j)else i;val dy=if(sip)j+v.value(i,j)else j
            val e=a*dx+b*dy;val n=c*dx+d*dy
            val z=(q-n*s)*cr-e*sr
            val denominator=r*z+t*(s+n*q)
            if(denominator<=1e-6)return@project false
            val east=((q-n*s)*sr+e*cr)/denominator
            val north=(r*(s+n*q)-t*z)/denominator
            val px=(to.d*east-to.b*north)/to.det
            val py=(to.a*north-to.c*east)/to.det
            var xx=px;var yy=py
            if(to.sip)for(step in 0..15){
                val nx=px-to.u.value(xx,yy);val ny=py-to.v.value(xx,yy)
                val delta=abs(nx-xx)+abs(ny-yy)
                xx=nx;yy=ny
                if(delta<1e-5)break
                if(step==15||!delta.isFinite())return@project false
            }
            out[0]=xx+to.cx;out[1]=yy+to.cy
            out[0].isFinite()&&out[1].isFinite()
        }
    }
}

internal fun makeMosaic(files:List<File>,out:File,feather:Int,tick:(Double)->Unit){
    require(files.size in 1..32 && feather in 1..2048)
    val images=mutableListOf<ScienceFits>()
    try{
        for(file in files)images+=ScienceFits(file)
        val first=images.first()
        require(images.all{it.planes==first.planes&&it.header["BAYERPAT"].isNullOrBlank()}){"TAN · mono / RGB"}
        val tiles=images.map{TangentTile(it.header)}
        val reference=TangentTile(first.header.filterKeys{it!="A_ORDER"&&it!="B_ORDER"}+tiles.first().output(0,0))
        val p=DoubleArray(2)
        var l=Double.POSITIVE_INFINITY;var t=l;var r=-l;var b=-l
        for((idx,img) in images.withIndex()){
            val project=tiles[idx].projection(reference)
            for(j in 0..128)for(side in 0..3){
                val x=(img.w-1)*(if(side<2)j/128.0 else (side-2).toDouble())
                val y=(img.h-1)*(if(side>=2)j/128.0 else side.toDouble())
                require(project(x,y,p)&&abs(p[0])<1e6&&abs(p[1])<1e6){"WCS · field"}
                l=min(l,p[0]);t=min(t,p[1]);r=max(r,p[0]);b=max(b,p[1])
            }
        }
        val left=floor(l+1e-6).toInt();val top=floor(t+1e-6).toInt()
        val w=ceil(r-1e-6).toInt()-left+1;val h=ceil(b-1e-6).toInt()-top+1
        require(w in 1..65536&&h in 1..65536&&w.toLong()*h<=128000000){"Mosaic · 128 MP"}
        val project=tiles.map{reference.projection(it)}
        val sums=DoubleArray(w);val weights=DoubleArray(w)
        writeScience(out,w,h,first.planes,reference.output(left,top)+("NTILES" to files.size.toString())){k,y,line->
            tick((k+y.toDouble()/h)/first.planes)
            sums.fill(0.0);weights.fill(0.0)
            for((idx,img) in images.withIndex()){
                val map=project[idx]
                for(x in line.indices){
                    if(!map((x+left).toDouble(),(y+top).toDouble(),p))continue
                    if(p[0]<-1e-5||p[1]<-1e-5||p[0]>img.w-1+1e-5||p[1]>img.h-1+1e-5)continue
                    val a=p[0].coerceIn(0.0,img.w-1.0);val b0=p[1].coerceIn(0.0,img.h-1.0)
                    val i=a.toInt();val j=b0.toInt();val ii=min(i+1,img.w-1)
                    val fx=a-i;val fy=b0-j
                    val row=img.row(j,k);val next=img.row(min(j+1,img.h-1),k)
                    val v=(1-fy)*((1-fx)*row[i]+fx*row[ii])+fy*((1-fx)*next[i]+fx*next[ii])
                    if(!v.isFinite())continue
                    val weight=min(feather.toDouble(),min(min(a+1,img.w-a),min(b0+1,img.h-b0)))
                    weights[x]+=weight;sums[x]+=weight*v
                }
            }
            for(x in line.indices)line[x]=if(weights[x]>0)(sums[x]/weights[x]).toFloat() else 0f
        }
    }finally{images.forEach{it.close()}}
}
