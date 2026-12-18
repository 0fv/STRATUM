package sky.stratum

import java.io.*
import java.net.*
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*

class IndexTest {
    @Test
    fun manifest() {
        val bands = loadBands(File("app/src/main/assets/indexes.tsv").inputStream())
        assertEquals(20, bands.size)
        assertEquals(277, bands.sumOf { it.parts.size })
        assertEquals(4109, bands.minBy { it.priority(114.4) }.id)
        assertEquals(14215086720L, bands.single { it.id == 4200 }.bytes)
        assertTrue(
            bands.all { b ->
                b.parts.all {
                    it.checksum.length == 32 &&
                        it.size > 0 &&
                        it.url.startsWith("https://data.astrometry.net/")
                }
            }
        )
    }

    private val spec = IndexFile("index-4110.fits", 5L, "5d41402abc4b2a76b9719d911017c592")

    private fun connection(url: URL, code: Int, response: String) =
        object : HttpURLConnection(url) {
            override fun getResponseCode() = code

            override fun getHeaderField(name: String) = "bytes 2-4/5"

            override fun getInputStream() = response.byteInputStream()

            override fun disconnect() {}

            override fun connect() {}

            override fun usingProxy() = false
        }

    @Test
    fun resumeAndRestart() = runBlocking {
        for (code in listOf(200, 206)) {
            val dir = kotlin.io.path.createTempDirectory().toFile()
            val partial = File(dir, spec.name + ".part")
            partial.writeText("he")
            val net = connection(URL(spec.url), code, if (code == 206) "llo" else "hello")
            receiveIndex(dir, spec, {}, { net })
            assertEquals("bytes=2-", net.getRequestProperty("Range"))
            assertFalse(partial.exists())
            val dest = File(dir, spec.name)
            assertEquals("hello", dest.readText())
            dest.delete()
            dir.delete()
        }
    }

    @Test
    fun rejectCorruptIndex() = runBlocking {
        val dir = kotlin.io.path.createTempDirectory().toFile()
        val result = runCatching { receiveIndex(dir, spec, {}) { connection(it, 200, "world") } }
        assertTrue(result.isFailure)
        assertEquals(0, dir.listFiles()!!.size)
        dir.delete()
        Unit
    }
}
