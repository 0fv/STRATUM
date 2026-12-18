package sky.stratum

import org.junit.Assert.*
import org.junit.Test

class ConsoleTest {
    private fun exposure(v: String, time: Long = 10L) =
        Prop("A", "CCD_EXPOSURE", "Number", "Busy", mapOf("CCD_EXPOSURE_VALUE" to v), true, rev = time)

    @Test fun remainingNeedsFreshDecreasingSamples() {
        val a = exposure("10")
        val b = exposure("9", 100L)
        assertEquals(9.0, remainingSeconds(a, b, 150L)!!, 0.0)
        assertNull(remainingSeconds(null, b, 150L))
        assertNull(remainingSeconds(a, null, 150L))
        assertNull(remainingSeconds(a, b.copy(device = "B"), 150L))
        assertNull(remainingSeconds(a, b.copy(state = "Ok"), 150L))
        assertNull(remainingSeconds(a, b, 4_000_000_000L))
        assertNull(remainingSeconds(a, b.copy(rev = 4_000_000_000L), 4_000_000_001L))
        for (v in listOf("0", "-1", "NaN", "10", "11", "bad")) {
            assertNull(remainingSeconds(a, exposure(v, 100L), 150L))
        }
    }

    @Test fun secondsDisplay() {
        assertEquals("0.001", displaySeconds(.001))
        assertEquals("10.25", displaySeconds(10.25))
        assertEquals("86400.00", displaySeconds(86400.0))
        for (v in listOf(null, Double.NaN, 0.0, 86401.0)) assertEquals("--", displaySeconds(v))
    }

    private val link = Prop("A", "CONNECTION", "Switch", "Ok", mapOf("CONNECT" to "On"), true)
    private val gain = Prop("A", "TC_CONVERSION_GAIN", "Switch", "Alert",
        mapOf("GAIN_LOW" to "Off", "GAIN_HIGH" to "Off"), true)

    @Test fun propertyAlertDoesNotOverrideConnectionOrActivity() {
        val camera = deviceStatus(true, listOf(link, gain))
        assertTrue(camera.connected)
        assertFalse(camera.connectionAlert)
        assertEquals(listOf("TC_CONVERSION_GAIN"), camera.propertyAlerts)
        assertEquals(camera.copy(working = true), deviceStatus(true, listOf(link, exposure("2"), gain)))
        assertEquals(DeviceStatus(connected = true), deviceStatus(true, listOf(link, gain.copy(state = "Ok"))))
    }

    @Test fun connectionAlertsAreSeparateFromOtherAlerts() {
        val failed = link.copy(state = "Alert", fields = mapOf("CONNECT" to "Off"))
        assertEquals(DeviceStatus(connectionAlert = true), deviceStatus(true, listOf(failed)))
        val multiple = deviceStatus(true, listOf(failed, gain, exposure("1").copy(state = "Alert")))
        assertFalse(multiple.connected)
        assertTrue(multiple.connectionAlert)
        assertEquals(listOf("TC_CONVERSION_GAIN", "CCD_EXPOSURE"), multiple.propertyAlerts)
        assertEquals(DeviceStatus(connected = true, switching = true),
            deviceStatus(true, listOf(link.copy(state = "Busy"))))
    }

    @Test fun offlineServerClearsStaleStatusAndMissingConnectionDoesNotImplyOnline() {
        assertEquals(DeviceStatus(), deviceStatus(false, listOf(link, gain, exposure("2"))))
        assertEquals(DeviceStatus(), deviceStatus(true, listOf(exposure("2"))))
    }
}
