package com.bareglass.app

import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2

/**
 * Reconoce gestos de cabeza a partir de la inclinación (pitch) y el ladeo (roll), en grados.
 *  - Dos asentimientos seguidos (bajar y subir la cabeza dos veces) → [Event.NOD_TWICE].
 *  - Ladear la cabeza hacia un hombro y mantenerla ~0,6 s → [Event.TILT_LEFT] / [Event.TILT_RIGHT].
 * Compara con una postura de reposo que se adapta sola (vale tumbado, sentado o de lado),
 * así que los movimientos lentos o quedarse quieto en otra postura no disparan nada.
 */
class HeadGestures {
    enum class Event { NOD_TWICE, TILT_LEFT, TILT_RIGHT }

    private var basePitch = Float.NaN
    private var baseRoll = Float.NaN
    private var lastT = -1L
    private var prevDp = 0f

    // asentimiento en curso
    private var nodStart = -1L
    private var nodDeep = false
    private var firstNodAt = -1L

    // ladeo en curso
    private var tiltStart = -1L
    private var tiltSide = 0
    private var tiltFired = false
    private var offSince = -1L

    private var cooldownUntil = 0L

    fun reset() {
        basePitch = Float.NaN; baseRoll = Float.NaN; lastT = -1L; prevDp = 0f
        nodStart = -1L; nodDeep = false; firstNodAt = -1L
        tiltStart = -1L; tiltSide = 0; tiltFired = false; offSince = -1L
    }

    fun feed(t: Long, pitch: Float, roll: Float): Event? {
        if (basePitch.isNaN()) { basePitch = pitch; baseRoll = roll; lastT = t; return null }
        val dt = (t - lastT).coerceIn(0L, 200L) / 1000f
        lastT = t
        val dp = pitch - basePitch
        val dr = wrap(roll - baseRoll)

        // Postura de reposo: se adapta cuando no hay gesto; si llevas mucho rato en otra postura, se adopta.
        val calm = abs(dp) < 6f && abs(dr) < 8f
        if (calm) {
            val k = (dt / 1.5f).coerceAtMost(1f)
            basePitch += dp * k; baseRoll += dr * k
            offSince = -1L
        } else {
            if (offSince < 0) offSince = t
            if (t - offSince > 5000L) { basePitch = pitch; baseRoll = roll; offSince = -1L; nodStart = -1L; tiltStart = -1L; tiltFired = false; prevDp = 0f; return null }
        }
        val before = prevDp
        prevDp = dp
        if (t < cooldownUntil) return null

        // ---- asentimiento: bajar ≥ 10° y volver en menos de 0,7 s, con la cabeza recta
        if (abs(dr) < 15f) {
            // Empieza solo al cruzar hacia abajo: mirar abajo un buen rato no cuenta como asentimiento.
            if (nodStart < 0 && before >= -NOD_DEG * 0.5f && dp < -NOD_DEG * 0.5f) { nodStart = t; nodDeep = false }
            if (nodStart >= 0) {
                if (dp < -NOD_DEG) nodDeep = true
                if (t - nodStart > 700L) nodStart = -1L
                else if (dp > -3f) {
                    val done = nodDeep
                    nodStart = -1L
                    if (done) {
                        if (firstNodAt >= 0 && t - firstNodAt <= 1400L) {
                            firstNodAt = -1L; cooldownUntil = t + 1500L
                            return Event.NOD_TWICE
                        }
                        firstNodAt = t
                    }
                }
            }
        } else nodStart = -1L
        if (firstNodAt >= 0 && t - firstNodAt > 1400L) firstNodAt = -1L

        // ---- ladeo: ≥ 20° hacia un lado durante 0,6 s; se rearma al volver al centro
        val side = if (dr > TILT_DEG) 1 else if (dr < -TILT_DEG) -1 else 0
        if (abs(dr) < 10f) { tiltFired = false; tiltStart = -1L; tiltSide = 0 }
        if (side != 0 && !tiltFired && abs(dp) < 20f) {
            if (side != tiltSide) { tiltSide = side; tiltStart = t }
            else if (t - tiltStart >= 600L) {
                tiltFired = true; cooldownUntil = t + 500L
                return if (side > 0) Event.TILT_RIGHT else Event.TILT_LEFT
            }
        }
        return null
    }

    private fun wrap(a: Float): Float { var x = a; while (x > 180f) x -= 360f; while (x < -180f) x += 360f; return x }

    companion object {
        const val NOD_DEG = 10f
        const val TILT_DEG = 20f

        /**
         * Inclinación y ladeo (grados) a partir de la matriz de [HeadTracker] (4x4 por filas, pantalla → mundo).
         * Inclinación positiva = mirar arriba; ladeo positivo = oreja derecha hacia el hombro.
         */
        fun angles(m: FloatArray, out: FloatArray) {
            val lz = -m[10]                           // hacia dónde miras (−z de la pantalla), componente vertical
            out[0] = Math.toDegrees(asin(lz.coerceIn(-1f, 1f).toDouble())).toFloat()
            val rightZ = m[8]; val upZ = m[9]
            out[1] = Math.toDegrees(atan2(-rightZ.toDouble(), upZ.toDouble())).toFloat()
        }
    }
}
