package com.bareglass.app

import android.media.audiofx.DynamicsProcessing
import android.os.Build
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Sonido que sale de la pantalla: al girar la cabeza a la derecha, la pantalla queda a tu izquierda y se oye
 * más por el oído izquierdo (y un poco más bajo si le das la espalda). Usa un efecto de audio del propio
 * Android sobre el sonido del vídeo, aplicado justo antes del altavoz: responde al momento y no pide permisos.
 */
class SpatialAudio {
    private var dp: Any? = null          // DynamicsProcessing (Android 9+)
    private var session = 0
    private var lastL = 0f
    private var lastR = 0f
    var failed = false; private set

    val supported: Boolean get() = Build.VERSION.SDK_INT >= 28

    /** Engancha el efecto al sonido del reproductor. */
    fun attach(audioSession: Int): Boolean {
        if (!supported || audioSession <= 0) return false
        if (dp != null && session == audioSession) return true
        release()
        return try {
            val cfg = DynamicsProcessing.Config.Builder(DynamicsProcessing.VARIANT_FAVOR_TIME_RESOLUTION, 2, false, 0, false, 0, false, 0, false).build()
            val d = DynamicsProcessing(0, audioSession, cfg)
            d.setEnabled(true)
            dp = d; session = audioSession; lastL = 0f; lastR = 0f; failed = false
            true
        } catch (e: Throwable) {
            failed = true
            AppLog.warn("Sonido", "Este móvil no deja mover el sonido con la cabeza (" + (e.message ?: e.javaClass.simpleName) + ").")
            false
        }
    }

    /** [yaw]: cuánto has girado la cabeza desde el centro, en radianes (positivo = a la derecha). */
    fun update(yaw: Float) {
        val (l, r) = gainsDb(yaw)
        if (abs(l - lastL) < 0.25f && abs(r - lastR) < 0.25f) return
        set(l, r)
    }

    /** Vuelve a dejar el sonido como estaba (sin quitar el efecto). */
    fun center() = set(0f, 0f)

    private fun set(l: Float, r: Float) {
        if (Build.VERSION.SDK_INT < 28) return
        val d = dp as? DynamicsProcessing ?: return
        try {
            d.setInputGainbyChannel(0, l); d.setInputGainbyChannel(1, r)
            lastL = l; lastR = r
        } catch (_: Throwable) { }
    }

    fun release() {
        if (Build.VERSION.SDK_INT >= 28) (dp as? DynamicsProcessing)?.let { runCatching { it.setEnabled(false); it.release() } }
        dp = null; session = 0
    }

    companion object {
        /**
         * Ganancia (dB) de cada oído para la pantalla vista con la cabeza girada [yaw] radianes.
         * Reparto de potencia constante: de frente 0 dB en los dos; a un lado, +3 dB en el cercano y −12 dB en el lejano.
         */
        fun gainsDb(yaw: Float): Pair<Float, Float> {
            var y = yaw.toDouble()
            while (y > PI) y -= 2 * PI
            while (y < -PI) y += 2 * PI
            val pan = (-sin(y)).coerceIn(-1.0, 1.0)            // dónde queda la pantalla: −1 izquierda, +1 derecha
            val a = (pan + 1) * PI / 4
            val back = 0.72 + 0.28 * minOf(1.0, 1.0 + cos(y))   // de espaldas, algo más bajo (de lado, igual)
            val gl = max(cos(a) * sqrt(2.0), 0.25) * back
            val gr = max(sin(a) * sqrt(2.0), 0.25) * back
            return Pair((20 * log10(gl)).toFloat(), (20 * log10(gr)).toFloat())
        }
    }
}
