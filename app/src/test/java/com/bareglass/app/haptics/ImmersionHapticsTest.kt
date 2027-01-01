package com.bareglass.app.haptics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class ImmersionHapticsTest {
    private fun levels(env: AudioEnvelope, rate: Int, seconds: Float, f: (Double) -> Double): List<Int> {
        val out = ArrayList<Int>()
        val n = (rate * seconds).toInt()
        for (i in 0 until n) { val v = env.add(f(i.toDouble() / rate).toFloat()); if (v >= 0) out.add(v) }
        return out
    }

    @Test fun elSilencioNoVibra() {
        val l = levels(AudioEnvelope(48000), 48000, 2f) { 0.0 }
        assertEquals(100, l.size)
        assertTrue(l.all { it == 0 })
    }

    @Test fun losGolpesDeGravesSeNotan() {
        // Bombo a 2 golpes por segundo: 80 Hz durante 100 ms, luego casi silencio.
        val rate = 44100
        val l = levels(AudioEnvelope(rate), rate, 6f) { t -> val ph = t % 0.5; if (ph < 0.1) 0.6 * sin(2 * PI * 80 * t) else 0.003 * sin(2 * PI * 1000 * t) }
        val tail = l.drop(100)                       // tras 2 s ya se ha ajustado al volumen
        val hi = tail.filterIndexed { i, _ -> (i * 20 + 2000) % 500 in 20..80 }
        val lo = tail.filterIndexed { i, _ -> (i * 20 + 2000) % 500 in 300..480 }
        assertTrue("golpes ${hi.average()} frente a pausas ${lo.average()}", hi.average() > 70 && lo.average() < 35)
    }

    @Test fun seAjustaAlVolumenDelVideo() {
        // El mismo ritmo grabado 20 dB más bajo da niveles parecidos.
        val f = { g: Double -> { t: Double -> val ph = t % 0.5; if (ph < 0.1) g * sin(2 * PI * 80 * t) else 0.0 } }
        val a = levels(AudioEnvelope(44100), 44100, 6f, f(0.5)).drop(100).average()
        val b = levels(AudioEnvelope(44100), 44100, 6f, f(0.05)).drop(100).average()
        assertEquals(a, b, 8.0)
    }

    @Test fun ritmoDeUnaSenal() {
        val n = 180
        val sine = FloatArray(n) { sin(2 * PI * it / 24.0).toFloat() }
        val rnd = java.util.Random(3)
        val noise = FloatArray(n) { rnd.nextGaussian().toFloat() }
        assertTrue(AutoZone.rhythm(sine, n, 9, 60) > 0.9f)
        assertTrue(AutoZone.rhythm(noise, n, 9, 60) < 0.4f)
        assertEquals(0f, AutoZone.rhythm(FloatArray(n), n, 9, 60))
    }

    @Test fun zonaAutomaticaEligeLaParteRitmicaYNoSaltaPorPoco() {
        val cols = 10; val rows = 6
        val s = FloatArray(cols * rows)
        for (r in 3 until 6) for (c in 6 until 10) s[r * cols + c] = 1f        // abajo a la derecha
        val g = AutoZone.pick(s, cols, rows, null)
        assertTrue("zona $g", g.contains(8, 4) && !g.contains(1, 1))
        assertEquals("abajo, a la derecha", g.label(cols, rows))
        // Aparece algo un poco mejor en otro sitio: no cambia (histéresis).
        val s2 = s.copyOf(); for (r in 0 until 3) for (c in 0 until 4) s2[r * cols + c] = 1.1f
        assertEquals(g, AutoZone.pick(s2, cols, rows, g))
        // Mucho mejor: sí cambia.
        val s3 = FloatArray(cols * rows); for (r in 0 until 3) for (c in 0 until 4) s3[r * cols + c] = 3f
        assertTrue(AutoZone.pick(s3, cols, rows, g).contains(1, 1))
    }

    @Test fun laVibracionMezclaScriptYSonido() {
        val s = Sync()
        s.script(emptyList(), listOf(Action(0, 40), Action(100_000, 40)))
        var sound = 90
        s.audio = { sound }
        s.audioMix = 0.5f
        val c = s.at(1000, now = 0)
        assertNotNull(c); assertEquals(65, c!!.level)
        // Solo el sonido, y sin script (en directo).
        val live = Sync(); live.audio = { sound }; live.audioMix = 1f
        assertEquals(90, live.at(500, now = 0)!!.level)
        // Sin datos de sonido todavía: manda el script.
        sound = -1
        val s2 = Sync(); s2.script(emptyList(), listOf(Action(0, 40), Action(100_000, 40))); s2.audio = { sound }; s2.audioMix = 0.5f
        assertEquals(40, s2.at(1000, now = 0)!!.level)
    }

    @Test fun intensidad() {
        assertEquals(50, Sync.gainLevel(50, 100))
        assertEquals(100, Sync.gainLevel(80, 150))
        assertEquals(0, Sync.gainLevel(0, 200))
        assertEquals(1, Sync.gainLevel(2, 25))
        assertEquals(50, Sync.gainPos(50, 30))
        assertEquals(35, Sync.gainPos(20, 50))
        assertEquals(100, Sync.gainPos(90, 200))
        // Al cambiar la intensidad la vibración en curso se vuelve a mandar aunque no cambie el script.
        val s = Sync(); s.script(emptyList(), listOf(Action(0, 60), Action(100_000, 60)))
        assertEquals(60, s.at(1000, now = 0)!!.level)
        assertEquals(null, s.at(1016, now = 200))
        s.refreshLevel()
        assertEquals(60, s.at(1032, now = 216)!!.level)
    }
}
