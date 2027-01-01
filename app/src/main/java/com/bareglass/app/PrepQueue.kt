package com.bareglass.app

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import com.bareglass.app.haptics.Haptics
import org.json.JSONArray
import org.json.JSONObject

/**
 * Cola de vídeos a los que preparar la vibración en segundo plano (p. ej. al guardar un enlace).
 * Va de uno en uno, se para mientras el visor está abierto (la red es para verlo) y sigue después.
 * Lo que ya está analizado se guarda, así que cortar a medias no hace perder trabajo.
 */
object PrepQueue {
    private class Item(val url: String, val layout: Int, val label: String)
    private class Current(val item: Item, val job: Haptics.Job)

    private const val A = "Cola"
    private lateinit var app: Context
    private val main = Handler(Looper.getMainLooper())
    private val items = ArrayDeque<Item>()
    private var cur: Current? = null
    private var resolving = false
    private var pumping = false
    private var viewers = 0
    private val listeners = LinkedHashSet<() -> Unit>()
    private val onHaptics: () -> Unit = { main.post { pump() } }

    fun init(ctx: Context) {
        if (::app.isInitialized) return
        app = ctx.applicationContext
        Haptics.init(app)
        load()
        Haptics.listen(onHaptics)
        if (items.isNotEmpty()) main.postDelayed({ pump() }, 3000L)
    }

    /** Vídeos esperando (sin contar el que se está preparando). */
    val pending: Int get() = items.size
    val busy: Boolean get() = cur != null || resolving
    val currentName: String? get() = cur?.job?.source?.name ?: if (resolving) "buscando el vídeo…" else null

    fun listen(l: () -> Unit) { listeners.add(l) }
    fun unlisten(l: () -> Unit) { listeners.remove(l) }
    private fun changed() { for (l in listeners.toList()) l() }

    /** Añade un enlace (una página o un vídeo directo). No hace nada si ya está en la cola. */
    fun add(url: String, layout: Layout, label: String = LinkResolver.labelFor(url)) {
        if (items.any { it.url == url } || cur?.item?.url == url) return
        items.addLast(Item(url, layout.ordinal, label))
        save()
        val ahead = items.size - 1 + (if (busy) 1 else 0)
        AppLog.info(A, "En cola para preparar la vibración: «$label»" + (if (ahead > 0) " ($ahead delante)." else "."))
        changed()
        pump()
    }

    fun addAll(urls: List<String>, layout: Layout) { for (u in urls) add(u, layout) }

    /** Vacía la cola y corta lo que se esté preparando desde ella. */
    fun clear() {
        val n = items.size + (if (cur != null) 1 else 0)
        items.clear(); save()
        val c = cur; cur = null
        if (c != null && Haptics.job === c.job) Haptics.close()
        if (n > 0) AppLog.info(A, "Cola vaciada ($n vídeos).")
        changed()
    }

    /** El visor avisa al abrirse y al cerrarse. */
    fun viewerOpened() { viewers++ }
    fun viewerClosed() { viewers = (viewers - 1).coerceAtLeast(0); main.postDelayed({ pump() }, 1500L) }

    private fun pump() {
        if (!::app.isInitialized || pumping) return
        pumping = true
        try { step() } finally { pumping = false }
    }

    private fun step() {
        val j = Haptics.job
        cur?.let { c ->
            if (j === c.job) {
                if (!c.job.finished && c.job.error == null) return
                cur = null; save()
                if (c.job.error != null) AppLog.warn(A, "«${c.item.label}»: ${c.job.error}")
                else AppLog.ok(A, "Vibración lista para «${c.item.label}»" + (if (items.isNotEmpty()) " · quedan ${items.size}." else ". Cola terminada."))
                changed()
            } else {
                // Otro vídeo ha pasado delante (el visor o «Preparar sin verlo»): se retoma después.
                cur = null
                if (!c.job.finished && c.job.error == null) { items.addFirst(c.item); AppLog.info(A, "«${c.item.label}» se retomará más tarde.") }
                save()
                changed()
            }
        }
        if (items.isEmpty() || resolving || !Haptics.enabled) return
        if (viewers > 0) { if (AppLog.every("queue-viewer", 60_000)) AppLog.info(A, "Cola en pausa mientras el visor está abierto (${items.size} pendientes)."); return }
        val now = Haptics.job
        if (now != null && !now.finished && now.error == null) return     // otra preparación en marcha
        val next = items.removeFirst(); save()
        resolving = true; changed()
        Api.async({ LinkResolver.resolve(next.url) }) { r ->
            resolving = false
            r.onSuccess { list ->
                val p = list.first()
                if (list.size > 1) AppLog.info(A, "La página de «${next.label}» tiene ${list.size} vídeos: preparo el primero.")
                if (viewers > 0 || !Haptics.enabled) { items.addFirst(next); save(); changed(); return@onSuccess }
                val layout = Layout.values()[next.layout.coerceIn(0, Layout.values().size - 1)]
                val job = Haptics.open(VideoSource(Uri.parse(p.url), p.hls, p.referer, p.label), layout, 0L, follow = false)
                cur = Current(next, job)
            }.onFailure {
                AppLog.warn(A, "No encuentro el vídeo de «${next.label}»: " + (it.message ?: "error") + ". Lo salto.")
            }
            changed()
            main.post { pump() }
        }
    }

    private fun prefs() = app.getSharedPreferences("prepqueue", Context.MODE_PRIVATE)

    private fun save() {
        if (!::app.isInitialized) return
        val a = JSONArray()
        cur?.let { a.put(JSONObject().put("u", it.item.url).put("l", it.item.layout).put("n", it.item.label)) }
        for (i in items) a.put(JSONObject().put("u", i.url).put("l", i.layout).put("n", i.label))
        prefs().edit().putString("items", a.toString()).apply()
    }

    private fun load() {
        items.clear()
        try {
            val a = JSONArray(prefs().getString("items", "[]"))
            for (k in 0 until a.length()) { val o = a.getJSONObject(k); items.addLast(Item(o.getString("u"), o.optInt("l", 0), o.optString("n", ""))) }
        } catch (_: Exception) { }
    }
}
