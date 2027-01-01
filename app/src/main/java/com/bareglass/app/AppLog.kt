package com.bareglass.app

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Registro de lo que hace la app, en frases legibles: qué pasa, por qué falla y qué se puede mejorar.
 * Se guarda solo en memoria (últimas [MAX] líneas) y nunca sale del móvil. Se puede llamar desde cualquier hilo.
 */
object AppLog {
    // Colores como números (sin Color.parseColor) para poder usar el registro en las pruebas sin Android.
    enum class Level(val mark: String, val color: Int, val priority: Int) {
        INFO("·", 0xFFD9C6CD.toInt(), 4),
        OK("✓", 0xFF7EE2A8.toInt(), 4),
        WARN("⚠", 0xFFFFD27A.toInt(), 5),
        ERROR("✗", 0xFFFF6B81.toInt(), 6),
        TIP("💡", 0xFF8FC8FF.toInt(), 4),
    }

    class Entry(val at: Long, val level: Level, val area: String, val text: String)

    const val MAX = 800
    private val buf = ArrayDeque<Entry>()
    private val tipsGiven = HashSet<String>()
    private val lastAt = HashMap<String, Long>()
    private val listeners = LinkedHashSet<() -> Unit>()
    private var prefs: SharedPreferences? = null
    private var dir: File? = null
    private val disk by lazy { java.util.concurrent.Executors.newSingleThreadExecutor() }
    private val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
    private val main: Handler? by lazy { runCatching { Handler(Looper.getMainLooper()) }.getOrNull() }
    @Volatile private var pending = false
    private val clock = SimpleDateFormat("HH:mm:ss", Locale.US)

    fun init(ctx: Context) {
        if (prefs == null) prefs = ctx.applicationContext.getSharedPreferences("log", Context.MODE_PRIVATE)
        if (dir == null) dir = ctx.applicationContext.filesDir
    }

    /**
     * Copia en disco (zona privada de la app, máx. ~2 MB en dos archivos) para poder revisar qué pasó
     * después, p. ej. con «adb shell run-as com.bareglass.app cat files/registro.txt».
     */
    private fun toDisk(e: Entry) {
        val d = dir ?: return
        val line = synchronized(stamp) { stamp.format(Date(e.at)) } + " " + e.level.mark + " " + e.area + ": " + e.text + "\n"
        disk.execute {
            try {
                val f = File(d, "registro.txt")
                if (f.length() > 1_000_000) f.renameTo(File(d, "registro.1.txt"))
                f.appendText(line)
            } catch (_: Exception) { }
        }
    }

    /** Mostrar el registro en pantalla (visor y ajustes de vibración). */
    var shown: Boolean
        get() = prefs?.getBoolean("shown", false) ?: false
        set(v) { prefs?.edit()?.putBoolean("shown", v)?.apply(); if (v) info("Registro", "Registro en pantalla activado."); notifyNow() }

    fun info(area: String, text: String) = add(Level.INFO, area, text)
    fun ok(area: String, text: String) = add(Level.OK, area, text)
    fun warn(area: String, text: String) = add(Level.WARN, area, text)
    fun error(area: String, text: String) = add(Level.ERROR, area, text)

    /** Un consejo solo se da una vez por sesión, aunque el problema se repita. */
    fun tip(key: String, area: String, text: String) {
        synchronized(this) { if (!tipsGiven.add(key)) return }
        add(Level.TIP, area, text)
    }

    /** true como mucho una vez cada [ms] para [key]: evita llenar el registro con lo mismo. */
    fun every(key: String, ms: Long): Boolean = synchronized(this) {
        val now = System.nanoTime() / 1_000_000
        val l = lastAt[key]
        if (l != null && now - l < ms) false else { lastAt[key] = now; true }
    }

    fun add(level: Level, area: String, text: String) {
        val e = Entry(System.currentTimeMillis(), level, area, text)
        synchronized(this) {
            buf.addLast(e)
            while (buf.size > MAX) buf.removeFirst()
        }
        try { android.util.Log.println(level.priority, "BareGlass", "[$area] $text") } catch (_: Throwable) { }
        toDisk(e)
        schedule()
    }

    fun snapshot(): List<Entry> = synchronized(this) { buf.toList() }
    fun size(): Int = synchronized(this) { buf.size }
    fun clear() { synchronized(this) { buf.clear(); tipsGiven.clear(); lastAt.clear() }; notifyNow() }

    fun format(e: Entry): String = synchronized(clock) { clock.format(Date(e.at)) } + " " + e.level.mark + " " + e.area + ": " + e.text

    /** Todo el registro como texto, para copiarlo o compartirlo. */
    fun plain(): String = snapshot().joinToString("\n") { format(it) }

    /** Las últimas [lines] líneas con colores por tipo. */
    fun render(lines: Int): CharSequence {
        val all = snapshot()
        val sb = SpannableStringBuilder()
        for (e in all.takeLast(lines)) {
            if (sb.isNotEmpty()) sb.append('\n')
            val start = sb.length
            sb.append(format(e))
            sb.setSpan(ForegroundColorSpan(e.level.color), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        if (sb.isEmpty()) sb.append("Registro vacío: aquí irá apareciendo lo que hace la app.")
        return sb
    }

    // ---------------------------------------------------------------- avisos a la pantalla (hilo principal)

    fun listen(l: () -> Unit) { listeners.add(l) }
    fun unlisten(l: () -> Unit) { listeners.remove(l) }

    private fun schedule() {
        if (pending) return
        val h = main ?: return
        pending = true
        h.postDelayed({ pending = false; fire() }, 200)
    }

    private fun notifyNow() { val h = main ?: return; h.post { fire() } }
    private fun fire() { for (l in listeners.toList()) l() }

    /** mm:ss de un punto del vídeo. */
    fun t(ms: Long): String = Ui.fmtTime(ms)
}
