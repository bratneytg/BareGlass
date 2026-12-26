package com.bareglass.app.haptics

/** Decide qué orden toca enviar según el punto del vídeo. Cada tramo se manda una sola vez. */
class Sync {
    private var stroke: List<Action> = emptyList()
    private var vib: List<Action> = emptyList()

    /** Se puede cambiar en marcha: mientras ves el vídeo el script va creciendo. */
    fun script(s: List<Action>, v: List<Action>) { stroke = s; vib = v }

    class Move(val pos: Int, val ms: Int)
    class Command(val move: Move?, val level: Int?)

    private var next = -1L
    private var level = -1
    private var last = -1L
    var active = false; private set

    fun reset() { next = -1L; level = -1; last = -1; active = false }

    fun at(t: Long): Command? {
        // Un salto en el vídeo obliga a recolocarse despacio.
        val jump = last < 0 || t < last - 200 || t > last + 1000
        last = t
        var mv: Move? = null
        val i = index(stroke, t)
        val at = if (i < stroke.size) stroke[i].at else -1L
        // Un hueco sin analizar no es un tramo lento: se espera a que haya script.
        if (i < stroke.size && at - t <= MAX_AHEAD_MS && (at != next || jump)) {
            val ms = (stroke[i].at - t).toInt()
            mv = Move(stroke[i].pos, if (jump) maxOf(ms, 700) else maxOf(ms, 60))
        }
        if (mv != null || at < 0) next = at
        val q = value(t)
        val lv = if (q != level && (kotlin.math.abs(q - level) >= 4 || q == 0)) q else null
        if (lv != null) level = lv
        if (mv == null && lv == null) return null
        active = true
        return Command(mv, lv)
    }

    private fun value(t: Long): Int {
        if (vib.isEmpty()) return 0
        val i = index(vib, t)
        if (i == 0) return if (vib[0].at - t > 500) 0 else vib[0].pos
        if (i >= vib.size) return 0
        val a = vib[i - 1]; val b = vib[i]
        return a.pos + ((b.pos - a.pos) * (t - a.at) / (b.at - a.at).coerceAtLeast(1)).toInt()
    }

    companion object { const val MAX_AHEAD_MS = 10_000L }

    /** Primer punto posterior a t. */
    private fun index(l: List<Action>, t: Long): Int {
        var a = 0; var b = l.size
        while (a < b) { val m = (a + b) ushr 1; if (l[m].at <= t) a = m + 1 else b = m }
        return a
    }
}
