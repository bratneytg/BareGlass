package com.bareglass.app.haptics

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

data class Action(val at: Long, val pos: Int)

data class ScriptOptions(
    /** Recorrido, de 0,3 (corto) a 1 (completo). */
    val range: Float = 1f,
    /** Sensibilidad: con más, también cuentan los movimientos pequeños. De 0 a 1. */
    val sensitivity: Float = 0.5f,
    /** Velocidad máxima en % del recorrido por segundo. */
    val maxSpeed: Int = 400,
    val invert: Boolean = false,
)

class Scripts(val stroke: List<Action>, val vibration: List<Action>)

/** Pasa de la señal continua a los puntos de un funscript. */
object Scripter {
    private class Turn(val i: Int, val t: Long, val p: Float, val high: Boolean, val start: Boolean)

    fun build(track: Track, o: ScriptOptions = ScriptOptions()): Scripts {
        val n = track.size
        if (n < 8) return Scripts(emptyList(), emptyList())
        val t = track.t
        val p = smooth(track)
        val local = localAmplitude(track, p)
        val floor = 1.1f - 0.9f * o.sensitivity.coerceIn(0f, 1f)
        val turns = turns(track, p, local, floor)
        val stroke = stroke(turns, o)
        return Scripts(stroke, vibration(t, p, local, floor, n))
    }

    private fun smooth(tr: Track): FloatArray {
        val n = tr.size
        return FloatArray(n) { i ->
            val a = if (i > 0 && !tr.cut[i]) tr.p[i - 1] else tr.p[i]
            val b = if (i + 1 < n && !tr.cut[i + 1]) tr.p[i + 1] else tr.p[i]
            0.25f * a + 0.5f * tr.p[i] + 0.25f * b
        }
    }

    /** Media de |p| en 3 s, llevada a amplitud entre extremos de un vaivén. */
    private fun localAmplitude(tr: Track, p: FloatArray): FloatArray {
        val n = tr.size; val out = FloatArray(n)
        var a = 0; var b = 0; var sum = 0.0
        for (i in 0 until n) {
            while (b < n && tr.t[b] <= tr.t[i] + 1500) sum += abs(p[b++])
            while (tr.t[a] < tr.t[i] - 1500) sum -= abs(p[a++])
            out[i] = (sum / (b - a)).toFloat() * 3.14f
        }
        return out
    }

    /** Zigzag: un giro cuenta solo si el movimiento contrario supera el umbral. */
    private fun turns(tr: Track, p: FloatArray, local: FloatArray, floor: Float): List<Turn> {
        val out = ArrayList<Turn>()
        var dir = 0; var lo = 0; var hi = 0; var first = true
        for (i in 0 until tr.size) {
            if (tr.cut[i]) { dir = 0; lo = i; hi = i; first = true }
            val th = max(floor, 0.3f * local[i])
            if (dir >= 0 && p[i] >= p[hi]) hi = i
            if (dir <= 0 && p[i] <= p[lo]) lo = i
            if (dir >= 0 && p[hi] - p[i] > th) {
                out.add(Turn(hi, tr.t[hi], p[hi], true, first)); first = false; dir = -1; lo = i
            } else if (dir <= 0 && p[i] - p[lo] > th) {
                out.add(Turn(lo, tr.t[lo], p[lo], false, first)); first = false; dir = 1; hi = i
            }
        }
        return out
    }

    private fun stroke(turns: List<Turn>, o: ScriptOptions): List<Action> {
        val m = turns.size
        if (m < 2) return emptyList()
        // Amplitud de cada recorrido; 0 donde hay un corte o una pausa.
        val amp = FloatArray(m)
        for (i in 1 until m) if (!turns[i].start && turns[i].t - turns[i - 1].t < PAUSE_MS) amp[i] = abs(turns[i].p - turns[i - 1].p)
        val sorted = amp.filter { it > 0 }.sorted()
        if (sorted.isEmpty()) return emptyList()
        val global = sorted[(sorted.size * 0.9f).toInt().coerceAtMost(sorted.size - 1)]
        val near = FloatArray(m)
        var a = 0; var b = 0
        for (i in 0 until m) {
            while (b < m && turns[b].t <= turns[i].t + 20_000) b++
            while (turns[a].t < turns[i].t - 20_000) a++
            var mx = 0f; var k = 0; var sum = 0f
            for (j in a until b) if (amp[j] > 0) { mx = max(mx, amp[j]); sum += amp[j]; k++ }
            near[i] = if (k == 0) global else min(mx, 1.6f * sum / k)
        }
        val pts = ArrayList<FloatArray>()      // [tiempo, desplazamiento -1..1]
        val times = ArrayList<Long>()
        for (i in 0 until m) {
            val l = amp[i]; val r = if (i + 1 < m) amp[i + 1] else 0f
            if (l == 0f && r == 0f) continue
            val mine = if (l > 0 && r > 0) (l + r) / 2 else l + r
            // Mitad comparado con lo cercano, mitad con todo el vídeo: conserva los cambios de intensidad.
            val ref = 0.5f * near[i] + 0.5f * global
            val depth = (mine / ref).pow(0.75f).coerceIn(0.2f, 1f) * o.range
            val s = if (turns[i].high != o.invert) depth else -depth
            // Tras una pausa, quieto hasta justo antes de volver a moverse.
            if (times.isNotEmpty() && turns[i].t - times.last() > PAUSE_MS) {
                val start = turns[i].t - 600
                if (start > times.last() + 100) { pts.add(floatArrayOf(pts.last()[0])); times.add(start) }
            }
            pts.add(floatArrayOf(s)); times.add(turns[i].t)
        }
        return limit(times, FloatArray(pts.size) { 50 + 50 * pts[it][0] }, o.maxSpeed)
    }

    /** Ningún tramo más rápido de lo que el aparato puede seguir: se acorta, no se retrasa. */
    private fun limit(t: List<Long>, p: FloatArray, maxSpeed: Int): List<Action> {
        val kt = ArrayList<Long>(); val kp = ArrayList<Float>()
        for (i in p.indices) {
            if (kt.isNotEmpty() && t[i] - kt.last() < MIN_GAP_MS) continue
            kt.add(t[i]); kp.add(p[i])
        }
        repeat(30) {
            var changed = false
            for (i in 1 until kp.size) {
                val lim = maxSpeed * (kt[i] - kt[i - 1]) / 1000f
                val d = kp[i] - kp[i - 1]
                if (abs(d) > lim + 0.5f) {
                    val cut = (abs(d) - lim) / 2 * if (d > 0) 1 else -1
                    kp[i] -= cut; kp[i - 1] += cut; changed = true
                }
            }
            if (!changed) return@repeat
        }
        // Pasada final hacia delante: garantiza el límite aunque lo anterior no haya convergido.
        val out = ArrayList<Action>()
        for (i in kp.indices) {
            var q = kp[i].roundToInt().coerceIn(0, 100)
            out.lastOrNull()?.let { l ->
                val lim = (maxSpeed * (kt[i] - l.at) / 1000).toInt()
                q = q.coerceIn(l.pos - lim, l.pos + lim)
            }
            out.add(Action(max(0, kt[i]), q))
        }
        return out
    }

    /** Intensidad 0..100 según la velocidad del movimiento, para aparatos que vibran. */
    private fun vibration(t: LongArray, p: FloatArray, local: FloatArray, floor: Float, n: Int): List<Action> {
        val step = 250L
        val end = t[n - 1]
        val bins = ((end - t[0]) / step + 1).toInt()
        val sum = FloatArray(bins); val cnt = FloatArray(bins)
        for (i in 1 until n) {
            val dt = t[i] - t[i - 1]
            if (dt !in 1..1000) continue
            val k = ((t[i] - t[0]) / step).toInt()
            sum[k] += if (local[i] > floor) abs(p[i] - p[i - 1]) * 1000f / dt else 0f
            cnt[k] += 1f
        }
        val raw = FloatArray(bins) { if (cnt[it] > 0) sum[it] / cnt[it] else 0f }
        val sm = FloatArray(bins) { i ->
            var s = 0f; var c = 0
            for (j in max(0, i - 2)..min(bins - 1, i + 2)) { s += raw[j]; c++ }
            s / c
        }
        val s = sm.filter { it > 0 }.sorted()
        if (s.isEmpty()) return emptyList()
        val ref = s[(s.size * 0.95f).toInt().coerceAtMost(s.size - 1)]
        val out = ArrayList<Action>()
        for (i in 0 until bins) {
            val x = sm[i] / ref
            val q = if (x < 0.04f) 0 else (100 * x.pow(0.7f)).roundToInt().coerceIn(10, 100)
            val at = t[0] + i * step
            val isLast = i == bins - 1
            // Solo se guardan los cambios que se notan.
            if (out.isEmpty() || abs(out.last().pos - q) >= 5 || (q == 0) != (out.last().pos == 0) || isLast) {
                if (out.isNotEmpty() && at - out.last().at > step) out.add(Action(at - step, out.last().pos))
                out.add(Action(at, q))
            }
        }
        return out
    }

    /** Intensidad deducida de un script de movimiento ya hecho. */
    fun vibrationOf(a: List<Action>): List<Action> {
        val out = ArrayList<Action>()
        for (i in 1 until a.size) {
            val dt = a[i].at - a[i - 1].at
            if (dt <= 0) continue
            val q = (abs(a[i].pos - a[i - 1].pos) * 1000f / dt / 4f).roundToInt().coerceIn(0, 100)
            if (out.isEmpty() || abs(out.last().pos - q) >= 5) out.add(Action(a[i - 1].at, q))
        }
        if (a.isNotEmpty()) out.add(Action(a.last().at, 0))
        return out
    }

    const val PAUSE_MS = 2500L
    const val MIN_GAP_MS = 90L
}
