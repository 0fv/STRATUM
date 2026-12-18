package sky.stratum

import java.io.File
import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class SkyPanoramaTest {
    @Test fun completeOfflinePyramid() {
        assertEquals(828, skyTiles.map { it.path }.toSet().size)
        for (tile in skyTiles) {
            val bytes = File("app/src/main/assets",tile.path).readBytes()
            assertEquals("RIFF",String(bytes,0,4))
            assertEquals("WEBPVP8 ",String(bytes,8,8))
            for (i in listOf(26,28))
                assertEquals(516, (bytes[i].toInt() and 255) + (bytes[i+1].toInt() shl 8))
        }
    }

    @Test fun chartAndPhotoAgreeAcrossSeamsPolesAndWrap() {
        for (ra in listOf(0.0,45.0,85.0,180.0,266.4,359.99))
        for (dec in listOf(-90.0,-35.264,0.0,41.27,89.99))
        for (fov in listOf(.15,26.0,105.0))
        for ((width,height) in listOf(1200 to 510,540 to 1100)) {
            val chart = Chart(Target("center",ra,dec))
            val span = tan(fov*rad/2)
            val view = SkyViewport(chart,span,width,height)
            val detail = view.visible.filter { it.n > 1 }
            val level = detail.map { it.n }.distinct().single()
            if (fov == .15) assertEquals(11,level)
            if (fov == 105.0) assertEquals(4,level)
            if (level == 11) assertTrue(detail.size <= 32)
            for (x in 0..6) for (y in 0..6) {
                val sx = width*x/6.0
                val sy = height*y/6.0
                val r = chart.offset((width-2*sx)*span/width,(height-2*sy)*span/width,"test").direction()
                val p = r*(1/maxOf(abs(r.x),abs(r.y),abs(r.z)))
                val levels = mutableSetOf<Int>()
                for (tile in view.visible) {
                    val d = p-tile.origin
                    val u = (d dot tile.right)/(tile.right dot tile.right)
                    val v = (d dot tile.down)/(tile.down dot tile.down)
                    if (u !in 1.999..514.001 || v !in 1.999..514.001 ||
                        (d-tile.right*u-tile.down*v).norm > 1e-6) continue
                    val m = view.projection(tile)
                    fun at(i: Int) = m[i]*u+m[i+1]*v+m[i+2]
                    assertTrue(at(6)>0)
                    assertEquals(sx,at(0)/at(6),.12)
                    assertEquals(sy,at(3)/at(6),.12)
                    levels.add(tile.n)
                }
                assertEquals("$ra $dec $fov $sx $sy",setOf(1,level),levels)
            }
        }
    }

    @Test fun highResolutionAtDefaultFieldAndBoundedPortraitLoad() {
        val chart = Chart(Target("M 31",10.685,41.269))
        val span = tan(13*rad)
        val defaultView = SkyViewport(chart,span,1200,670)
        assertTrue(defaultView.visible.any { it.n == 11 })
        val tall = SkyViewport(chart,.41,480,1440)
        assertTrue(tall.visible.any { it.n == 4 })
        assertFalse(tall.visible.any { it.n == 11 })
    }

    @Test fun noTilesBeforeLayout() {
        val chart = Chart(Target("origin",0.0,0.0))
        assertTrue(SkyViewport(chart,.2,0,0).visible.isEmpty())
        assertTrue(SkyViewport(chart,.2,480,0).visible.isEmpty())
    }
}
