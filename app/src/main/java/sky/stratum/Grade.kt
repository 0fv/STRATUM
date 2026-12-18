package sky.stratum

import kotlin.math.*

// Serialized separately from the 0.22 controls, so older edits remain readable.
// Native offsets start at 58. Four 9-node transfer curves follow the controls.
internal data class Grade(val v:List<Double> = defaults){
    companion object {
        fun restore(saved: List<Double>?): Grade = when (saved?.size) {
            defaults.size -> Grade(saved)
            56 -> Grade(saved + defaults.drop(56)) // 0.28 stored everything through RBF smoothness.
            else -> Grade()
        }

        val neutralCurve=List(9){it/8.0}
        val defaults=listOf(
            1.0,0.0,1.0,0.0,0.0, // GHS shape, shadow/highlight transitions, inverse, luma
            2.0, .65,.4,.22,.12,.05, // scale count and independent soft thresholds
            .0,.0,.0,.0,.0, // independent detail gains
            .0,2.5,8.0 // CLAHE strength, clip limit, grid
        )+List(4){neutralCurve}.flatten()+listOf(
            .5, // 55: RBF smoothness
            0.0, // 56: background extraction division mode (0=sub, 1=div)
            0.0, // 57: SCNR preserve lightness (0=off, 1=on)
            1.0,1.0,1.0,1.0,1.0,1.0 // 58..63: 6-band per-hue saturation (R,Y,G,C,B,M)
        )
    }
    fun at(i:Int)=v.getOrElse(i){defaults[i]}
    fun set(i:Int,d:Double)=copy(v=MutableList(max(v.size,defaults.size)){k->v.getOrElse(k){defaults[k]}}.apply {set(i,d)})
    fun curve(c:Int)=v.subList(19+c*9,28+c*9)
    fun withCurve(c:Int,points:List<Double>)=copy(v=v.toMutableList().apply {
        points.forEachIndexed {i,y->set(19+c*9+i,y.coerceIn(0.0,1.0))}
    })
}

// Thin-plate spline with affine side constraints. Evaluate a coarse uniform
// field once; all viewports, zoom levels and export strips interpolate that field.
internal fun thinPlate(rows:List<DoubleArray>,smooth:Double,neutral:Boolean,bg:Double):DoubleArray {
    val count=rows.size
    require(count in 3..192){"RBF · 3–192"}
    val n=count+3
    fun kernel(x:Double,y:Double):Double{
        val r2=x*x+y*y
        return if(r2<1e-16)0.0 else .5*r2*ln(r2)
    }
    val a=Array(n){DoubleArray(n+3)}
    val lambda=.0001*10.0.pow((smooth-.5)*6)
    for(i in rows.indices){
        val p=rows[i]
        for(j in rows.indices)a[i][j]=if(i==j)lambda else kernel(p[1]-rows[j][1],p[2]-rows[j][2])
        for(j in 0..2){
            a[i][count+j]=p[j];a[count+j][i]=p[j];a[i][n+j]=p[10+j]
        }
    }
    for(i in 0 until n){
        val pivot=(i until n).maxBy {abs(a[it][i])}
        val temp=a[i];a[i]=a[pivot];a[pivot]=temp
        val d=a[i][i]
        require(abs(d)>1e-12){"RBF · sample geometry"}
        for(j in i until n+3)a[i][j]/=d
        for(k in 0 until n)if(k!=i){
            val mult=a[k][i]
            for(j in i until n+3)a[k][j]-=a[i][j]*mult
        }
    }
    val offsets=List(3){c->if(neutral)bg else rows.map {it[10+c]}.median()}
    val field=DoubleArray(65*65*3)
    for(j in 0..64)for(i in 0..64){
        val x=i/32.0-1;val y=j/32.0-1
        val index=3*(65*j+i)
        for(c in 0..2)field[index+c]=a[count][n+c]+x*a[count+1][n+c]+y*a[count+2][n+c]-offsets[c]
        for(k in 0 until count){
            val r=kernel(x-rows[k][1],y-rows[k][2])
            for(c in 0..2)field[index+c]+=r*a[k][n+c]
        }
    }
    return field
}

internal fun reliability(values:List<Triple<Double,Double,Int>>,mode:Int):List<Double>{
    if(mode==0||values.isEmpty())return List(values.size){1.0}
    fun relative(v:List<Double>):List<Double>{
        val median=v.filter {it.isFinite()&&it>0}.takeIf {it.isNotEmpty()}?.median()?:1.0
        return v.map {if(it.isFinite()&&it>0)(it/median).coerceIn(.25,4.0) else 1.0}
    }
    val f=relative(values.map {it.first});val noise=relative(values.map {it.second})
    val stars=relative(values.map {it.third.toDouble()})
    return values.indices.map {i->
        when(mode){
            1->1/(f[i]*f[i])
            2->1/(noise[i]*noise[i])
            3->stars[i]
            else->sqrt(stars[i])/(f[i]*f[i]*noise[i]*noise[i])
        }.coerceIn(.1,10.0)
    }
}
