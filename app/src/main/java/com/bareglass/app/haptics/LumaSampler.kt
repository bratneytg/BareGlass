package com.bareglass.app.haptics

import android.graphics.ImageFormat
import android.graphics.RectF
import android.media.Image
import kotlin.math.max
import kotlin.math.roundToInt

/** Reduce la luminosidad de un fotograma a unos 128 puntos, solo de la zona pedida. */
class LumaSampler(private val zone: RectF) {
    var width = 0; private set
    var height = 0; private set
    var out = ByteArray(0); private set
    private var row = ByteArray(0)
    private var sums = IntArray(0)

    fun sample(img: Image) {
        val cr = img.cropRect
        if (width == 0) {
            // El tamaño se fija una vez: si el servidor cambia de calidad, el análisis sigue igual.
            val w = cr.width() * zone.width(); val h = cr.height() * zone.height()
            val k = LONG_SIDE / max(w, h)
            width = ((w * k / 8).roundToInt() * 8).coerceIn(48, LONG_SIDE.toInt())
            height = ((h * k / 8).roundToInt() * 8).coerceIn(48, LONG_SIDE.toInt())
            out = ByteArray(width * height); sums = IntArray(width)
        }
        val plane = img.planes[0]
        val b = plane.buffer
        val ps = plane.pixelStride
        // En vídeo de 10 bits cada punto ocupa 2 bytes y el alto es el segundo.
        val hi = if (img.format != ImageFormat.YUV_420_888 && ps == 2) 1 else 0
        val x0 = cr.left + cr.width() * zone.left; val y0 = cr.top + cr.height() * zone.top
        val sx = cr.width() * zone.width() / width; val sy = cr.height() * zone.height() / height
        val need = (img.width - 1) * ps + 1 + hi
        if (row.size < need) row = ByteArray(need)
        for (y in 0 until height) {
            sums.fill(0)
            for (k in 0 until 4) {
                val yy = (y0 + (y + (k + 0.5f) / 4) * sy).toInt().coerceIn(0, img.height - 1)
                b.position(yy * plane.rowStride)
                b.get(row, 0, minOf(need, b.remaining()))
                for (x in 0 until width) for (j in 0 until 4) {
                    val xx = (x0 + (x + (j + 0.5f) / 4) * sx).toInt().coerceIn(0, img.width - 1)
                    sums[x] += row[xx * ps + hi].toInt() and 0xFF
                }
            }
            for (x in 0 until width) out[y * width + x] = (sums[x] shr 4).toByte()
        }
        b.rewind()
    }

    private companion object { const val LONG_SIDE = 128f }
}
