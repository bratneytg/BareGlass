package com.bareglass.app.haptics

import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max

/**
 * Convierte el sonido en un nivel 0..100 cada [HOP_MS] ms, con más peso para los graves (el ritmo).
 * Se ajusta solo al volumen de cada vídeo: lo que cuenta son los golpes, no lo alto que esté grabado.
 */
class AudioEnvelope(private val rate: Int) {
    private val hop = max(1, rate * HOP_MS / 1000)
    private val lpA = (1.0 - exp(-2.0 * Math.PI * 150.0 / rate)).toFloat()
    private var lp = 0f
    private var sumAll = 0.0
    private var sumBass = 0.0
    private var n = 0
    private var peakAll = -60f
    private var peakBass = -60f
    private var out = 0f

    /** Una muestra mono en -1..1. Devuelve el nivel al cerrar cada tramo, o -1. */
    fun add(x: Float): Int {
        lp += lpA * (x - lp)
        sumAll += (x * x).toDouble(); sumBass += (lp * lp).toDouble()
        if (++n < hop) return -1
        val dbAll = db(sumAll / n); val dbBass = db(sumBass / n)
        sumAll = 0.0; sumBass = 0.0; n = 0
        // El pico baja despacio (unos 8 s para 6 dB): sigue al volumen general del vídeo.
        peakAll = max(dbAll, peakAll - DECAY); peakBass = max(dbBass, peakBass - DECAY)
        val v = 0.6f * norm(dbBass, peakBass) + 0.4f * norm(dbAll, peakAll)
        // Sube al instante (golpes) y cae suave.
        out = if (v > out) v else out * 0.82f + v * 0.18f
        return (out * 100f + 0.5f).toInt().coerceIn(0, 100)
    }

    private fun db(ms: Double): Float = if (ms < 1e-10) -100f else (10.0 * log10(ms)).toFloat()
    private fun norm(d: Float, peak: Float): Float = if (peak < -55f) 0f else ((d - (peak - RANGE)) / RANGE).coerceIn(0f, 1f)

    companion object {
        const val HOP_MS = 20
        const val RANGE = 24f
        const val DECAY = 6f / (8000f / HOP_MS)
    }
}
