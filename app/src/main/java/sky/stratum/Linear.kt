package sky.stratum

import kotlin.math.*

// Parse a bounded expression into opcodes verified again in native/tools.inc.
internal class PixelFormula(private val text:String){
    private var i=0
    private val code=ArrayList<Double>()
    private val names=listOf("","R","G","B","L","\$T","","ABS","SQRT","LOG","EXP","ASINH","SIN","COS","LOG10",
        "+","-","*","/","^","MIN","MAX","<",">","=","CLAMP","IIF","X","Y","Z",
        "TAN","ASIN","ACOS","ATAN","SINH","COSH","TANH","FLOOR","CEIL","ROUND","LOG2","SIGN","ATAN2","MOD")
    private val number=Regex("""(?:[0-9]+\.?[0-9]*|\.[0-9]+)(?:[Ee][+-]?[0-9]+)?""")
    private fun next():Char{
        while(i<text.length&&text[i].isWhitespace())i++
        return text.getOrNull(i)?:'\u0000'
    }
    private fun checkAt(ok:Boolean){require(ok){"PixelMath · "+(i+1)+"  "+text.drop(i).take(16)}}
    private fun emit(c:Int,x:Double=0.0){checkAt(code.size<384&&x.isFinite());code+=c.toDouble();code+=x}
    private fun expr(min:Int=1,depth:Int=0){
        checkAt(depth<32)
        val c=next()
        when {
            c=='('->{i++;expr(1,depth+1);checkAt(next()==')');i++}
            c=='+'||c=='-'->{i++;expr(4,depth+1);if(c=='-')emit(6)}
            c.isDigit()||c=='.'->{
                val s=number.matchAt(text,i)?.value
                checkAt(s!=null);emit(0,s!!.toDouble());i+=s.length
            }
            else->{
                val start=i
                while(i<text.length&&(text[i].isLetterOrDigit()||text[i]=='$'))i++
                val name=text.substring(start,i).uppercase()
                val op=if(name=="POW")19 else names.indexOf(name)
                if(name=="PI")emit(0,PI) else if(op in 1..5||op in 27..29)emit(op) else {
                    checkAt(op in 7..14||op in 19..21||op in 25..26||op in 30..43)
                    checkAt(next()=='(');i++
                    repeat(if(op<15||op in 30..41)1 else if(op<25||op>=42)2 else 3){k->
                        if(k>0){checkAt(next()==',');i++}
                        expr(1,depth+1)
                    }
                    checkAt(next()==')');i++;emit(op)
                }
            }
        }
        while(true){
            val op=names.indexOf(next().toString())
            val precedence=when(op){22,23,24->1;15,16->2;17,18->3;19->4;else->0}
            if(precedence<min)return
            i++;expr(precedence+if(op==19)0 else 1,depth+1);emit(op)
        }
    }
    fun compile():List<Double>{
        checkAt(text.length in 1..512)
        expr();next();checkAt(i==text.length)
        return code+listOf(-1.0,0.0)
    }
}
internal fun pixelVariables(formula:String)=Regex("""\b[XYZ]\b""").findAll(formula.uppercase()).map { it.value[0]-'X' }.toSet()
internal fun pixelPrograms(text:String):DoubleArray{
    val parts=text.split(';')
    require(parts.size==1||parts.size==3){"PixelMath · 1 / 3"}
    val programs=parts.map { PixelFormula(it).compile() }
    return List(3){programs[it%programs.size]}.flatten().toDoubleArray()
}

internal data class LinearSettings(
    val tool:Int=0,val palette:Int=0,val names:List<String> = List(4){""},val align:Boolean=true,
    val gains:List<Double> = List(3){1.0},val mix:Double=.75,val sigma:Double=1.3,val steps:Int=6,
    val damping:Double=1.0,val formula:String="\$T",val zoom:Double=0.0,val fraction:Double=.9,val cfa:Boolean=false,
    val psf:Int=0,val beta:Double=3.5,val regularize:Double=0.0,
    val starMode:Int=0,val threshold:Double=5.0,val maskScale:Double=1.0,val shrink:Double=.72,val starGain:Double=1.0,
    val axis:Int=0,val bandRadius:Int=24,val bandStrength:Double=1.0,val blue:Double=1.0/3,val equalize:Boolean=true,val variables:List<String> = List(3){""}
) {
    fun layerOptions(test:Boolean)=doubleArrayOf(tool.toDouble(),if(test)640.0 else 0.0,
        (if(tool==4)starMode else axis).toDouble(),threshold,maskScale,shrink,starGain,
        bandRadius.toDouble(),bandStrength,blue,if(equalize)1.0 else 0.0)
    fun options(noise:Double)=doubleArrayOf(tool.toDouble(),gains[0],gains[1],gains[2],mix,sigma,steps.toDouble(),
        damping*noise,0.0,0.0,0.0,0.0)
}

internal data class Photometry(val gain:List<Double>,val sky:List<Double>,val n:Int,val scatter:Double)
// Approximate Tycho BT-VT -> Johnson B-V, then estimate the Planckian colour
// in linear sRGB. See Siril 1.4.5 algos/photometric_cc.c and Kim et al.
internal fun starColor(bv:Double):DoubleArray{
    val t=(4600*(1/(.92*bv+1.7)+1/(.92*bv+.62))).coerceIn(2223.0,24999.0)
    val u=1000/t
    val x=if(t<4000)((-.2661239*u-.2343589)*u+.8776956)*u+.179910
        else ((-3.0258469*u+2.1070379)*u+.2226347)*u+.240390
    val y=if(t<4000)((-.9549476*x-1.37418593)*x+2.09137015)*x-.16748867
        else ((3.081758*x-5.87338670)*x+3.75112997)*x-.37001483
    val a=x/y;val b=(1-x-y)/y
    return doubleArrayOf(3.2406*a-1.5372-.4986*b,-.9689*a+1.8758+.0415*b,.0557*a-.204+1.057*b)
}
// Approximate PCC gains. Spectral calibration uses imported measurements separately.
internal data class SpccProfile(val id: String, val zh: String, val en: String, val r: Double, val g: Double, val b: Double)
internal val spccProfiles = listOf(
    SpccProfile("OSC", "通用宽带 / OSC", "Broadband / OSC", 1.00, 1.00, 1.00),
    SpccProfile("IMX", "Sony IMX571 / 533 / 294", "Sony IMX571 / 533 / 294", 1.04, 1.00, 0.96),
    SpccProfile("XTRANS", "富士 X-Trans 传感器", "Fujifilm X-Trans", 1.06, 1.00, 0.95),
    SpccProfile("DSLR", "佳能 / 尼康 DSLR", "Canon / Nikon DSLR", 1.08, 1.00, 0.94),
    SpccProfile("DUAL", "双窄带 Hα + OIII", "Dual-Band Ha + OIII", 1.15, 1.00, 0.92),
)

// Optional local deep catalog loader (Gaia DR3 BP-RP or APASS B-V CSV/TSV in astrometry dir)
// Columns: ra_deg, dec_deg, color_index (BP-RP if header contains bp_rp, else B-V)
internal fun loadLocalDeepCatalog(dir: java.io.File, ra: Double, dec: Double, radius: Double): DoubleArray {
    val files = dir.listFiles().orEmpty().filter {
        it.isFile && (it.name.endsWith(".tsv", true) || it.name.endsWith(".csv", true)) &&
            (it.name.contains("gaia", true) || it.name.contains("apass", true))
    }
    if (files.isEmpty()) return doubleArrayOf()
    val cosDec = cos(dec * rad); val sinDec = sin(dec * rad); val cosR = cos(radius * rad)
    val out = ArrayList<Double>(256)
    for (file in files) {
        runCatching {
            file.bufferedReader().useLines { lines ->
                var isBpRp = file.name.contains("gaia", true)
                lines.forEachIndexed { idx, raw ->
                    val line = raw.trim()
                    if (line.isEmpty() || line.startsWith("#")) return@forEachIndexed
                    val sep = if ('\t' in line) '\t' else ','
                    val parts = line.split(sep)
                    if (idx == 0 && parts[0].toDoubleOrNull() == null) {
                        isBpRp = line.contains("bp", true) || line.contains("rp", true)
                        return@forEachIndexed
                    }
                    if (parts.size < 3) return@forEachIndexed
                    val r = parts[0].toDoubleOrNull() ?: return@forEachIndexed
                    val d = parts[1].toDoubleOrNull() ?: return@forEachIndexed
                    val ci = parts[2].toDoubleOrNull() ?: return@forEachIndexed
                    if (out.size<80000 && r in 0.0..360.0 && d in -90.0..90.0 && ci.isFinite() && sinDec * sin(d * rad) + cosDec * cos(d * rad) * cos((ra - r) * rad) >= cosR) {
                        val bv = if (isBpRp) (0.78 * ci).coerceIn(-0.4, 2.2) else ci.coerceIn(-0.4, 2.2)
                        // Convert B-V back to synthetic BT-VT (= B-V / 0.85) so photometry() consumes it uniformly
                        out += r; out += d; out += 10.0 + bv / 0.85; out += 10.0
                    }
                }
            }
        }
    }
    return out.toDoubleArray()
}

internal fun photometry(f:Frame,s:Solution,rows:DoubleArray,profile:SpccProfile=spccProfiles[0],spectra:List<DoubleArray>?=null):Photometry{
    require(f.color){"RGB"}
    val plate=requireNotNull(s.plate)
    fun ray(ra:Double,dec:Double)=Ray(cos(ra*rad)*cos(dec*rad),sin(ra*rad)*cos(dec*rad),sin(dec*rad))
    val origin=ray(s.center.ra,s.center.dec)
    val east=ray(s.center.ra+90,0.0)
    val stars=f.stars
    val measurements=mutableListOf<Pair<Double,Double>>()
    val used=mutableSetOf<Star>()
    val n=f.w*f.h
    fun value(i:Int,k:Int)=f.data[4+n+3*i+k].toDouble()
    val sky=List(3){k->(0 until n step max(1,n/16000)).map {value(it,k)}.median()}
    val top=List(3){k->(0 until n).maxOf {value(it,k)}}
    // Refine the tangent-plane projection against isolated detections. A
    // small residual scale or skew can move edge stars by several pixels.
    fun projected(i:Int):Star{
        val v=plate.project(ray(rows[i],rows[i+1]),origin,east)
        return Star(v.x+f.w*.5,v.y+f.h*.5)
    }
    val guesses=(rows.indices step 4).mapNotNull {i->
        val v=projected(i)
        val nearby=stars.filter {(it-v).len<10.0}
        nearby.singleOrNull()?.let {v to it}
    }
    var matches=guesses
    var corrected:(Star)->Star={it}
    for(tolerance in listOf(5.0,3.5,2.5)){
        if(matches.size<6)break
        val x=matches.map {it.first.x}.average();val y=matches.map {it.first.y}.average()
        val xx=matches.sumOf {(it.first.x-x).pow(2)}
        val yy=matches.sumOf {(it.first.y-y).pow(2)}
        val xy=matches.sumOf {(it.first.x-x)*(it.first.y-y)}
        val det=xx*yy-xy*xy
        if(det<1e-3)break
        fun trend(axis:(Star)->Double):(Star)->Double{
            val mx=matches.sumOf {(it.first.x-x)*axis(it.second-it.first)}
            val my=matches.sumOf {(it.first.y-y)*axis(it.second-it.first)}
            val bias=matches.map {axis(it.second-it.first)}.average()
            return {p->bias+((p.x-x)*(mx*yy-my*xy)+(p.y-y)*(my*xx-mx*xy))/det}
        }
        val dx=trend {it.x};val dy=trend {it.y}
        corrected={p->Star(p.x+dx(p),p.y+dy(p))}
        matches=guesses.filter {(corrected(it.first)-it.second).len<tolerance}
    }
    for(i in rows.indices step 4){
        val predicted=projected(i)
        val pos=corrected(predicted)
        if((pos-predicted).len>10.0)continue
        val star=stars.minByOrNull {(it-pos).len}?:continue
        if((star-pos).len>2.5||!used.add(star))continue
        val r=(star.hfr/f.bin*2.7).coerceIn(3.0,8.0)
        val edge=ceil(r+6).toInt()
        if(stars.any {it!==star&&(star-it).len<edge})continue
        val x=star.x.roundToInt();val y=star.y.roundToInt()
        if(x !in edge until f.w-edge||y !in edge until f.h-edge)continue
        val flux=DoubleArray(3);val annulus=List(3){mutableListOf<Double>()}
        var area=0;var clipped=false
        for(b in y-edge..y+edge)for(a in x-edge..x+edge){
            val d=hypot(star.x-a,star.y-b)
            val idx=b*f.w+a
            if(d<=r){
                area++
                for(k in 0..2){
                    val z=value(idx,k)
                    flux[k]+=z
                    if(z>=top[k]*.998)clipped=true
                }
            }else if(d>=r+2&&d<=r+6)for(k in 0..2)annulus[k]+=value(idx,k)
        }
        if(clipped)continue
        for(k in 0..2){
            val bg=annulus[k].median()
            val noise=1.4826*annulus[k].map {abs(it-bg)}.median()
            flux[k]-=bg*area
            if(flux[k]<=sqrt(area.toDouble())*noise*5)clipped=true
        }
        if(clipped||flux.any {!it.isFinite()})continue
        val ref=spectra?.get(i/4)?:starColor(.85*(rows[i+2]-rows[i+3]))
        val red=ln((ref[0]/ref[1])/(flux[0]/flux[1]))
        val blue=ln((ref[2]/ref[1])/(flux[2]/flux[1]))
        if(red.isFinite()&&blue.isFinite())measurements+=red to blue
    }
    fun enough(n:Int)=require(n>=5){"★ $n / 5"}
    enough(measurements.size)
    val mr=measurements.map {it.first}.median();val mb=measurements.map {it.second}.median()
    fun distance(p:Pair<Double,Double>)=hypot(p.first-mr,p.second-mb)
    val limit=(measurements.map(::distance).median()*3).coerceIn(.12,.55)
    val keep=measurements.filter {distance(it)<=limit}
    enough(keep.size)
    val gains=listOf(
        exp(keep.map {it.first}.median())*profile.r,
        1.0*profile.g,
        exp(keep.map {it.second}.median())*profile.b
    )
    require(gains.all {it in .1..10.0}){"RGB"}
    return Photometry(gains,sky,keep.size,keep.map(::distance).median())
}
