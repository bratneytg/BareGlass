package com.bareglass.app.haptics

import android.content.Context
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** Análisis guardados en la zona privada de la app. El nombre del archivo es un hash: no revela el video. */
object ScriptStore {
    private const val MAX = 80
    private fun dir(ctx: Context) = File(ctx.filesDir, "scripts").apply { mkdirs() }

    @Synchronized fun load(ctx: Context, key: String): MotionLog? {
        val f = File(dir(ctx), ScriptKeys.hash(key) + ".mv")
        if (!f.exists()) return null
        return try {
            DataInputStream(GZIPInputStream(f.inputStream()).buffered()).use { MotionLog.read(it) }?.also { f.setLastModified(System.currentTimeMillis()) }
        } catch (e: Exception) { f.delete(); null }
    }

    @Synchronized fun save(ctx: Context, key: String, log: MotionLog) {
        if (log.coveredMs() < 1000) return
        val d = dir(ctx)
        val tmp = File(d, "tmp")
        try {
            DataOutputStream(GZIPOutputStream(tmp.outputStream()).buffered()).use { log.write(it) }
            tmp.renameTo(File(d, ScriptKeys.hash(key) + ".mv"))
        } catch (e: Exception) { tmp.delete() }
        d.listFiles { f -> f.name.endsWith(".mv") }?.sortedByDescending { it.lastModified() }?.drop(MAX)?.forEach { it.delete() }
    }

    /** Un funscript traído por el usuario manda sobre el análisis. */
    @Synchronized fun imported(ctx: Context, key: String): List<Action>? {
        val f = File(dir(ctx), ScriptKeys.hash(key) + ".funscript")
        return if (f.exists()) runCatching { Funscript.parse(f.readText()) }.getOrNull()?.takeIf { it.size > 1 } else null
    }

    @Synchronized fun setImported(ctx: Context, key: String, json: String?) {
        val f = File(dir(ctx), ScriptKeys.hash(key) + ".funscript")
        if (json == null) f.delete() else f.writeText(json)
    }

    fun count(ctx: Context) = dir(ctx).listFiles()?.count { it.name != "tmp" } ?: 0
    @Synchronized fun clear(ctx: Context) { dir(ctx).listFiles()?.forEach { it.delete() } }
}
