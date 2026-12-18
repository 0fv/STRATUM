package sky.stratum

import java.io.*
import java.util.concurrent.*
import kotlin.concurrent.thread
import kotlin.math.*
import org.junit.*
import org.junit.Assert.*

class CoreTest {
    @Test
    fun proto() {
        val dir = kotlin.io.path.createTempDirectory().toFile()
        var raw = ""
        val c =
            Indi(
                dir,
                {},
                { _, _, f ->
                    raw = f.readText()
                    f.delete()
                },
            )
        c.parse(
            """<defSwitchVector device="X" name="A" perm="rw" rule="OneOfMany"><defSwitch name="A">On</defSwitch><defSwitch name="B">Off</defSwitch></defSwitchVector>
  <setSwitchVector device="X" name="A" state="Ok"><oneSwitch name="B">On</oneSwitch></setSwitchVector>
  <setBLOBVector device="X" name="CCD1"><oneBLOB name="CCD1" format=".fits" size="4">RklU
  Uw==</oneBLOB></setBLOBVector></indi>"""
                .byteInputStream()
        )
        assertEquals("FITS", raw)
        assertTrue(vector(c.props["X/A"]!!, mapOf("B" to "On")).contains("name='A'>Off"))
        dir.delete()
    }

    @Test
    fun stars() {
        fun field(dx: Int): Frame {
            val a = FloatArray(260 * 260 + 4)
            a[0] = 260f
            a[1] = 260f
            a[2] = 1f
            for (x in 30..230 step 50) for (y in 30..230 step 50) for (i in -6..6) for (j in
                -6..6) a[4 + (y + i) * 260 + x + j + dx] =
                (1000 * exp(-(i * i + j * j) / 5.0)).toFloat()
            return Frame(a)
        }
        val f = field(0)
        assertEquals(25, f.stars.size)
        assertEquals(3.0, shift(f.stars, field(3).stars).x, 0.01)
        assertEquals(25, focusVertex((0..5).map { 10 * it to sqrt(1.0 + (it - 2.5).pow(2)) }))
    }

    @Test
    fun solution() {
        val t = Target("M31", 10.68, 41.27)
        val b = List(18) { Star(sin(it * 35.1), cos(it * 45.3)) }
        val s = match(t, b.map { Star(it.y * 300 + 30, it.x * 300 - 50) }, b, 1.0 / 300)
        assertEquals(30.0, s.dx, 0.01)
        assertEquals(1.0 / 300, s.plate!!.b, 1e-8)
        assertEquals(-50.0, s.dy, 0.01)
        val p = polar(listOf(0.0, 0.6, 1.2).map { listOf(cos(it), sin(it), 0.5) }, 31.0)
        assertEquals(0.0, p.first, 1e-6)
    }

    @Test
    fun nativeCatalog() {
        Assume.assumeTrue(File("native/host").exists())
        val t = Target("M31", 10.68, 41.27)
        assertEquals(t.ra, t.date().date(back = true).ra, 1e-6)
        val input = File("app/src/main/assets/stars.bin")
        val list =
            DataInputStream(input.inputStream().buffered()).use { d ->
                FloatArray(input.length().toInt() / 4) { d.readFloat() }
            }
        assertTrue(Native.field(list, t.ra, t.dec, 3.0).size > 20)
        val frame = Frame.load(File("fixtures/M31.fits"))
        val refs = reference(File("app/src/main/assets/guide.bin").inputStream(), t, 2.1)
        val sol = solve(frame, t, refs, 5.3638)
        println(sol.center)
        assertEquals(10.84291, sol.center.ra, 0.02)
        assertEquals(41.26710, sol.center.dec, 0.02)
    }

    @Test
    fun live() {
        val port = System.getenv("STRATUM_LIVE")?.toIntOrNull()
        Assume.assumeNotNull(port)
        val q = LinkedBlockingQueue<File>()
        val dir = File("app/build/live").apply { mkdirs() }
        val c = Indi(dir, {}, { _, _, f -> q.offer(f) })
        fun waitFor(test: () -> Boolean) {
            for (i in 1..150) {
                if (test()) return
                Thread.sleep(100)
            }
            error(c.props.keys.toString())
        }
        c.use {
            c.connect("127.0.0.1", port!!)
            thread(isDaemon = true) {
                runCatching { c.listen() }.onFailure { if (c.live) it.printStackTrace() }
            }
            val d = "CCD Simulator"
            waitFor { c.props.containsKey("$d/CONNECTION") }
            c.set(d, "CONNECTION", "CONNECT" to "On")
            waitFor { c.props.containsKey("$d/CCD_EXPOSURE") }
            c.blobs(d)
            c.set(d, "CCD_EXPOSURE", "CCD_EXPOSURE_VALUE" to "0.5")
            val frame = Frame.load(requireNotNull(q.poll(25, TimeUnit.SECONDS)))
            assertTrue(frame.w > 100 && frame.h > 100)
        }
    }

    @Test
    fun meridian() {
        assertNull(flipWaitMs(true, false, -2.0, 120.0))
        assertNull(flipWaitMs(false, true, 1.0, 180.0))
        assertEquals(120000L, flipWaitMs(true, false, -0.25, 90.0))
        assertEquals(0L, flipWaitMs(true, false, 0.5, 90.0))
        assertTrue(runCatching { flipWaitMs(true, true, 0.0, 60.0) }.isFailure)
        assertTrue(runCatching { flipWaitMs(true, false, 4.0, 60.0) }.isFailure)
    }

    @Test
    fun nonzeroPole() {
        val a = rad * 0.1
        val points =
            listOf(0.0, 0.5, 1.0).map { listOf(cos(a) * cos(it), sin(it), -sin(a) * cos(it)) }
        val p = polar(points, 30.0)
        assertEquals(6.0, p.first, 1e-6)
        assertEquals(0.0, p.second, 1e-6)
        assertTrue(runCatching { polar(List(3) { points.first() }, 30.0) }.isFailure)
    }

    @Test
    fun refuseFlatFocus() {
        assertTrue(runCatching { focusVertex(List(7) { it to 1.0 }) }.isFailure)
    }
}
