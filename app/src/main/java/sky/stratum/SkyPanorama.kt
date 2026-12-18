package sky.stratum

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.util.LruCache
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.IOException

// Cube faces +X, -X, +Y, -Y, +Z, -Z in the same J2000 basis as Chart.
// Each WebP includes two pixels beyond each edge so filtering can cross a seam.
internal class SkyTile(val n: Int, val face: Int, val x: Int, val y: Int) {
    val path = "panorama/${n}_${face}_${x}_${y}.webp"
    private companion object {
        val axes = listOf(Ray(1.0,0.0,0.0), Ray(0.0,1.0,0.0), Ray(0.0,0.0,1.0))
    }
    val right = axes[(face/2+1)%3] * (2.0/(512*n))
    val down = axes[(face/2+2)%3] * (2.0/(512*n))
    val origin = axes[face/2] * (if (face%2 == 0) 1.0 else -1.0) +
        right * (x*512-256*n-2.0) + down * (y*512-256*n-2.0)
    private val start = origin + right*2.0 + down*2.0
    private val end = start + right*512.0 + down*512.0
    val corners = listOf(start, start + right*512.0, start + down*512.0, end)
}

internal val skyTiles = buildList {
    for (n in listOf(1,4,11)) for (face in 0..5) for (x in 0 until n) for (y in 0 until n)
        add(SkyTile(n, face, x, y))
}

internal class SkyViewport(chart: Chart, span: Double, width: Int, height: Int) {
    private val z = chart.z
    private val east = chart.east
    private val north = chart.north
    private val halfW = width/2.0
    private val halfH = height/2.0
    private val scale = halfW/span
    private val horizontal = z*halfW - east*scale
    private val vertical = z*halfH - north*scale
    private val planes = listOf(z, horizontal, vertical, z*halfW + east*scale, z*halfH + north*scale)

    // Reject tiles outside a common frustum plane, before dividing by depth.
    private fun intersects(tile: SkyTile) =
        planes.all { plane -> tile.corners.any { (plane dot it) >= -1e-7 } }

    // Each decoded tile costs about 1 MiB. Use the intermediate level for wide
    // views instead of decoding an entire hemisphere at the finest resolution.
    val visible: List<SkyTile> = if (width <= 0 || height <= 0) emptyList() else {
        val base = skyTiles.filter { it.n == 1 && intersects(it) }
        val faces = BooleanArray(6)
        for (tile in base) faces[tile.face] = true
        fun level(n: Int) = skyTiles.filter { it.n == n && faces[it.face] && intersects(it) }
        val fine = if (span <= .42) level(11) else emptyList()
        base + if (fine.size in 1..32) fine else level(4)
    }

    // A cube face and a gnomonic chart are both planes. Their central projection
    // is a homography, including when only a corner of the face is in view.
    fun projection(tile: SkyTile): FloatArray {
        val m = FloatArray(9)
        fun row(i: Int, axis: Ray) {
            m[i] = (axis dot tile.right).toFloat()
            m[i+1] = (axis dot tile.down).toFloat()
            m[i+2] = (axis dot tile.origin).toFloat()
        }
        row(0,horizontal)
        row(3,vertical)
        row(6,z)
        return m
    }
}

private fun AssetManager.readTile(tile: SkyTile): Bitmap? = try {
    open(tile.path).use { BitmapFactory.decodeStream(it) }?.takeIf { it.width == 516 && it.height == 516 }
} catch (_: IOException) {
    null
}

internal class SkyBackdrop(
    val ready: Boolean,
    val failed: Boolean,
    val draw: DrawScope.() -> Unit
)

@Composable
internal fun skyBackdrop(assets: AssetManager, chart: Chart, span: Double, size: IntSize, night: Boolean): SkyBackdrop {
    val view = remember(chart,span,size) { SkyViewport(chart,span,size.width,size.height) }
    val overview by produceState<Map<SkyTile,Bitmap>?>(null) {
        value = withContext(Dispatchers.IO) {
            skyTiles.filter { it.n == 1 }.mapNotNull { tile -> assets.readTile(tile)?.let { tile to it } }.toMap()
        }
    }
    val base = overview ?: return SkyBackdrop(false,false) {}
    if (base.size != 6) return SkyBackdrop(false,true) {}

    val cache = remember { LruCache<SkyTile,Bitmap>(12) }
    val details = view.visible.filter { it.n != 1 }
    val loaded by produceState(emptyMap<SkyTile,Bitmap>(), details) {
        // A wide field can exceed the cache. Keep the intersection across pans.
        val previous = value
        value = withContext(Dispatchers.IO) {
            details.mapNotNull { tile ->
                ensureActive()
                val bitmap = previous[tile] ?: cache.get(tile) ?: assets.readTile(tile)?.also { cache.put(tile,it) }
                bitmap?.let { tile to it }
            }.toMap()
        }
    }
    val paint = remember(night) {
        Paint(Paint.FILTER_BITMAP_FLAG).apply {
            if (night) colorFilter = ColorMatrixColorFilter(floatArrayOf(
                .299f,.587f,.114f,0f,0f,
                0f,0f,0f,0f,0f,
                0f,0f,0f,0f,0f,
                0f,0f,0f,1f,0f
            ))
        }
    }
    return SkyBackdrop(true,false) {
        val canvas = drawContext.canvas.nativeCanvas
        val matrix = Matrix()
        for (tile in view.visible) {
            val bitmap = base[tile] ?: loaded[tile] ?: continue
            matrix.setValues(view.projection(tile))
            canvas.drawBitmap(bitmap, matrix, paint)
        }
    }
}
