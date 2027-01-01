package com.bareglass.app.haptics

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class HapticsCoreTest {
    private val w = 128
    private val h = 72

    /** Un objeto con textura que sube y baja a [hz] sobre un fondo quieto. */
    private fun frames(seconds: Int, hz: Double, amp: Double, use: (ByteArray, Long) -> Unit) {
        val r = Random(4)
        fun texture(n: Int, base: Int) = Array(n) { IntArray(n) }.also { a ->
            val c = Array(n / 3 + 2) { IntArray(n / 3 + 2) { base + r.nextInt(110) - 55 } }
            for (y in 0 until n) for (x in 0 until n) a[y][x] = c[y / 3][x / 3]
        }
        val bg = texture(160, 90); val ob = texture(60, 160); val f = ByteArray(w * h)
        for (i in 0 until seconds * 30) {
            val dy = amp * sin(2 * PI * hz * i / 30)
            for (y in 0 until h) for (x in 0 until w) {
                val oy = y - 20 - dy; val k = oy.toInt(); val q = oy - k
                f[y * w + x] = (if (x in 40..85 && oy >= 1 && oy < 35) ob[k][x - 40] * (1 - q) + ob[k + 1][x - 40] * q else bg[y][x].toDouble()).toInt().toByte()
            }
            use(f, i * 1000L / 30)
        }
    }

    @Test fun sigueElRitmo() {
        val a = MotionAnalyzer(w, h)
        frames(20, 1.5, 7.0) { f, t -> a.addFrame(f, t) }
        val s = Scripter.build(a.finish()).stroke
        assertTrue("puntos: ${s.size}", s.size in 56..62)                 // 20 s · 1,5 Hz · 2 giros
        for (p in s) { val c = (p.at / 1000.0 * 1.5 * 2 - 0.5); assertTrue("desfase en ${p.at}", abs(c - Math.round(c)) < 0.3) }
        for (i in 1 until s.size) assertTrue(abs(s[i].pos - s[i - 1].pos) * 1000 <= 401 * (s[i].at - s[i - 1].at))
    }

    @Test fun quietoNoInventaNada() {
        val a = MotionAnalyzer(w, h)
        frames(10, 0.0, 0.0) { f, t -> a.addFrame(f, t) }
        assertTrue(Scripter.build(a.finish()).stroke.isEmpty())
    }

    private fun track(from: Long, to: Long) = Track().also { t -> for (x in from..to step 33) t.add(x, 5f * sin(x / 100.0).toFloat(), x == from) }

    @Test fun losTramosSeUnenYSeGuardan() {
        val l = MotionLog(); l.durationMs = 100_000
        l.add(track(40_000, 60_000)); l.add(track(0, 20_000))
        assertEquals(-1L, l.coveredUntil(30_000)); assertTrue(l.coveredUntil(50_000) > 59_000)
        assertTrue(l.firstGap() in 19_900..20_000); assertFalse(l.complete)
        l.add(track(20_010, 39_990)); l.add(track(60_010, 99_000))
        assertTrue(l.complete); assertTrue(l.coveredUntil(5) > 98_000)
        val b = ByteArrayOutputStream(); l.write(DataOutputStream(b))
        val m = MotionLog.read(DataInputStream(ByteArrayInputStream(b.toByteArray())))!!
        val x = l.merged(null); val y = m.merged(null)
        assertEquals(x.size, y.size); assertEquals(x.t[x.size - 1], y.t[y.size - 1]); assertEquals(x.p[777], y.p[777], 0f)
        for (i in 1 until x.size) assertTrue(x.t[i] > x.t[i - 1])
    }

    @Test fun lasOrdenesCreceConElScript() {
        // El reloj de las órdenes (now) avanza como el vídeo: Sync limita cuántas se mandan por segundo.
        val s = Sync()
        assertNull(s.at(0, now = 0))
        s.script(listOf(Action(500, 90), Action(1000, 10)), emptyList())
        val c = s.at(20, now = 20)!!
        assertEquals(90, c.move!!.pos); assertTrue("arranque suave", c.move!!.ms >= 480)
        assertNull(s.at(40, now = 40))
        s.script(listOf(Action(500, 90), Action(1000, 10), Action(1500, 80)), emptyList())
        assertNull(s.at(60, now = 60))
        assertEquals(10, s.at(505, now = 505)!!.move!!.pos); assertEquals(80, s.at(1001, now = 1001)!!.move!!.pos)
        assertNull(s.at(1501, now = 1501))
        s.script(listOf(Action(500, 90), Action(60_000, 10)), emptyList())
        assertNull("no arrastra un movimiento por un hueco sin analizar", s.at(1520, now = 1520))
        assertEquals("tras un salto se recoloca despacio", 700, s.at(59_900, now = 59_900)!!.move!!.ms)
    }

    @Test fun reconoceElVideoAunqueCambieElEnlace() {
        val p = "https://web.test/ver?v=12"
        assertEquals(ScriptKeys.of("https://cdn1.test/abc/video.mp4?token=1", p), ScriptKeys.of("https://cdn2.test/xyz/video.mp4?token=2", p))
        assertEquals(ScriptKeys.of("https://a.test/v.m3u8?exp=1", null), ScriptKeys.of("https://a.test/v.m3u8?exp=2", null))
        assertNotEquals(ScriptKeys.of("https://a.test/play?id=1", null), ScriptKeys.of("https://a.test/play?id=2", null))
    }

    @Test fun leeFunscriptsAjenos() {
        val a = Funscript.parse("""{"inverted":true, "actions":[{"pos":100,"at":900,"x":1},{"at":100.0,"pos":0}],"range":90}""")
        assertEquals(listOf(Action(100, 100), Action(900, 0)), a)
        assertEquals(a, Funscript.parse(Funscript.toJson(a, "un \"título\"", 5000)))
        assertTrue(Funscript.parse("hola").isEmpty())
    }
}
