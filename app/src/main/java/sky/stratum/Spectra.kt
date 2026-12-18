package sky.stratum

import java.io.*

// Photon counts are proportional to integral(lambda * F_lambda * QE * T).
internal data class SpectralStars(val rows:DoubleArray,val colors:List<DoubleArray>)
internal fun readSpectra(file:File):SpectralStars {
    require(file.length() in 1..32L*1024*1024){"SPCC · 32 MiB"}
    val rows=ArrayList<Double>()
    val colors=ArrayList<DoubleArray>()
    file.bufferedReader().use {reader->
        var line=0
        fun next():List<String>?{
            val raw=reader.readLine()?:return null
            line++
            require(raw.length<=65536){"SPCC · $line"}
            return raw.trim().removePrefix("\uFEFF").split(',', '\t').map {it.trim()}
        }
        fun row(key:String,n:Int?=null):DoubleArray{
            val fields=next()?:error("SPCC · $key")
            require(fields.first().equals(key,true) && fields.size in 4..2049 && (n==null||fields.size==n+1)){"SPCC · $line · $key"}
            return DoubleArray(fields.size-1){fields[it+1].toDouble().also {v->require(v.isFinite()&&v>=0)}}
        }
        val nm=row("nm")
        val n=nm.size
        require(nm.indices.all {nm[it] in 200.0..2500.0&&(it==0||nm[it]>nm[it-1])}){"SPCC · nm ↑"}
        val response=listOf("R","G","B").map{row(it,n)}
        val filter=row("filter",n)
        val white=row("white",n)
        val weights=response.map {qe->DoubleArray(n){i->
            val width=(nm[minOf(n-1,i+1)]-nm[maxOf(0,i-1)])*.5
            width*nm[i]*qe[i]*filter[i]
        }}
        fun counts(flux:DoubleArray)=DoubleArray(3){k->
            weights[k].indices.sumOf {i->weights[k][i]*flux[i]}.also {require(it>0 && it.isFinite()){"SPCC · $line · RGB"}}
        }
        val reference=counts(white)
        while(true){
            val fields=next()?:break
            require(fields.size==n+2&&colors.size<50000){"SPCC · $line"}
            val ra=fields[0].toDouble();val dec=fields[1].toDouble()
            require(ra>=0 && ra<360 && dec in -90.0..90.0){"SPCC · RA/Dec · $line"}
            val rgb=counts(DoubleArray(n){fields[it+2].toDouble().also {v->require(v>=0&&v.isFinite())}})
            for(i in 0..2){rgb[i]/=reference[i];require(rgb[i].isFinite()&&rgb[i]>0)}
            colors+=rgb
            rows+=ra;rows+=dec;rows+=0.0;rows+=0.0
        }
    }
    require(colors.size>=5){"SPCC · ★ < 5"}
    return SpectralStars(rows.toDoubleArray(),colors)
}

internal fun validateCatalog(file:File):Int=file.bufferedReader().use {reader->
    val names=reader.readLine()?.lowercase()?.trim()?.removePrefix("\uFEFF")?.split(',', '\t')?.map{it.trim()}
    require(names!=null && names.take(2)==listOf("ra_deg","dec_deg") && names.getOrNull(2) in listOf("bp_rp","bv","b-v")){"ra_deg,dec_deg,bp_rp / bv"}
    var n=0
    reader.forEachLine {line->
        val cols=line.split(',', '\t')
        n++
        require(cols.size>=3 && n<=300000 && cols[0].trim().toDouble() in 0.0..360.0 && cols[1].trim().toDouble() in -90.0..90.0 && cols[2].trim().toDouble().isFinite()){"CSV · "+(n+1)}
    }
    require(n>=5){"★ < 5"}
    n
}
