package com.bareglass.app.haptics

import kotlin.math.max
import kotlin.math.sqrt

/**
 * Zona automática: busca la parte de la imagen donde el movimiento es más rítmico (un vaivén que se
 * repite cada 0,3–2 s) y se queda con ella. Cambia de zona solo si otra es claramente mejor.
 */
object AutoZone {
    /** Rectángulo de bloques: columnas [c0, c1) y filas [r0, r1). */
    data class Region(val c0: Int, val r0: Int, val c1: Int, val r1: Int) {
        fun contains(c: Int, r: Int) = c in c0 until c1 && r in r0 until r1
        fun label(cols: Int, rows: Int): String {
            val cx = (c0 + c1) / 2f / cols; val cy = (r0 + r1) / 2f / rows
            val v = if (cy < 0.38f) "arriba" else if (cy > 0.62f) "abajo" else "en medio"
            val h = if (cx < 0.38f) "a la izquierda" else if (cx > 0.62f) "a la derecha" else "en el centro"
            return "$v, $h"
        }
    }

    /**
     * Cuánto se repite una señal (0..1): el mayor parecido consigo misma desplazada entre [minLag] y [maxLag] muestras.
     */
    fun rhythm(x: FloatArray, n: Int, minLag: Int, maxLag: Int): Float {
        if (n < minLag * 2 + 4) return 0f
        var e0 = 0f
        for (i in 0 until n) e0 += x[i] * x[i]
        if (e0 <= 1e-6f) return 0f
        var best = 0f
        val top = minOf(maxLag, n / 2)
        var lag = minLag
        while (lag <= top) {
            var c = 0f; var a = 0f; var b = 0f
            for (i in 0 until n - lag) { val p = x[i]; val q = x[i + lag]; c += p * q; a += p * p; b += q * q }
            val r = c / sqrt(max(a * b, 1e-12f))
            if (r > best) best = r
            lag += if (lag < 12) 1 else 2
        }
        return best.coerceIn(0f, 1f)
    }

    /** Elige la zona (la mitad del ancho y el 60 % del alto, más o menos) con más puntuación. */
    fun pick(score: FloatArray, cols: Int, rows: Int, prev: Region?): Region {
        val w = max(2, (cols + 1) / 2).coerceAtMost(cols)
        val h = max(2, (rows * 3 + 4) / 5).coerceAtMost(rows)
        var best: Region? = null; var bestS = -1f
        for (r0 in 0..rows - h) for (c0 in 0..cols - w) {
            val s = sum(score, cols, Region(c0, r0, c0 + w, r0 + h))
            if (s > bestS) { bestS = s; best = Region(c0, r0, c0 + w, r0 + h) }
        }
        val b = best ?: return Region(0, 0, cols, rows)
        if (prev != null && prev.c1 <= cols && prev.r1 <= rows && sum(score, cols, prev) >= 0.75f * bestS) return prev
        return b
    }

    fun sum(score: FloatArray, cols: Int, g: Region): Float {
        var s = 0f
        for (r in g.r0 until g.r1) for (c in g.c0 until g.c1) s += score[r * cols + c]
        return s
    }

    /** Peso de un bloque: dentro de la zona cuenta entero; fuera casi nada (para no perder del todo el resto). */
    const val OUTSIDE = 0.15f
}
