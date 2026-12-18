package sky.stratum

import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class MountHandTest {
    private val axis = Prop("M", "TELESCOPE_MOTION_WE", "Switch", "Idle",
        mapOf("MOTION_WEST" to "Off", "MOTION_EAST" to "Off"), true, "AtMostOne")

    @Test fun directionsAndDriverRateNames() {
        for (dir in MountDirection.entries) {
            assertEquals(dir, dir.flipped(false, false))
            assertEquals(dir, dir.flipped(true, true).flipped(true, true))
        }
        assertEquals(MountDirection.SOUTH, MountDirection.NORTH.flipped(true, false))
        assertEquals(MountDirection.WEST, MountDirection.EAST.flipped(false, true))
        assertEquals(MountDirection.EAST, MountDirection.EAST.flipped(true, false))
        assertEquals(MountDirection.NORTH, MountDirection.NORTH.flipped(false, true))
        assertTrue(axis.motionAvailable(MountDirection.EAST))
        assertFalse(axis.copy(state = "Busy").motionAvailable(MountDirection.EAST))
        assertFalse(axis.copy(rule = "OneOfMany").motionAvailable(MountDirection.EAST))
        assertFalse(axis.motionAvailable(MountDirection.SOUTH))
        val rate = Prop("M", SLEW_RATE, "Switch", "Idle", mapOf("low" to "Off", "5" to "On"),
            true, "OneOfMany", labels = mapOf("5" to "8x", "low" to "0.25x"))
        assertEquals("5", rate.rateKey())
        assertEquals("8x", rate.rateLabel("5"))
        assertEquals("0.25x", rate.rateLabel("low"))
        assertTrue("name='low'>On" in vector(rate, mapOf("low" to "On")))
    }

    @Test fun releaseBeforeAckOrCancellationDuringBusyStopsBothSwitches() = runBlocking {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            Indi(File("."), {}, { _, _, _ -> error("unexpected image") }).use { link ->
                link.connect("127.0.0.1", server.localPort)
                server.accept().use { socket ->
                    socket.soTimeout = 3500
                    val lines = socket.getInputStream().bufferedReader()
                    assertTrue("getProperties" in lines.readLine())
                    val aborted = Prop("M", MOUNT_ABORT, "Switch", "Ok", mapOf("ABORT" to "Off"), true)
                    link.props[aborted.key] = aborted
                    val early = MountPress(link, "M", MountDirection.EAST)
                    early.release()
                    early.drive({ fail("already released") }, { fail() })
                    for (mode in listOf("quick", "cancel", "missing reply")) {
                        link.props[axis.key] = axis
                        val press = MountPress(link, "M", MountDirection.EAST)
                        val job = launch(Dispatchers.IO) { press.drive({}, { fail("stop unconfirmed") }) }
                        val start = lines.readLine()
                        assertTrue("MOTION_EAST'>On" in start && "MOTION_WEST'>Off" in start)
                        if (mode == "cancel") {
                            link.props[axis.key] = axis.copy(state = "Busy", rev = axis.rev + 1,
                                fields = axis.fields + ("MOTION_EAST" to "On"))
                            job.cancel()
                        } else press.release()
                        val stop = lines.readLine()
                        assertTrue("MOTION_EAST'>Off" in stop && "MOTION_WEST'>Off" in stop)
                        if (mode == "missing reply") {
                            assertTrue(MOUNT_ABORT in lines.readLine())
                            link.props[aborted.key] = aborted.copy(rev = aborted.rev + 1)
                        } else link.props[axis.key] = axis.copy(rev = axis.rev + 2)
                        withTimeout(3000) { job.join() }
                    }
                }
            }
        }
    }
}
