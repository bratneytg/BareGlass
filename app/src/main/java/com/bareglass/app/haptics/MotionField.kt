package com.bareglass.app.haptics

import kotlin.math.abs

/**
 * Movimiento por bloques entre dos fotogramas en gris. Dos niveles: primero a media
 * resolución (saltos grandes) y luego un ajuste fino con precisión de subpíxel.
 */
class MotionField(val w: Int, val h: Int) {
    val cols = (w - 2 * MARGIN) / STEP
    val rows = (h - 2 * MARGIN) / STEP
    val blocks = cols * rows
    val u = FloatArray(blocks)
    val v = FloatArray(blocks)
    val texture = FloatArray(blocks)

    private val hw = w / 2
    private val hh = h / 2
    private var halfPrev = ByteArray(hw * hh)
    private var halfCur = ByteArray(hw * hh)
    private var hasHalf = false

    init { require(cols >= 3 && rows >= 3) { "imagen demasiado pequeña: $w x $h" } }

    fun blockX(i: Int) = MARGIN + (i % cols) * STEP + STEP / 2
    fun blockY(i: Int) = MARGIN + (i / cols) * STEP + STEP / 2

    fun compute(prev: ByteArray, cur: ByteArray) {
        if (hasHalf) { val t = halfPrev; halfPrev = halfCur; halfCur = t } else halve(prev, halfPrev)
        halve(cur, halfCur)
        hasHalf = true
        for (i in 0 until blocks) block(i, prev, cur)
    }

    fun reset() { hasHalf = false }

    private fun halve(src: ByteArray, dst: ByteArray) {
        for (y in 0 until hh) for (x in 0 until hw) {
            val a = 2 * y * w + 2 * x
            dst[y * hw + x] = ((px(src, a) + px(src, a + 1) + px(src, a + w) + px(src, a + w + 1) + 2) shr 2).toByte()
        }
    }

    private fun block(i: Int, prev: ByteArray, cur: ByteArray) {
        val x0 = MARGIN + (i % cols) * STEP
        val y0 = MARGIN + (i / cols) * STEP
        var sum = 0; var sq = 0
        for (y in y0 until y0 + SIZE) for (x in x0 until x0 + SIZE) { val p = px(prev, y * w + x); sum += p; sq += p * p }
        val n = SIZE * SIZE
        val variance = (sq - sum.toFloat() * sum / n) / n
        texture[i] = variance
        if (variance < MIN_VARIANCE) { u[i] = 0f; v[i] = 0f; return }

        // Nivel grueso: bloque de 8x8 a media resolución (16x16 reales).
        val hx = (x0 + SIZE / 2) / 2 - 4
        val hy = (y0 + SIZE / 2) / 2 - 4
        var best = Int.MAX_VALUE; var bx = 0; var by = 0
        for (dy in -COARSE..COARSE) for (dx in -COARSE..COARSE) {
            val c = sad(halfPrev, halfCur, hw, hh, hx, hy, dx, dy, 8, best) + 6 * (abs(dx) + abs(dy))
            if (c < best) { best = c; bx = dx; by = dy }
        }
        // Nivel fino alrededor del resultado y también alrededor de cero.
        bx *= 2; by *= 2
        var fx = 0; var fy = 0
        best = sad(prev, cur, w, h, x0, y0, 0, 0, SIZE, Int.MAX_VALUE)
        for (dy in by - 2..by + 2) for (dx in bx - 2..bx + 2) {
            val c = sad(prev, cur, w, h, x0, y0, dx, dy, SIZE, best) + 3 * (abs(dx) + abs(dy))
            if (c < best) { best = c; fx = dx; fy = dy }
        }
        val c0 = sad(prev, cur, w, h, x0, y0, fx, fy, SIZE, Int.MAX_VALUE)
        u[i] = fx + sub(sad(prev, cur, w, h, x0, y0, fx - 1, fy, SIZE, Int.MAX_VALUE), c0, sad(prev, cur, w, h, x0, y0, fx + 1, fy, SIZE, Int.MAX_VALUE))
        v[i] = fy + sub(sad(prev, cur, w, h, x0, y0, fx, fy - 1, SIZE, Int.MAX_VALUE), c0, sad(prev, cur, w, h, x0, y0, fx, fy + 1, SIZE, Int.MAX_VALUE))
    }

    /** Mínimo de la «V» que forma el SAD; la recta encaja mejor que la parábola. */
    private fun sub(l: Int, c: Int, r: Int): Float {
        if (l == Int.MAX_VALUE || r == Int.MAX_VALUE) return 0f
        val d = maxOf(l, r) - c
        return if (d <= 0) 0f else ((l - r) * 0.5f / d).coerceIn(-0.5f, 0.5f)
    }

    private fun sad(a: ByteArray, b: ByteArray, ww: Int, hhh: Int, x: Int, y: Int, dx: Int, dy: Int, size: Int, stop: Int): Int {
        if (x < 0 || y < 0 || x + size > ww || y + size > hhh) return Int.MAX_VALUE
        val nx = x + dx; val ny = y + dy
        if (nx < 0 || ny < 0 || nx + size > ww || ny + size > hhh) return Int.MAX_VALUE / 2
        var s = 0
        for (j in 0 until size) {
            var p = (y + j) * ww + x
            var q = (ny + j) * ww + nx
            for (k in 0 until size) s += abs(px(a, p++) - px(b, q++))
            if (s >= stop) return s
        }
        return s
    }

    private fun px(a: ByteArray, i: Int) = a[i].toInt() and 0xFF

    companion object {
        const val SIZE = 8
        const val STEP = 8
        const val MARGIN = 4
        const val COARSE = 6
        const val MIN_VARIANCE = 12f
    }
}
