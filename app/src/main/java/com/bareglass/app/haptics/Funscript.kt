package com.bareglass.app.haptics

object Funscript {
    fun toJson(actions: List<Action>, title: String, durationMs: Long): String {
        val sb = StringBuilder(actions.size * 24 + 200)
        sb.append("{\"version\":\"1.0\",\"inverted\":false,\"range\":100,\"metadata\":{\"creator\":\"BareGlass\",\"title\":\"")
        for (c in title) when {
            c == '"' || c == '\\' -> sb.append('\\').append(c)
            c < ' ' -> sb.append(' ')
            else -> sb.append(c)
        }
        sb.append("\",\"duration\":").append(durationMs / 1000).append("},\"actions\":[")
        actions.forEachIndexed { i, a ->
            if (i > 0) sb.append(',')
            sb.append("{\"at\":").append(a.at).append(",\"pos\":").append(a.pos).append('}')
        }
        return sb.append("]}").toString()
    }

    /** Lee cualquier funscript corriente: solo hacen falta los pares at/pos. */
    fun parse(json: String): List<Action> {
        val start = json.indexOf("\"actions\"")
        if (start < 0) return emptyList()
        val out = ArrayList<Action>()
        val inverted = Regex("\"inverted\"\\s*:\\s*true").containsMatchIn(json)
        val open = json.indexOf('[', start)
        val close = json.indexOf(']', open)
        if (open < 0 || close < 0) return emptyList()
        for (m in OBJ.findAll(json.substring(open, close))) {
            val at = AT.find(m.value)?.groupValues?.get(1)?.toDoubleOrNull() ?: continue
            val pos = POS.find(m.value)?.groupValues?.get(1)?.toDoubleOrNull() ?: continue
            val q = pos.toInt().coerceIn(0, 100)
            out.add(Action(at.toLong(), if (inverted) 100 - q else q))
        }
        out.sortBy { it.at }
        return out
    }

    private val OBJ = Regex("\\{[^{}]*\\}")
    private val AT = Regex("\"at\"\\s*:\\s*(-?[0-9.]+)")
    private val POS = Regex("\"pos\"\\s*:\\s*(-?[0-9.]+)")
}
