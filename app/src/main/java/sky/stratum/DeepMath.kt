package sky.stratum

import kotlin.math.*

internal data class Fit(val model:Registration,val rms:Double,val hits:Int,val homography:DoubleArray?=null) {
    fun map(p:Star)=homography?.let { mapHomography(it,p) }?:model.map(p)
    fun matrix()=homography?.toList()?:with(model){listOf(a,-b,x,b,a,y,0.0,0.0)}
}

// Solve 8-DOF planar homography (x,y) -> ((h0x+h1y+h2)/(h6x+h7y+1), (h3x+h4y+h5)/(h6x+h7y+1))
// via least squares normal equations on matched star centroids.
internal fun solveHomography(pairs: List<Pair<Star, Star>>): DoubleArray? {
    if (pairs.size < 8) return null
    val a = Array(8) { DoubleArray(9) }
    for ((p, q) in pairs) {
        val x = p.x; val y = p.y; val u = q.x; val v = q.y
        val r1 = doubleArrayOf(x, y, 1.0, 0.0, 0.0, 0.0, -u * x, -u * y, u)
        val r2 = doubleArrayOf(0.0, 0.0, 0.0, x, y, 1.0, -v * x, -v * y, v)
        for (i in 0..7) for (j in 0..8) {
            a[i][j] += r1[i] * r1[j] + r2[i] * r2[j]
        }
    }
    for (i in 0..7) {
        var piv = i
        for (r in i + 1..7) if (abs(a[r][i]) > abs(a[piv][i])) piv = r
        if (abs(a[piv][i]) < 1e-12) return null
        val tmp = a[i]; a[i] = a[piv]; a[piv] = tmp
        val d = a[i][i]
        for (j in i..8) a[i][j] /= d
        for (r in 0..7) if (r != i) {
            val f = a[r][i]
            for (j in i..8) a[r][j] -= f * a[i][j]
        }
    }
    val h = DoubleArray(8) { a[it][8] }
    if (h.any { !it.isFinite() }) return null
    val scale = pairs.maxOf { max(abs(it.first.x), abs(it.first.y)) }.coerceAtLeast(1.0)
    if (abs(h[6]) * scale + abs(h[7]) * scale > 0.08) return null
    return h
}

internal fun mapHomography(h: DoubleArray, p: Star): Star {
    val d = h[6] * p.x + h[7] * p.y + 1.0
    return Star((h[0] * p.x + h[1] * p.y + h[2]) / d, (h[3] * p.x + h[4] * p.y + h[5]) / d)
}

// Match bright-star pairs on the proxy. Refine robustly from full-size centroids.
internal fun alignDeep(base:List<Star>,other:List<Star>,fine:List<Star>,target:List<Star>,bin:Double):Fit {
    require(min(base.size,other.size)>=5) { "★ < 5" }
    fun pair(a:Star,b:Star,c:Star,d:Star):Registration? {
        val u=b-a;val v=d-c
        if(u.len<12 || abs(v.len/u.len-1)>.035)return null
        val norm=u.x*u.x+u.y*u.y
        val x=(u.x*v.x+u.y*v.y)/norm;val y=(u.x*v.y-u.y*v.x)/norm
        return Registration(x,y,c.x-x*a.x+y*a.y,c.y-y*a.x-x*a.y)
    }
    fun match(model:Registration,left:List<Star>,right:List<Star>,limit:Double):List<Pair<Star,Star>> {
        val taken=BooleanArray(right.size)
        val pairs=ArrayList<Pair<Star,Star>>()
        for(p in left){
            val q=model.map(p)
            var best=limit*limit;var id=-1
            for(j in right.indices)if(!taken[j]){
                val x=q.x-right[j].x;val y=q.y-right[j].y;val d=x*x+y*y
                if(d<best){id=j;best=d}
            }
            if(id>=0){taken[id]=true;pairs.add(p to right[id])}
        }
        return pairs
    }
    fun solve(pairs:List<Pair<Star,Star>>):Registration {
        require(pairs.size>=5) { "Registration · "+pairs.size }
        val x=pairs.map { it.first.x }.average();val y=pairs.map { it.first.y }.average()
        val u=pairs.map { it.second.x }.average();val v=pairs.map { it.second.y }.average()
        val norm=pairs.sumOf { (p,_)->(p.x-x).pow(2)+(p.y-y).pow(2) }
        val a=pairs.sumOf { (p,q)->(p.x-x)*(q.x-u)+(p.y-y)*(q.y-v) }/norm
        val b=pairs.sumOf { (p,q)->(p.x-x)*(q.y-v)-(p.y-y)*(q.x-u) }/norm
        require(abs(hypot(a,b)-1)<.04)
        return Registration(a,b,u-a*x+b*y,v-b*x-a*y)
    }
    var best=Registration()
    val l=base.take(24);val r=other.take(40)
    var hits=match(best,l,r,2.0).size
    if(hits<l.size*.8)search@for(i in 0 until min(l.size,10))for(j in i+1 until min(l.size,15))
        for(c in r.take(22))for(d in r){
            val m=pair(l[i],l[j],c,d)?:continue
            val score=match(m,l,r,2.0).size
            if(score>hits){best=m;hits=score}
            if(hits>=l.size*.85)break@search
        }
    for(limit in listOf(2.5,1.6,1.0))best=solve(match(best,base,other,limit))
    val m=best.native(bin)
    var native=Registration(m[0],m[1],m[2],m[3])
    var matches=match(native,fine,target,max(3.0,bin*1.5))
    require(matches.size>=5){"★ ROI < 5"}
    val rng=kotlin.random.Random(22)
    var inliers=match(native,fine,target,1.25)
    repeat(96){
        val (a,c)=matches.random(rng);val (b,d)=matches.random(rng)
        val guess=pair(a,b,c,d)?:return@repeat
        val good=matches.filter { (p,q)->(guess.map(p)-q).len<1.25 }
        if(good.size>inliers.size)inliers=good
    }
    native=solve(inliers)
    for(limit in listOf(1.25,.9,.65)){
        matches=match(native,fine,target,limit)
        if(matches.size>=max(5,inliers.size/2)){native=solve(matches);inliers=matches}
    }
    val simRms = sqrt(inliers.map { (p,q)->(native.map(p)-q).len.pow(2) }.average())
    val h = solveHomography(inliers)?.takeIf { cand ->
        val hRms = sqrt(inliers.map { (p, q) -> (mapHomography(cand, p) - q).len.pow(2) }.average())
        hRms.isFinite() && hRms < simRms * 0.92
    }
    val finalRms = if (h != null) sqrt(inliers.map { (p, q) -> (mapHomography(h, p) - q).len.pow(2) }.average()) else simRms
    return Fit(native, finalRms, inliers.size, h)
}

internal data class Edit(val values:List<Double> = defaults,val points:List<Int> = emptyList(),val order:Int=0,val neutral:Boolean=true,val grade:Grade=Grade()){
    companion object {
        // Black (sigma), white multiplier, midtone, D, stretch, GHS pivot,
        // RGB, saturation, SCNR, wavelets, star guard, crop/rotation/reflections.
        val defaults=listOf(-1.7,1.0,.55,8.0,1.0,.08,1.0,1.0,1.0,1.0,0.0,.64,0.0,0.0,1.0,0.0,0.0,1.0,1.0,0.0,0.0,0.0)
    }
    fun set(i:Int,v:Double)=copy(values=values.toMutableList().apply { this[i]=v })
    fun preset(n:Int):Edit {
        val e=copy(values=defaults.take(15)+values.drop(15),grade=Grade())
        return when(n){
            1->e.set(3,18.0).set(9,1.32).set(10,.25).set(11,.38).set(13,.15)
            2->e.set(3,12.0).set(4,2.0).set(9,1.16).set(11,.23).set(12,.14).set(13,.32)
            else->e
        }
    }
}
internal class SkySamples(val frame:Frame) {
    private val samples=HashMap<Int,DoubleArray>()
    private val f=frame
    private fun basis(x:Double,y:Double)=doubleArrayOf(1.0,x,y,x*x,x*y,y*y,x*x*x,x*x*y,x*y*y,y*y*y)
    @Synchronized private fun sample(id:Int):DoubleArray=samples.getOrPut(id){
        val x=(id%1000+.5)/1000;val y=(id/1000+.5)/1000
        val w=f.w;val h=f.h
        val cx=(x*w).toInt();val cy=(y*h).toInt()
        val a=Array(3){mutableListOf<Double>()}
        for(j in max(0,cy-5)..min(h-1,cy+5))for(i in max(0,cx-5)..min(w-1,cx+5)){
            val k=j*w+i
            for(c in 0..2)a[c].add(f.data[if(f.color)4+w*h+3*k+c else 4+k].toDouble())
        }
        basis(x*2-1,y*2-1)+DoubleArray(3){a[it].median()}
    }
    val automatic by lazy {
        buildList {
            for(y in 0..8)for(x in 0..11){
                val id=(55+y*111)*1000+42+x*83
                val s=sample(id);val lum=.2126*s[10]+.7152*s[11]+.0722*s[12]
                if(lum in f.bg-2*f.sigma..f.bg+1.6*f.sigma)add(id)
            }
        }
    }
    private var rbfKey:Triple<List<Int>,Double,Boolean>?=null
    private var rbf:DoubleArray?=null
    private val thumbnail by lazy {
        DoubleArray(256*256*3){i->
            val x=(i/3%256+.5)*f.w/256;val y=(i/3/256+.5)*f.h/256
            val index=y.toInt()*f.w+x.toInt()
            val offset=if(f.color)f.w*f.h+3*index+i%3 else index
            f.data[4+offset].toDouble().takeIf {it.isFinite()}?:f.bg
        }
    }
    // Remove each channel's DC pedestal on the preview copy. A shared
    // contrast scale keeps the relative strength of colour gradients.
    private fun modelView(a:DoubleArray) {
        val mesh=a[113]==65.0
        var spread=max(1e-6,f.sigma*.05)
        for(c in 0..2){
            val offset=22+10*c
            val values=DoubleArray(65*65){i->
                if(mesh)a[115+3*i+c] else{
                    val b=basis(i%65/32.0-1,i/65/32.0-1)
                    b.indices.sumOf {b[it]*a[offset+it]}
                }
            }
            values.sort()
            val center=values[values.size/2]
            spread=maxOf(spread,center-values[42],values[values.size-43]-center)
            if(mesh)for(i in values.indices)a[115+3*i+c]-=center else a[offset]-=center
        }
        a[0]=0.0;a[1]=spread*3.5
    }
    @Synchronized fun options(edit:Edit,skyOnly:Boolean=false):DoubleArray {
        val gObj=edit.grade
        val grade=gObj.v
        val field=if(edit.order==4)65*65*3 else 0
        val histSize=if(grade[16]>0)256*256*3 else 0
        val bgDiv=if(edit.order>0 && gObj.at(56)>0) 1.0 else 0.0
        val scnrPres=if(gObj.at(57)>0) 1.0 else 0.0
        val hueSat=DoubleArray(6){gObj.at(58+it)}
        val hasTail=bgDiv!=0.0 || scnrPres!=0.0 || hueSat.any { abs(it-1.0)>1e-4 }
        val a=DoubleArray(115+field+histSize+(if(hasTail)9 else 0))
        for(i in 0 until 55)a[58+i]=grade[i]
        if(histSize>0)thumbnail.copyInto(a,115+field)
        if(hasTail){
            val tail=115+field+histSize
            a[tail]=bgDiv
            a[tail+1]=scnrPres
            for(k in 0..5)a[tail+2+k]=hueSat[k]
            a[tail+8]=max(1e-4,f.bg)
        }
        if(skyOnly)a[114]=1.0
        edit.values.forEachIndexed { i,v->a[i]=v }
        a[0]=f.bg+a[0]*f.sigma
        a[1]=max(a[0]+1e-8,f.bg+max(32*f.sigma,f.whitePoint-f.bg)*a[1])
        // Native Transfer stores the levels as floats. A uniform calibrated
        // image can round both ends of a nonzero double interval to one ADU.
        if(a[1].toFloat()<=a[0].toFloat())a[1]=Math.nextUp(a[0].toFloat()).toDouble()
        if(edit.order==0&&!edit.neutral)return a
        val ids=edit.points.ifEmpty { automatic }
        val rows=ids.map { sample(it) }
        if(edit.order==4){
            val key=Triple(ids,grade[55],edit.neutral)
            if(key!=rbfKey){
                rbf=thinPlate(rows,grade[55],edit.neutral,f.bg);rbfKey=key
            }
            a[113]=65.0
            requireNotNull(rbf).copyInto(a,115)
            if(skyOnly)modelView(a)
            return a
        }
        val n=listOf(1,3,6,10)[edit.order]
        if(rows.isEmpty()&&edit.order==0)return a
        require(rows.size>=n){"Samples < "+n}
        val mat=Array(n){i->DoubleArray(n+3){j->rows.sumOf { it[i]*it[if(j<n)j else 10+j-n] }}}
        for(i in 0 until n){
            val k=(i until n).maxBy { abs(mat[it][i]) }
            val row=mat[k];mat[k]=mat[i];mat[i]=row
            val d=row[i];require(abs(d)>1e-10){"Sample geometry"}
            for(j in i until n+3)row[j]/=d
            for(l in 0 until n)if(l!=i){
                val z=mat[l][i];for(j in i until n+3)mat[l][j]-=row[j]*z
            }
        }
        for(c in 0..2){
            for(i in 0 until n)a[22+10*c+i]=mat[i][n+c]
            a[22+10*c]-=if(edit.neutral)f.bg else rows.map { it[10+c] }.median()
        }
        if(skyOnly)modelView(a)
        return a
    }
}
