package com.bareglass.app.haptics

import java.security.MessageDigest

/** Nombre estable de un video, para reconocerlo aunque el enlace directo caduque y cambie. */
object ScriptKeys {
    private val EXT = setOf("mp4", "m4v", "webm", "mkv", "mov", "m3u8", "ts", "mpd")

    fun of(url: String, page: String?): String {
        if (!url.startsWith("http")) return url
        val clean = url.substringBefore('#').substringBefore('?')
        val file = clean.substringAfterLast('/')
        // De una página cuenta la página: el servidor del video suele cambiar en cada visita.
        if (page != null) return page.substringBefore('#') + "|" + file
        return if (file.substringAfterLast('.', "").lowercase() in EXT) clean else url.substringBefore('#')
    }

    fun hash(s: String): String = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }.take(40)
}
