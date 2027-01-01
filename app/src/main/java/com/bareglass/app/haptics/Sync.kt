package com.bareglass.app.haptics

/** Decide qué orden toca enviar según el punto del vídeo. Cada tramo se manda una sola vez. */
class Sync {
    private var stroke: List<Action> = emptyList()
    private var vib: List<Action> = emptyList()

    /** Se puede cambiar en marcha: mientras ves el vídeo el script va creciendo. */
    fun script(s: List<Action>, v: List<Action>) { stroke = s; vib = v }

    /** Nivel del sonido (0..100) en un momento del vídeo, o -1 si no se sabe. */
    var audio: ((Long) -> Int)? = null
    /** Cuánto manda el sonido en la vibración: 0 = nada, 1 = solo el sonido. */
    var audioMix = 0f

    class Move(val pos: Int, val ms: Int)
    class Command(val move: Move?, val level: Int?)

    private var next = -1L
    private var level = 0
    private var last = -1L
    var active = false; private set

    fun reset() { next = -1L; level = 0; last = -1; active = false; levelAt = -1L; moveAt = -1L }

    // Por Bluetooth caben unas 10-20 órdenes por segundo. Si se mandan más, se quedan en cola
    // en Intiface y el aparato sigue con ellas aunque el vídeo ya esté en pausa.
    private var levelAt = -1L
    private var moveAt = -1L

    // Dónde está el aparato (estimado): el último recorrido mandado y cuándo empezó.
    private var fromPos = -1
    private var toPos = -1
    private var moveStart = 0L
    private var moveDur = 0L
    /** Órdenes dadas desde la última vez que se leyeron, para el registro. */
    var moves = 0; var levels = 0
    val lastLevel: Int get() = level.coerceAtLeast(0)

    /** Tras cambiar la intensidad: la vibración actual se vuelve a mandar con el nuevo valor. */
    fun refreshLevel() { if (level > 0) { level = -1; levelAt = -1L } }

    /** Posición estimada del aparato (0..100), o -1 si todavía no se ha movido. */
    fun estimate(now: Long = nowMs()): Int {
        if (toPos < 0) return -1
        if (moveDur <= 0 || now >= moveStart + moveDur) return toPos
        val f = ((now - moveStart).toFloat() / moveDur).coerceIn(0f, 1f)
        return (fromPos + (toPos - fromPos) * f).toInt()
    }

    /**
     * Orden para quedarse quieto donde está: algunos aparatos de vaivén terminan el recorrido
     * en curso aunque reciban «parar», así que se les manda ir a su posición actual.
     */
    fun hold(now: Long = nowMs()): Command {
        val p = estimate(now)
        if (p >= 0) { fromPos = p; toPos = p; moveDur = 0 }
        return Command(if (p >= 0) Move(p, 80) else null, 0)
    }

    fun at(t: Long, now: Long = nowMs()): Command? {
        // Un salto en el vídeo obliga a recolocarse despacio.
        val jump = last < 0 || t < last - 200 || t > last + 1000
        last = t
        var mv: Move? = null
        val i = index(stroke, t)
        val at = if (i < stroke.size) stroke[i].at else -1L
        // Un hueco sin analizar no es un tramo lento: se espera a que haya script.
        val moveOk = jump || moveAt < 0 || now - moveAt >= MOVE_GAP_MS
        if (moveOk && i < stroke.size && at - t <= MAX_AHEAD_MS && (at != next || jump)) {
            val ms = (stroke[i].at - t).toInt()
            mv = Move(stroke[i].pos, if (jump) maxOf(ms, 700) else maxOf(ms, 60))
        }
        if (mv != null || at < 0) next = at
        val q = value(t)
        val levelOk = levelAt < 0 || now - levelAt >= LEVEL_GAP_MS || (q == 0 && level != 0)
        val lv = if (levelOk && q != level && (kotlin.math.abs(q - level) >= 5 || q == 0)) q else null
        if (lv != null) level = lv
        if (mv == null && lv == null) return null
        if (mv != null) {
            val cur = estimate(now)
            fromPos = if (cur >= 0) cur else mv.pos; toPos = mv.pos; moveStart = now; moveDur = mv.ms.toLong()
            moves++; moveAt = now
        }
        if (lv != null) { levels++; levelAt = now }
        active = true
        return Command(mv, lv)
    }

    private fun value(t: Long): Int {
        val s = scriptValue(t)
        val m = audioMix
        if (m <= 0f) return s
        val a = audio?.invoke(t) ?: -1
        if (a < 0) return s
        return ((1f - m) * s + m * a + 0.5f).toInt().coerceIn(0, 100)
    }

    private fun scriptValue(t: Long): Int {
        if (vib.isEmpty()) return 0
        val i = index(vib, t)
        if (i == 0) return if (vib[0].at - t > 500) 0 else vib[0].pos
        if (i >= vib.size) return 0
        val a = vib[i - 1]; val b = vib[i]
        return a.pos + ((b.pos - a.pos) * (t - a.at) / (b.at - a.at).coerceAtLeast(1)).toInt()
    }

    companion object {
        const val MAX_AHEAD_MS = 10_000L
        /** Como mucho unas 8 órdenes de vibración y 20 de movimiento por segundo. */
        const val LEVEL_GAP_MS = 125L
        const val MOVE_GAP_MS = 50L
        fun nowMs() = System.nanoTime() / 1_000_000

        const val GAIN_MIN = 25
        const val GAIN_MAX = 200
        /** Vibración con la intensidad aplicada. */
        fun gainLevel(level: Int, pct: Int): Int = if (level <= 0) 0 else (level * pct / 100).coerceIn(1, 100)
        /** Recorrido con la intensidad aplicada: se abre o se cierra alrededor del centro. */
        fun gainPos(pos: Int, pct: Int): Int = (50 + (pos - 50) * pct / 100).coerceIn(0, 100)
    }

    /** Primer punto posterior a t. */
    private fun index(l: List<Action>, t: Long): Int {
        var a = 0; var b = l.size
        while (a < b) { val m = (a + b) ushr 1; if (l[m].at <= t) a = m + 1 else b = m }
        return a
    }
}
