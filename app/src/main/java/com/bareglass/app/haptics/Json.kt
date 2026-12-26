package com.bareglass.app.haptics

/** Lector JSON mínimo: objetos como Map, listas como List, números como Double. */
class Json private constructor(private val s: String) {
    private var i = 0
    private fun ws() { while (i < s.length && s[i].isWhitespace()) i++ }
    private fun value(): Any? {
        ws()
        return when (s[i]) {
            '{' -> { i++; val m = LinkedHashMap<String, Any?>(); ws()
                if (s[i] == '}') { i++; return m }
                while (true) { ws(); val k = str(); ws(); require(s[i++] == ':'); m[k] = value(); ws(); if (s[i++] == '}') return m } }
            '[' -> { i++; val l = ArrayList<Any?>(); ws()
                if (s[i] == ']') { i++; return l }
                while (true) { l.add(value()); ws(); if (s[i++] == ']') return l } }
            '"' -> str()
            't' -> { i += 4; true }
            'f' -> { i += 5; false }
            'n' -> { i += 4; null }
            else -> { val a = i; while (i < s.length && s[i] in "+-.eE0123456789") i++; s.substring(a, i).toDouble() }
        }
    }
    private fun str(): String {
        require(s[i++] == '"'); val b = StringBuilder()
        while (true) when (val c = s[i++]) {
            '"' -> return b.toString()
            '\\' -> when (val e = s[i++]) {
                'n' -> b.append('\n'); 't' -> b.append('\t'); 'r' -> b.append('\r'); 'b', 'f' -> b.append(' ')
                'u' -> { b.append(s.substring(i, i + 4).toInt(16).toChar()); i += 4 }
                else -> b.append(e)
            }
            else -> b.append(c)
        }
    }
    companion object { fun parse(s: String): Any? = Json(s).value() }
}
