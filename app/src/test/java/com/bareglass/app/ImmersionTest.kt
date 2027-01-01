package com.bareglass.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI

class ImmersionTest {
    /** Reproduce una trayectoria de cabeza a 60 Hz y devuelve los gestos reconocidos. */
    private fun run(ms: Int, f: (Long) -> Pair<Float, Float>): List<HeadGestures.Event> {
        val g = HeadGestures()
        val out = ArrayList<HeadGestures.Event>()
        var t = 0L
        while (t <= ms) { val (p, r) = f(t); g.feed(t, p, r)?.let { out.add(it) }; t += 16 }
        return out
    }

    /** Un asentimiento: baja [deg] grados y vuelve, en 300 ms, empezando en [at]. */
    private fun nod(t: Long, at: Long, deg: Float = 18f): Float {
        val x = t - at
        return when { x < 0 || x > 300 -> 0f; x < 150 -> -deg * x / 150f; else -> -deg * (300 - x) / 150f }
    }

    @Test fun dosAsentimientosPausan() {
        val e = run(4000) { t -> Pair(5f + nod(t, 1000) + nod(t, 1550), 2f) }
        assertEquals(listOf(HeadGestures.Event.NOD_TWICE), e)
    }

    @Test fun unSoloAsentimientoNoHaceNada() {
        assertTrue(run(4000) { t -> Pair(nod(t, 1000), 0f) }.isEmpty())
    }

    @Test fun asentimientosSeparadosNoCuentan() {
        assertTrue(run(6000) { t -> Pair(nod(t, 1000) + nod(t, 3500), 0f) }.isEmpty())
    }

    @Test fun mirarAbajoUnRatoNoEsUnGesto() {
        // Baja 35° en 1,5 s, se queda 2 s y vuelve en 1,5 s (como para abrir el menú VR).
        val e = run(8000) { t ->
            val p = when { t < 1000 -> 0f; t < 2500 -> -35f * (t - 1000) / 1500f; t < 4500 -> -35f; t < 6000 -> -35f * (6000 - t) / 1500f; else -> 0f }
            Pair(p, 0f)
        }
        assertTrue("eventos: $e", e.isEmpty())
    }

    @Test fun ladearLaCabezaCambiaLaIntensidadUnaVezPorGesto() {
        val tilt = { t: Long, from: Long, deg: Float -> if (t in from..from + 1200) deg else 0f }
        val e = run(6000) { t -> Pair(0f, tilt(t, 1000, 28f) + tilt(t, 3500, -28f)) }
        assertEquals(listOf(HeadGestures.Event.TILT_RIGHT, HeadGestures.Event.TILT_LEFT), e)
    }

    @Test fun ladeoCortoNoCuenta() {
        assertTrue(run(4000) { t -> Pair(0f, if (t in 1000..1300) 28f else 0f) }.isEmpty())
    }

    @Test fun tumbadoDeLadoNoDisparaNada() {
        assertTrue(run(6000) { _ -> Pair(-10f, 85f) }.isEmpty())
    }

    @Test fun angulosDeLaMatriz() {
        val out = FloatArray(2)
        // De frente y recto: la pantalla mira al horizonte (−z pantalla = norte, y pantalla = arriba).
        HeadGestures.angles(floatArrayOf(1f, 0f, 0f, 0f, 0f, 0f, -1f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 1f), out)
        assertEquals(0f, out[0], 0.5f); assertEquals(0f, out[1], 0.5f)
    }

    @Test fun ordenesDeVoz() {
        assertEquals(VoiceCmd.PAUSE, VoiceCommands.parse("Pausa"))
        assertEquals(VoiceCmd.PAUSE, VoiceCommands.parse("para"))
        assertEquals(VoiceCmd.PLAY, VoiceCommands.parse("sigue por favor"))
        assertEquals(VoiceCmd.STRONGER, VoiceCommands.parse("más fuerte"))
        assertEquals(VoiceCmd.SOFTER, VoiceCommands.parse("Más suave"))
        assertEquals(VoiceCmd.SOFTER, VoiceCommands.parse("un poco menos"))
        assertEquals(VoiceCmd.BACK, VoiceCommands.parse("atrás"))
        assertEquals(VoiceCmd.FORWARD, VoiceCommands.parse("adelante"))
        assertEquals(VoiceCmd.RECENTER, VoiceCommands.parse("centrar"))
        // Frases largas (diálogo del vídeo) no cuentan aunque contengan una orden.
        assertNull(VoiceCommands.parse("vamos para la casa de mi madre"))
        assertNull(VoiceCommands.parse("hola"))
        assertNull(VoiceCommands.parse(""))
    }

    @Test fun sonidoQueGiraConLaCabeza() {
        val (l0, r0) = SpatialAudio.gainsDb(0f)
        assertEquals(0f, l0, 0.01f); assertEquals(0f, r0, 0.01f)
        // Cabeza girada a la derecha: la pantalla queda a la izquierda.
        val (l, r) = SpatialAudio.gainsDb((PI / 2).toFloat())
        assertTrue("izquierda $l derecha $r", l > 2.5f && r < -11f)
        val (l2, r2) = SpatialAudio.gainsDb((-PI / 4).toFloat())
        assertTrue("a la izquierda 45°: $l2 / $r2", r2 > 0f && l2 < 0f)
        // De espaldas se oye centrado pero más bajo.
        val (lb, rb) = SpatialAudio.gainsDb(PI.toFloat())
        assertEquals(lb, rb, 0.5f); assertTrue(lb < -2f)
    }

    @Test fun camaraDerechaConElMovilApaisado() {
        // Con la pantalla girada 90°, «arriba» en la vista es el lado derecho (+u) de la textura, que llega en vertical.
        val r = StereoRenderer.camRotation(90)
        assertEquals(1f, r[0] * 0f + r[1] * 1f, 0f); assertEquals(0f, r[2] * 0f + r[3] * 1f, 0f)
        // «derecha» en la vista es −v.
        assertEquals(0f, r[0] * 1f + r[1] * 0f, 0f); assertEquals(-1f, r[2] * 1f + r[3] * 0f, 0f)
        // El otro apaisado es exactamente el giro opuesto, y 450° = 90°.
        val o = StereoRenderer.camRotation(270)
        for (k in 0..3) assertEquals(-r[k], o[k], 0f)
        assertTrue(StereoRenderer.camRotation(450).contentEquals(r))
    }
}
