package com.bareglass.app.haptics

import java.io.DataInputStream
import java.io.DataOutputStream

/** Tramos del vídeo ya analizados. Permite empezar por la mitad, saltar y seguir otro día. */
class MotionLog {
    private class Seg(val track: Track) {
        val start get() = track.t[0]
        val end get() = track.t[track.size - 1]
    }

    private val segs = ArrayList<Seg>()
    var durationMs = 0L

    @Synchronized fun add(t: Track) {
        if (t.size < 2) return
        val n = Seg(t)
        val i = segs.indexOfFirst { it.start > n.start }.let { if (it < 0) segs.size else it }
        val prev = segs.getOrNull(i - 1)
        if (prev != null && n.start <= prev.end) return        // ya estaba
        if (prev != null && n.start - prev.end <= JOIN_MS) prev.track.append(t) else segs.add(i, n)
        var k = 0
        while (k + 1 < segs.size) {
            val a = segs[k]; val b = segs[k + 1]
            if (b.start > a.end && b.start - a.end <= JOIN_MS) { a.track.append(b.track); segs.removeAt(k + 1) } else k++
        }
    }

    /** Final del tramo que contiene t, o -1 si ese punto está sin analizar. */
    @Synchronized fun coveredUntil(t: Long): Long = segs.firstOrNull { t >= it.start - JOIN_MS && t < it.end }?.end ?: -1L

    /** Primer hueco del vídeo, o -1 si está entero. */
    @Synchronized fun firstGap(): Long {
        var at = 0L
        for (s in segs) { if (s.start - at > EDGE_MS) return at; at = maxOf(at, s.end) }
        return if (durationMs > 0 && durationMs - at > EDGE_MS) at else if (segs.isEmpty()) 0L else -1L
    }

    val complete: Boolean get() = firstGap() < 0
    @Synchronized fun coveredMs(): Long = segs.sumOf { it.end - it.start }

    /** Todo junto, con el tramo en curso incluido, para generar el script. */
    @Synchronized fun merged(live: Track?): Track {
        val out = Track()
        val all = segs.map { it.track }.toMutableList()
        if (live != null && live.size > 1) all.add(live)
        all.sortBy { it.t[0] }
        for (t in all) for (i in 0 until t.size) if (out.size == 0 || t.t[i] > out.t[out.size - 1]) out.add(t.t[i], t.p[i], t.cut[i] || i == 0)
        return out
    }

    @Synchronized fun write(o: DataOutputStream) {
        o.writeInt(VERSION); o.writeLong(durationMs); o.writeInt(segs.size)
        for (s in segs) {
            val t = s.track
            o.writeInt(t.size); o.writeLong(t.t[0])
            for (i in 0 until t.size) {
                o.writeInt(((if (i == 0) 0 else (t.t[i] - t.t[i - 1]).toInt()) shl 1) or (if (t.cut[i]) 1 else 0))
                o.writeFloat(t.p[i])
            }
        }
    }

    companion object {
        const val JOIN_MS = 1200L
        const val EDGE_MS = 3000L
        private const val VERSION = 1

        fun read(i: DataInputStream): MotionLog? {
            if (i.readInt() != VERSION) return null
            val l = MotionLog()
            l.durationMs = i.readLong()
            repeat(i.readInt()) {
                val n = i.readInt(); var at = i.readLong(); val t = Track()
                repeat(n) { val d = i.readInt(); at += d shr 1; t.add(at, i.readFloat(), d and 1 == 1) }
                l.add(t)
            }
            return l
        }
    }
}
