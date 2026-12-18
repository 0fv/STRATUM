package sky.stratum

import org.junit.Assert.*
import org.junit.Test

class OpticsTest {
    private val scope = Prop("Camera","SCOPE_INFO","Number","Ok",
        mapOf("FOCAL_LENGTH" to "0","APERTURE" to "80"),true,
        numbers = mapOf("APERTURE" to NumberSpec("0","3000","1")))
    private val mount = Prop("Mount","TELESCOPE_INFO","Number","Ok",
        mapOf("TELESCOPE_FOCAL_LENGTH" to "600","TELESCOPE_APERTURE" to "100",
            "GUIDER_FOCAL_LENGTH" to "150","GUIDER_APERTURE" to "30"),true)

    @Test fun pathAndMountFallback() {
        val props = listOf(mount, scope, scope.copy(device = "Guider"))
        val main = OpticalPath.MAIN.binding(props,"Camera","Mount")!!
        assertNull(main.focal)
        assertEquals(80.0,main.aperture)
        assertEquals("Guider",OpticalPath.GUIDE.binding(props,"Guider","Mount")!!.prop.device)
        assertEquals(600.0,OpticalPath.MAIN.binding(props,"","Mount")!!.focal)
        val guide = OpticalPath.GUIDE.binding(props,"","Mount")!!
        assertEquals(150.0,guide.focal)
        assertEquals(setOf("GUIDER_APERTURE","GUIDER_FOCAL_LENGTH"), guide.arguments("180","32")!!.keys)
        assertNull(OpticalPath.GUIDE.binding(listOf(scope),"",""))
        assertNull(OpticalPath.GUIDE.binding(listOf(mount.copy(fields = mount.fields - "GUIDER_APERTURE")),"","Mount"))
    }

    @Test fun guardedWritesAndReadback() {
        val binding = OpticalPath.MAIN.binding(listOf(scope),"Camera","")!!
        for (bad in listOf("0","NaN","Infinity","-20","")) assertNull(binding.arguments(bad,"80"))
        assertNull(binding.arguments("400","4000"))
        assertNull(binding.copy(prop = scope.copy(writable = false)).arguments("400","80"))
        assertNull(binding.copy(prop = scope.copy(state = "Busy")).arguments("400","80"))
        val args = binding.arguments("400","80")!!
        val ok = scope.copy(fields = args + ("FOCAL_LENGTH" to "400.0"))
        assertTrue(binding.matches(ok,args))
        assertFalse(binding.matches(scope,args))
        assertFalse(binding.matches(ok.copy(device = "Guider"),args))
        assertFalse(binding.matches(ok.copy(state = "Alert"),args))
    }

    @Test fun binningAffectsSamplingButNotFullField() {
        val main = Optics(400.0,80.0,5.2,1,1,1280,1024)
        assertEquals(5.0,main.ratio)
        assertEquals(2.681445,main.solverScale!!,1e-7)
        val binned = main.copy(binX = 2, binY = 2)
        assertEquals(5.36289,binned.solverScale!!,1e-7)
        assertEquals(57.20416,binned.fieldWidth!!,1e-6)
        assertEquals(main.fieldHeight,binned.fieldHeight)
        assertNull(main.copy(binY = 2).solverScale)
        assertNull(main.copy(pixel = null).solverScale)
        assertNull(main.copy(focal = null).ratio)
        assertEquals("5.2",5.199999809265.opticalText())
    }
}
