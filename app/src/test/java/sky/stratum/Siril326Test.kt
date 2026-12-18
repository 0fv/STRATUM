package sky.stratum

import java.io.File
import org.junit.*
import org.junit.Assert.*

class Siril326Test{
    private val assets=File("app/src/main/assets")
    private val commands=ssfCommands(assets.resolve("siril/commands.tsv").readLines())
    @Test fun registry(){
        assertEquals(183,commands.size)
        val scripts=assets.resolve("ssf").listFiles()!!.filter{it.extension=="ssf"}
        assertEquals(6,scripts.size)
        for(f in scripts)checkSsf(f.readText(),commands)
        checkSsf(defaultSsf,commands)
        checkSsf("cd 'raw frames'\ncd ../process\npm \$a$/\$b$\nsave ../out",commands)
        checkSsf("seqplatesolve light -disto=optics.wcs\nseqapplyreg light -drizzle",commands)
        val libs=assets.resolve("siril/sonames").readLines()
        assertEquals(libs.size,libs.map{it.substringAfter(' ')}.distinct().size)
        for(line in libs)assertTrue(File("app/src/main/jniLibs/arm64-v8a",line.substringBefore(' ')).length()>0)
    }
    @Test fun imageOnlyRuntime(){
        val names=assets.resolve("siril/sonames").readLines().map{it.substringAfter(' ').substringBefore(".so")}.toSet()
        for (required in listOf("libcfitsio","libraw","libfftw3f","libtiff","libXISF","libjpeg","libjxl","libheif")) {
            assertTrue(required, required in names)
        }
        for (removed in listOf("libffms2","libavcodec","libavformat","libavutil","libswscale","libswresample","libx264","libx265")) {
            assertFalse(removed, removed in names)
        }
        checkSsf("requires 1.4.5\nconvert light -ser\nstack light sum -out=stack",commands)
    }
    @Test fun reject(){
        for(script in listOf(""," # example","cd ..","cd lights\nsave ../../other","load /tmp/a","cd ~",
            "save \"../x\"","load http://example","pyscript a","online","starnet","seqstarnet x",
            "platesolve -localasnet","cdg","badcommand","set -import=file")){
            assertTrue(script,runCatching{checkSsf(script,commands)}.isFailure)
        }
    }
}
