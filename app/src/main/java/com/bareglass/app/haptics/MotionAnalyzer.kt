package com.bareglass.app.haptics

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/** Posición relativa del movimiento dominante, en píxeles de la imagen reducida. */
class Track {
    var t = LongArray(4096); private set
    var p = FloatArray(4096); private set
    /** 1 en la primera muestra tras un corte de plano. */
    var cut = BooleanArray(4096); private set
    var size = 0; private set
    fun append(o: Track) { for (i in 0 until o.size) add(o.t[i], o.p[i], o.cut[i] || i == 0) }
    fun add(time: Long, pos: Float, isCut: Boolean) {
        if (size == t.size) { t = t.copyOf(size * 2); p = p.copyOf(size * 2); cut = cut.copyOf(size * 2) }
        t[size] = time; p[size] = pos; cut[size] = isCut; size++
    }
}

/**
 * Convierte fotogramas en una única señal de vaivén. Trabaja por ventanas, así que la
 * memoria no crece con la imagen y la duración del vídeo no tiene límite práctico.
 *
 * En cada ventana busca el patrón que mejor explica el movimiento de todos los bloques
 * (primera componente principal), sea cual sea su dirección o su sitio en la imagen.
 */
class MotionAnalyzer(private val w: Int, private val h: Int, private val auto: Boolean = false) {
    private val field = MotionField(w, h)
    private val dims = field.blocks * 2
    private var prev: ByteArray? = null
    private var prevT = 0L
    private val rows = ArrayList<FloatArray>()
    private val times = ArrayList<Long>()
    private var tail = FloatArray(0)          // mitad final de la ventana anterior, ya ponderada
    private var tailRaw = FloatArray(0)
    private var newSegment = true
    private var diffAvg = 8f
    val track = Track()
    var cuts = 0; private set
    /** Zona automática: la elegida ahora y cuántas veces ha cambiado. */
    var region: AutoZone.Region? = null; private set
    var regionChanges = 0; private set
    val regionLabel: String get() = region?.label(this.field.cols, this.field.rows) ?: "toda la imagen"

    private val border = (0 until field.blocks).filter {
        val c = it % field.cols; val r = it / field.cols
        c == 0 || c == field.cols - 1 || r == 0
    }.toIntArray()

    fun addFrame(y: ByteArray, timeMs: Long) {
        val before = prev
        if (before == null) { prev = y.copyOf(); prevT = timeMs; return }
        val dt = timeMs - prevT
        if (dt <= 0) return
        val diff = meanDiff(before, y)
        if (dt > 1000 || (diff > 28f && diff > 3.2f * diffAvg)) {
            endSegment(); cuts++
            field.reset()
        } else {
            diffAvg += 0.05f * (diff - diffAvg)
            field.compute(before, y)
            push(dt, timeMs)
        }
        System.arraycopy(y, 0, before, 0, y.size)
        prevT = timeMs
    }

    fun finish(): Track { endSegment(); return track }

    private fun meanDiff(a: ByteArray, b: ByteArray): Float {
        var s = 0; var n = 0; var i = 0
        while (i < a.size) { s += abs((a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF)); n++; i += 3 }
        return s.toFloat() / n
    }

    private fun push(dt: Long, t: Long) {
        // Movimiento de cámara: mediana del borde, solo si casi todo el borde coincide.
        val bu = FloatArray(border.size); val bv = FloatArray(border.size); var n = 0
        for (i in border) if (field.texture[i] >= MotionField.MIN_VARIANCE) { bu[n] = field.u[i]; bv[n] = field.v[i]; n++ }
        var cu = 0f; var cv = 0f
        if (n >= border.size / 3) {
            val mu = median(bu, n); val mv = median(bv, n)
            var agree = 0
            for (k in 0 until n) if (abs(bu[k] - mu) < 0.6f && abs(bv[k] - mv) < 0.6f) agree++
            if (agree > n * 0.6f) { cu = mu; cv = mv }
        }
        val k = 1000f / dt
        val row = FloatArray(dims)
        for (i in 0 until field.blocks) if (field.texture[i] >= MotionField.MIN_VARIANCE) {
            row[2 * i] = (field.u[i] - cu) * k
            row[2 * i + 1] = (field.v[i] - cv) * k
        }
        rows.add(row); times.add(t)
        if (times.last() - times.first() >= WINDOW_MS) window(last = false)
    }

    private fun endSegment() {
        if (rows.size >= 8) window(last = true) else flushTail()
        rows.clear(); times.clear(); tail = FloatArray(0); tailRaw = FloatArray(0); newSegment = true
    }

    private fun flushTail() {
        for (i in tailRaw.indices) if (i < times.size) emit(times[i], tailRaw[i])
    }

    private fun emit(t: Long, p: Float) { track.add(t, p, newSegment); newSegment = false }

    private fun window(last: Boolean) {
        val n = rows.size
        val pos = dominant(n)
        val ov = minOf(tailRaw.size, n)
        if (ov > 4) {
            // El signo de una componente principal es arbitrario: se hereda de la ventana anterior.
            var c = 0f; var a = 1e-6f; var b = 1e-6f
            for (i in 0 until ov) { c += pos[i] * tailRaw[i]; a += pos[i] * pos[i]; b += tailRaw[i] * tailRaw[i] }
            if (c / sqrt(a * b) < -0.15f) for (i in 0 until n) pos[i] = -pos[i]
        }
        for (i in 0 until ov) { val f = (i + 0.5f) / ov; pos[i] = pos[i] * f + tailRaw[i] * (1 - f) }
        val out = if (last) n else n / 2
        for (i in 0 until out) emit(times[i], pos[i])
        if (!last) {
            tailRaw = pos.copyOfRange(out, n)
            rows.subList(0, out).clear(); times.subList(0, out).clear()
        }
    }

    private fun dominant(n: Int): FloatArray {
        val x = Array(n) { rows[it].copyOf() }
        // Sin media por canal (deriva lenta) y con un suavizado corto en el tiempo.
        for (d in 0 until dims) {
            var m = 0f
            for (i in 0 until n) m += x[i][d]
            m /= n
            var a = x[0][d] - m; var b = a
            for (i in 0 until n) {
                val c = if (i + 1 < n) x[i + 1][d] - m else b
                x[i][d] = 0.25f * a + 0.5f * b + 0.25f * c
                a = b; b = c
            }
        }
        if (auto) focusRhythm(x, n)
        // Arranque: el canal con más energía.
        var bestD = 0; var bestE = 0f
        for (d in 0 until dims) { var e = 0f; for (i in 0 until n) e += x[i][d] * x[i][d]; if (e > bestE) { bestE = e; bestD = d } }
        val pos = FloatArray(n)
        if (bestE <= 1e-3f) return pos
        var s = FloatArray(n) { x[it][bestD] }
        val v = FloatArray(dims)
        repeat(12) {
            v.fill(0f)
            for (i in 0 until n) { val si = s[i]; val r = x[i]; for (d in 0 until dims) v[d] += si * r[d] }
            var norm = 0f
            for (q in v) norm += q * q
            norm = sqrt(max(norm, 1e-12f))
            for (d in 0 until dims) v[d] /= norm
            s = FloatArray(n) { i -> var a = 0f; val r = x[i]; for (d in 0 until dims) a += r[d] * v[d]; a }
        }
        var scale = 0f; var up = 0f; var any = 0f
        for (d in 0 until dims) {
            val q = v[d]; scale += abs(q) * q * q
            if (d and 1 == 1) up -= q * abs(q)
            any += q * abs(q)
        }
        val sign = if (abs(up) > 0.05f) (if (up > 0) 1f else -1f) else if (any >= 0) 1f else -1f
        // Velocidad -> posición, y fuera lo más lento que unos 2,5 s.
        var acc = 0f
        for (i in 0 until n) {
            val dt = if (i == 0) 0.033f else (times[i] - times[i - 1]) / 1000f
            acc += s[i] * scale * sign * dt
            pos[i] = acc
        }
        return detrend(pos, n)
    }

    /** Zona automática: apaga casi del todo los bloques fuera de la parte más rítmica de la imagen. */
    private fun focusRhythm(x: Array<FloatArray>, n: Int) {
        val span = (times[n - 1] - times[0]).coerceAtLeast(1L) / 1000f
        val fps = (n - 1) / span
        val minLag = (0.3f * fps + 0.5f).toInt().coerceAtLeast(2)
        val maxLag = (2.0f * fps + 0.5f).toInt().coerceAtLeast(minLag + 1)
        val blocks = field.blocks
        val energy = FloatArray(blocks)
        val rhythm = FloatArray(blocks)
        val buf = FloatArray(n)
        var maxE = 0f
        for (b in 0 until blocks) {
            var e = 0f
            for (i in 0 until n) { val u = x[i][2 * b]; val v = x[i][2 * b + 1]; e += u * u + v * v }
            energy[b] = e; if (e > maxE) maxE = e
        }
        if (maxE <= 1e-3f) return
        for (b in 0 until blocks) {
            if (energy[b] < maxE * 0.02f) continue
            var best = 0f
            for (k in 0..1) { for (i in 0 until n) buf[i] = x[i][2 * b + k]; best = max(best, AutoZone.rhythm(buf, n, minLag, maxLag)) }
            rhythm[b] = best
        }
        val score = FloatArray(blocks) { b -> val r = rhythm[b]; if (r < 0.3f) 0f else r * r * sqrt(energy[b] / maxE) }
        if ((score.maxOrNull() ?: 0f) <= 1e-4f) return
        val g = AutoZone.pick(score, field.cols, field.rows, region)
        if (g != region) { if (region != null) regionChanges++; region = g }
        for (b in 0 until blocks) {
            if (g.contains(b % field.cols, b / field.cols)) continue
            for (i in 0 until n) { x[i][2 * b] *= AutoZone.OUTSIDE; x[i][2 * b + 1] *= AutoZone.OUTSIDE }
        }
    }

    private fun detrend(p: FloatArray, n: Int): FloatArray {
        val out = FloatArray(n)
        var a = 0; var b = 0; var sum = 0.0
        for (i in 0 until n) {
            while (b < n && times[b] <= times[i] + TREND_MS / 2) sum += p[b++]
            while (times[a] < times[i] - TREND_MS / 2) sum -= p[a++]
            out[i] = p[i] - (sum / (b - a)).toFloat()
        }
        return out
    }

    private fun median(a: FloatArray, n: Int): Float { val c = a.copyOf(n); c.sort(); return c[n / 2] }

    companion object {
        const val WINDOW_MS = 6000L
        const val TREND_MS = 2400L
    }
}
