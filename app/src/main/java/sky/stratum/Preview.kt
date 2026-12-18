package sky.stratum

import android.graphics.Bitmap
import kotlinx.coroutines.*

// Only publish a completed bitmap. Check cancellation between strips when the frame or viewer changes.
suspend fun renderPreview(f: Frame, night: Boolean, stretch: Float, moving: Boolean = false, mono:Boolean=false, auto:Boolean=true, neutral:Boolean=false, stf:Boolean=false): Bitmap =
    withContext(Dispatchers.Default) {
        val step = if (moving) (maxOf(f.w, f.h) + 511) / 512 else 1
        val width = (f.w + step - 1) / step
        val height = (f.h + step - 1) / step
        val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            val rows = minOf(32, height)
            val pixels = IntArray(rows * width)
            val map = ToneMap(f, night, stretch, mono, auto, neutral, stf)
            for (y in 0 until height step rows) {
                ensureActive()
                val count = minOf(rows, height - y)
                if (step == 1) map.fill(f.data, 4 + y * width, pixels, count * width)
                else for (i in 0 until count) {
                    map.fill(f.data, 4 + (y + i) * step * f.w, pixels, width, step, i * width)
                }
                out.setPixels(pixels, 0, width, 0, y, width, count)
            }
            ensureActive()
            out.prepareToDraw()
            out
        } catch (e: Throwable) {
            out.recycle()
            throw e
        }
    }
