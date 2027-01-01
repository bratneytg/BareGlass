package com.bareglass.app.haptics

import android.content.Context
import android.graphics.RectF
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import com.bareglass.app.AppLog
import com.bareglass.app.Layout
import com.bareglass.app.VideoSource
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Parte de la imagen que se sigue. */
enum class Focus(val label: String, val rect: FloatArray) {
    ALL("imagen completa", floatArrayOf(0f, 0f, 1f, 1f)),
    CENTER("centro", floatArrayOf(0.2f, 0.15f, 0.8f, 0.9f)),
    BOTTOM("mitad de abajo", floatArrayOf(0.1f, 0.45f, 0.9f, 1f)),
    /** Busca sola la parte de la imagen con el movimiento más rítmico. */
    AUTO("automática", floatArrayOf(0f, 0f, 1f, 1f));

    /** Zona dentro del video completo: en 3D basta con un ojo. */
    fun zone(l: Layout): RectF {
        val e = when (l) {
            Layout.LR_FULL, Layout.LR_HALF -> floatArrayOf(0f, 0f, 0.5f, 1f)
            Layout.TB -> floatArrayOf(0f, 0f, 1f, 0.5f)
            else -> floatArrayOf(0f, 0f, 1f, 1f)
        }
        val w = e[2] - e[0]; val h = e[3] - e[1]
        return RectF(e[0] + rect[0] * w, e[1] + rect[1] * h, e[0] + rect[2] * w, e[1] + rect[3] * h)
    }
}

/**
 * Vibración sincronizada: prepara el script del video y mantiene la conexión con el aparato.
 * Vive en el proceso, no en una pantalla, para seguir funcionando en segundo plano.
 * Todo se llama desde el hilo principal.
 */
object Haptics {
    private const val LEAD_MS = 180_000L
    private const val A = "Análisis"
    private const val S = "Script"
    private fun t(ms: Long) = AppLog.t(ms)
    private lateinit var app: Context
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val listeners = LinkedHashSet<() -> Unit>()

    fun init(ctx: Context) { if (!::app.isInitialized) app = ctx.applicationContext; AppLog.init(ctx) }
    private val prefs by lazy { app.getSharedPreferences("haptics", Context.MODE_PRIVATE) }

    // ---------------------------------------------------------------- ajustes

    var enabled: Boolean
        get() = prefs.getBoolean("on", false)
        set(v) { prefs.edit().putBoolean("on", v).apply(); if (!v) { close(); disconnect() }; changed() }
    var background: Boolean
        get() = prefs.getBoolean("bg", true)
        set(v) = prefs.edit().putBoolean("bg", v).apply()
    /** Milisegundos que se adelantan las órdenes para compensar el retraso del Bluetooth. */
    var offsetMs: Int
        get() = prefs.getInt("offset", 100)
        set(v) = prefs.edit().putInt("offset", v).apply()
    /** Intensidad general del aparato (25..200 %): 100 % = el script tal cual. Se cambia en marcha desde el visor. */
    var intensity: Int
        get() = prefs.getInt("gain", 100)
        set(v) = prefs.edit().putInt("gain", v.coerceIn(Sync.GAIN_MIN, Sync.GAIN_MAX)).apply()
    /** Al guardar un enlace, prepararle la vibración en segundo plano. */
    var prepOnSave: Boolean
        get() = prefs.getBoolean("prepsave", false)
        set(v) { prefs.edit().putBoolean("prepsave", v).apply(); changed() }
    var focus: Focus
        get() = Focus.values()[prefs.getInt("focus", 0).coerceIn(0, Focus.values().size - 1)]
        set(v) = prefs.edit().putInt("focus", v.ordinal).apply()
    var options: ScriptOptions
        get() = ScriptOptions(prefs.getFloat("range", 1f), prefs.getFloat("sens", 0.5f), prefs.getInt("speed", 400), prefs.getBoolean("inv", false))
        set(o) {
            prefs.edit().putFloat("range", o.range).putFloat("sens", o.sensitivity).putInt("speed", o.maxSpeed).putBoolean("inv", o.invert).apply()
            job?.rebuild(force = true)
        }

    fun listen(l: () -> Unit) { listeners.add(l) }
    fun unlisten(l: () -> Unit) { listeners.remove(l) }
    private fun changed() { for (l in listeners.toList()) l() }

    // ---------------------------------------------------------------- aparato

    @Volatile var link: Intiface? = null; private set
    var linkText = "Sin conectar"; private set
    val ready: Boolean get() = link?.devices?.isNotEmpty() == true
    private val netThread by lazy { HandlerThread("bg-aparato").apply { start() } }
    private val net by lazy { Handler(netThread.looper) }

    fun connect() {
        if (link != null) return
        linkText = "Conectando…"
        lateinit var me: Intiface
        me = Intiface { s, _ -> main.post { if (link === me) { linkText = s; changed() } } }
        link = me
        Thread {
            me.run()
            main.post { if (link === me) { link = null; if (linkText.startsWith("Listo") || linkText.startsWith("Conect")) linkText = "Sin conectar"; changed() } }
        }.start()
        changed()
    }

    fun disconnect() {
        val l = link ?: return
        link = null; linkText = "Sin conectar"
        AppLog.info("Aparato", "Desconectado de Intiface.")
        net.removeCallbacksAndMessages(null)
        net.post { l.close() }
        changed()
    }

    @Volatile private var sendSeq = 0L

    fun send(c: Sync.Command) {
        val l = link ?: return
        sendSeq++
        val g = intensity
        net.post { if (link === l) { c.move?.let { l.move(Sync.gainPos(it.pos, g), it.ms) }; c.level?.let { l.vibrate(Sync.gainLevel(it, g)) } } }
    }

    /**
     * Detiene el aparato y olvida lo que estuviera en cola. [hold] lo deja quieto donde está
     * (los de vaivén a veces acaban el recorrido en curso aunque reciban «parar»).
     */
    fun halt(reason: String? = null, hold: Sync.Command? = null) {
        val l = link ?: return
        net.removeCallbacksAndMessages(null)
        net.post {
            if (link !== l) return@post
            hold?.move?.let { l.move(Sync.gainPos(it.pos, intensity), it.ms) }
            l.vibrate(0)
            l.stop()
        }
        // Por si Intiface tenía órdenes en cola: se repite el paro mientras no llegue nada nuevo.
        val seq = sendSeq
        for (d in longArrayOf(400L, 1500L)) net.postDelayed({ if (link === l && sendSeq == seq) { l.vibrate(0); l.stop() } }, d)
        if (reason != null) AppLog.info("Aparato", "Parado: $reason" + (hold?.move?.let { " (quieto en ${it.pos} %)" } ?: "."))
    }

    // ---------------------------------------------------------------- análisis

    var job: Job? = null; private set

    /** follow: solo un poco por delante de lo que se ve. Si no, el video entero. */
    fun open(src: VideoSource, layout: Layout, durationMs: Long, follow: Boolean): Job {
        val f = focus
        val key = ScriptKeys.of(src.uri.toString(), src.referer)
        val zoneKey = key + "#" + f.name + "#" + when (layout) { Layout.LR_FULL, Layout.LR_HALF -> "lr"; Layout.TB -> "tb"; else -> "m" }
        job?.let {
            if (it.zoneKey == zoneKey && it.error == null) { it.follow = it.follow && follow; it.resume(durationMs); AppLog.info(A, "Sigo con el análisis que ya estaba en marcha para «${src.name}»."); return it }
        }
        close()
        val j = Job(src, key, zoneKey, f.zone(layout), follow, durationMs)
        AppLog.info(A, (if (follow) "Preparo el script mientras ves «" else "Preparo el script entero de «") + src.name + "» · zona: " + f.label +
            (if (durationMs > 0) " · dura " + t(durationMs) else "") + ".")
        job = j
        j.start()
        changed()
        return j
    }

    fun close() {
        job?.let { if (it.running) AppLog.info(A, "Preparación cancelada en " + t(it.frontierMs) + ".") }
        job?.stop(); job = null; changed()
    }

    fun import(key: String, json: String?): Boolean {
        if (json != null && Funscript.parse(json).size < 2) return false
        ScriptStore.setImported(app, key, json)
        job?.let { if (it.key == key) { close() } }
        return true
    }

    class Job internal constructor(
        val source: VideoSource, val key: String, internal val zoneKey: String,
        private val zone: RectF, @Volatile var follow: Boolean, durationMs: Long,
    ) {
        @Volatile var stroke: List<Action> = emptyList(); private set
        @Volatile var vibration: List<Action> = emptyList(); private set
        var imported = false; private set
        var error: String? = null; private set
        var finished = false; private set
        /** Sube cada vez que cambia el script. */
        var version = 0; private set
        val running: Boolean get() = player != null && !finished && error == null
        @Volatile var frontierMs = 0L; private set
        /** Velocidad del análisis: segundos de vídeo por segundo real (10 = diez veces más rápido que verlo). */
        @Volatile var speed = 0f; private set
        @Volatile private var liveStart = -1L
        private var speedAt = 0L
        private var speedFrom = 0L
        private var lastProgressLog = 0L
        private var wasHeld = false
        private var lastScriptLog = 0L
        private var formatLogged = false

        /** Porcentaje del vídeo ya analizado, o -1 si aún no se sabe cuánto dura. */
        fun progress(): Int {
            val d = log.durationMs
            if (d <= 0) return -1
            if (finished && log.complete) return 100
            val ls = liveStart
            val live = if (running && ls >= 0) (frontierMs - ls).coerceAtLeast(0) else 0
            return ((coveredMs + live) * 100 / d).toInt().coerceIn(0, 100)
        }

        /** Tiempo que falta para terminar, o -1 si no se puede calcular. */
        val etaMs: Long get() {
            val pr = progress()
            return if (running && speed > 0.05f && pr in 0..99) ((durationMs * (100 - pr) / 100) / speed).toLong() else -1
        }

        private var log = MotionLog().also { it.durationMs = durationMs }
        private var player: ExoPlayer? = null
        private var renderer: ScoutRenderer? = null
        private var stopped = false
        private var viewMs = 0L
        private var stalled = false
        private var retries = 0
        private val building = AtomicBoolean(false)
        private val auto = zoneKey.contains("#" + Focus.AUTO.name + "#")
        private var lastRegion: AutoZone.Region? = null

        // Solo los toca el hilo del lector.
        private var analyzer: MotionAnalyzer? = null
        @Volatile private var minMs = 0L
        @Volatile private var jumping = false
        private var lastBuild = 0L
        private var lastSave = 0L
        private var buildCost = 0L

        val coveredMs: Long get() = log.coveredMs()
        val durationMs: Long get() = log.durationMs

        internal fun start() {
            worker.execute {
                val imp = ScriptStore.imported(app, key)
                val old = if (imp == null) ScriptStore.load(app, zoneKey) else null
                main.post {
                    if (stopped) return@post
                    if (imp != null) {
                        imported = true; finished = true; stroke = imp; vibration = Scripter.vibrationOf(imp); version++
                        AppLog.ok(S, "Uso tu funscript importado (${imp.size} puntos): no hace falta analizar el vídeo.")
                        changed(); return@post
                    }
                    if (old != null && (log.durationMs <= 0 || old.durationMs <= 0 || kotlin.math.abs(old.durationMs - log.durationMs) < 2500)) {
                        if (old.durationMs <= 0) old.durationMs = log.durationMs
                        log = old
                        val pct = if (log.durationMs > 0) " (" + (log.coveredMs() * 100 / log.durationMs) + " %)" else ""
                        AppLog.ok(A, "Análisis guardado encontrado: cubre " + t(log.coveredMs()) + pct + ". Se reutiliza sin volver a leer el vídeo.")
                    } else if (old != null) {
                        AppLog.warn(A, "Había un análisis guardado, pero la duración no coincide (" + t(old.durationMs) + " frente a " + t(log.durationMs) + "): empiezo de nuevo.")
                    }
                    if (log.complete && log.coveredMs() > 0) {
                        AppLog.ok(A, "El vídeo ya estaba analizado entero: el script sale al instante.")
                        rebuild(force = true) { finished = true }
                    }
                    else { rebuild(force = true); launch(startPoint()) }
                }
            }
        }

        internal fun resume(duration: Long) {
            if (log.durationMs <= 0) log.durationMs = duration
            if (finished && !imported && !log.complete) { finished = false; launch(startPoint()) }
            changed()
        }

        private fun startPoint(): Long {
            if (!follow) return maxOf(0L, log.firstGap())
            val c = log.coveredUntil(viewMs)
            return if (c >= 0) c else viewMs
        }

        private fun launch(at: Long) {
            HapticService.start(app)
            AppLog.info(A, "Leo el vídeo para analizarlo desde " + t(at) + (if (source.online) " (pido la calidad más baja: menos datos y más rapidez)." else "."))
            formatLogged = false; speedAt = 0L
            val r = ScoutRenderer(zone, ::onFrame) { seal() }
            val sel = DefaultTrackSelector(app)
            // Para medir movimiento basta la peor calidad: menos datos y más deprisa.
            sel.setParameters(sel.buildUponParameters().setForceLowestBitrate(true).setMinVideoSize(256, 144))
            val p = ExoPlayer.Builder(app, { _, _, _, _, _ -> arrayOf<Renderer>(r) }).setTrackSelector(sel).setMediaSourceFactory(source.factory(app)).build()
            p.setWakeMode(if (source.online) C.WAKE_MODE_NETWORK else C.WAKE_MODE_LOCAL)
            p.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(state: Int) {
                    if (player !== p) return
                    if (state == Player.STATE_READY) {
                        if (p.isCurrentMediaItemLive) { fail("Las emisiones en directo no se pueden analizar por adelantado."); return }
                        if (p.duration > 0) log.durationMs = p.duration
                        retries = 0
                        if (!formatLogged) {
                            formatLogged = true
                            // El formato elegido (la «pantalla» de análisis no es un renderer de vídeo normal).
                            p.currentTracks.groups.firstOrNull { it.type == C.TRACK_TYPE_VIDEO && it.isSelected }
                                ?.let { g -> (0 until g.length).firstOrNull { g.isTrackSelected(it) }?.let { g.getTrackFormat(it) } }?.let { f ->
                                AppLog.info(A, "Leyendo a ${f.width}×${f.height}" + (if (f.bitrate > 0) ", ${f.bitrate / 1000} kbps" else "") +
                                    (if (f.frameRate > 0) ", ${f.frameRate.toInt()} fps" else "") + (f.sampleMimeType?.let { " · " + it.substringAfter('/') } ?: "") + ".")
                            }
                        }
                    }
                    if (state == Player.STATE_ENDED) reachedEnd()
                }
                override fun onPlayerError(e: PlaybackException) { if (player === p) onError(e) }
            })
            renderer = r; player = p
            minMs = at; frontierMs = at; jumping = false
            p.setMediaItem(source.item())
            if (at > 0) p.seekTo(at)
            p.prepare(); p.play()
            pace(); changed()
        }

        private fun onError(e: PlaybackException) {
            val net = e.errorCode in 2000..2999
            releasePlayer()
            if (net && retries < 5) {
                // Los servidores cortan a veces la segunda conexión: se reintenta desde donde iba.
                retries++
                AppLog.warn(A, "Error de red al leer el vídeo (" + e.errorCodeName + "). Reintento ${retries}/5 en ${2 * retries} s desde " + t(startPoint()) + ".")
                main.postDelayed({ if (!stopped && player == null && error == null) launch(startPoint()) }, 2000L * retries)
                return
            }
            var c: Throwable? = e.cause
            while (c?.cause != null && c !is java.io.IOException) c = c.cause
            fail(when {
                net -> "El servidor no deja leer el video por segunda vez para analizarlo."
                e.errorCode in 4000..4999 || e.errorCode in 6000..6999 -> c?.message ?: "Este móvil no puede analizar este formato."
                else -> "No se puede analizar este video (" + e.errorCodeName + ")."
            })
        }

        private fun fail(s: String) {
            error = s; AppLog.error(A, s)
            if (s.contains("servidor")) AppLog.tip("server-once", A, "Algunos servidores solo dejan una conexión a la vez: el visor y el análisis compiten. Prueba «Preparar la vibración sin verlo» antes de reproducir.")
            releasePlayer(); rebuild(true); changed()
        }

        /** Hilo del lector. */
        private fun onFrame(y: ByteArray, w: Int, h: Int, ms: Long) {
            if (jumping || ms < minMs) return
            val a = analyzer
            if (a == null || ms - frontierMs > 500) {
                val c = log.coveredUntil(ms)
                if (c > ms + 500) { jumpTo(c); return }
            } else if (log.coveredUntil(ms) > ms + MotionLog.JOIN_MS) { seal(); jumpTo(log.coveredUntil(ms)); return }
            val an = analyzer ?: MotionAnalyzer(w, h, auto).also { analyzer = it; liveStart = ms; lastRegion = null }
            if (auto) an.region?.let { g -> if (g != lastRegion) { lastRegion = g; AppLog.info(A, "Zona automática: sigo la parte de la imagen " + an.regionLabel + (if (an.regionChanges > 0) " (cambio nº ${an.regionChanges})." else ".")) } }
            an.addFrame(y, ms)
            frontierMs = ms
            val now = System.currentTimeMillis()
            if (speedAt == 0L) { speedAt = now; speedFrom = ms }
            else if (now - speedAt >= 2000) {
                val v = (ms - speedFrom).toFloat() / (now - speedAt)
                speed = if (speed <= 0f) v else speed * 0.6f + v * 0.4f
                speedAt = now; speedFrom = ms
            }
            if (now - lastProgressLog > 10_000L) {
                lastProgressLog = now
                val pr = progress()
                AppLog.info(A, "Va por " + t(ms) + (if (log.durationMs > 0) " de " + t(log.durationMs) else "") + (if (pr >= 0) " ($pr %)" else "") +
                    (if (speed > 0f) " · " + String.format(java.util.Locale.US, "%.1f", speed) + "× más rápido que verlo" else "") +
                    (etaMs.takeIf { it > 0 }?.let { " · faltan ~" + t(it) } ?: "") + " · ${w}×${h} px analizados.")
                if (follow && speed in 0.01f..1.15f && ms < viewMs + 15_000) AppLog.tip("slow", A, "El análisis apenas va más rápido que el vídeo: el aparato puede quedarse sin script. Usa «Preparar la vibración sin verlo» o una conexión más rápida.")
            }
            if (now - lastBuild > maxOf(1500L, buildCost * 6)) { lastBuild = now; rebuild(live = copy(an.track)) }
            if (now - lastSave > 60_000L) {
                if (lastSave > 0) seal()          // el tramo cerrado se une solo con el siguiente
                lastSave = now
            }
            if (follow) main.post(::pace)
        }

        private fun copy(t: Track) = Track().also { it.append(t) }

        private fun jumpTo(ms: Long) {
            if (AppLog.every("jump", 3000)) AppLog.info(A, "Ya estaba analizado hasta " + t(ms) + ": salto ahí.")
            jumping = true; main.post { if (!stopped && player != null) seek(ms) }
        }

        /** Cierra el tramo en curso y lo guarda. Hilo del lector. */
        private fun seal() {
            val a = analyzer ?: return
            analyzer = null; liveStart = -1L
            val tr = a.finish()
            if (tr.size > 1) AppLog.info(A, "Tramo analizado y guardado: " + t(tr.t[0]) + " – " + t(tr.t[tr.size - 1]) + (if (a.cuts > 0) " (${a.cuts} cambios de plano)." else "."))
            log.add(tr)
            worker.execute { ScriptStore.save(app, zoneKey, log) }
        }

        private fun seek(ms: Long) {
            val p = player ?: return
            if (log.durationMs > 0 && ms >= log.durationMs - MotionLog.EDGE_MS) { reachedEnd(); return }
            minMs = ms; frontierMs = ms; jumping = false
            p.seekTo(ms)
            pace()
        }

        private fun reachedEnd() {
            // Quien reproduce ya no necesita lo anterior; al preparar el video entero se rellenan los huecos.
            val r = renderer
            releasePlayer()
            endedAt = System.currentTimeMillis()
            if (r == null || stopped) return
            worker.execute {
                val gap = log.firstGap()
                main.post {
                    if (stopped) return@post
                    val again = gap >= 0 && !follow && gap != lastGap
                    lastGap = gap
                    if (again) { AppLog.info(A, "Llegado al final; relleno el hueco sin analizar desde " + t(gap) + "."); launch(gap) }
                    else {
                        AppLog.ok(A, "Lectura terminada: analizado " + t(log.coveredMs()) + (if (log.durationMs > 0) " de " + t(log.durationMs) else "") + ".")
                        rebuild(force = true) { finished = true }
                    }
                }
            }
        }
        private var lastGap = -2L
        private var endedAt = 0L

        /** El visor avisa de por dónde va. Si se ha saltado a una parte sin analizar, el lector va detrás. */
        fun viewing(ms: Long, buffering: Boolean) {
            viewMs = ms; stalled = buffering
            if (imported || error != null) return
            val c = log.coveredUntil(ms)
            val p = player
            if (p == null) {
                if (finished && c < 0 && System.currentTimeMillis() - endedAt > 5000 && ms < log.durationMs - MotionLog.EDGE_MS) { finished = false; launch(ms) }
                return
            }
            val inLive = ms >= minMs - 1000 && ms <= frontierMs + 15_000
            if (follow && !jumping && !inLive) {
                if (c < 0) seek(ms) else if (c < ms + 30_000 && (frontierMs < c || minMs > c + 1000)) seek(c)
            }
            pace()
        }

        private fun pace() {
            // Si al visor le falta datos, la red es para él; y no se descarga de más si se deja a medias.
            val h = follow && (stalled || frontierMs > viewMs + LEAD_MS)
            renderer?.hold = h
            if (h != wasHeld && renderer != null) {
                wasHeld = h
                if (h) AppLog.info(A, if (stalled) "Pauso el análisis: el visor se ha quedado sin datos y la red es para él." else "Pauso el análisis: ya va ${LEAD_MS / 60_000} min por delante de lo que ves (ahorra datos).")
                else AppLog.info(A, "Sigo analizando.")
            }
        }

        /** Vuelve a generar el script con los ajustes actuales. [then] se ejecuta con el script ya cambiado. */
        internal fun rebuild(force: Boolean = false, live: Track? = null, then: () -> Unit = {}) {
            if (imported) return
            if (!force && !building.compareAndSet(false, true)) return
            worker.execute {
                val t0 = System.nanoTime()
                val s = try { Scripter.build(log.merged(live), options) } catch (e: Exception) { null }
                buildCost = (System.nanoTime() - t0) / 1_000_000
                building.set(false)
                val cost = buildCost
                main.post {
                    if (!stopped) {
                        if (s != null) { stroke = s.stroke; vibration = s.vibration; version++ }
                        then()
                        val now = System.currentTimeMillis()
                        if (s != null && (force || now - lastScriptLog > 20_000L)) {
                            lastScriptLog = now
                            val cov = log.coveredMs()
                            val mins = cov / 60_000f
                            AppLog.info(S, "Script: ${s.stroke.size} puntos de vaivén" + (if (mins > 0.05f) " (≈${(s.stroke.size / 2 / mins).toInt()} vaivenes/min)" else "") +
                                ", ${s.vibration.size} cambios de vibración, sobre " + t(cov) + " analizados · calculado en $cost ms.")
                            if (s.stroke.isEmpty() && cov > 20_000) {
                                AppLog.warn(S, "No encuentro movimiento repetido en lo analizado.")
                                AppLog.tip("empty", S, "Cambia «Zona a seguir» o sube «Sensibilidad a movimientos pequeños»; en videos 3D revisa que el formato elegido sea el correcto.")
                            }
                        }
                        changed()
                    }
                }
            }
        }

        private fun releasePlayer() {
            val p = player ?: return
            player = null; renderer = null
            p.release()                              // al soltarlo, el lector deja de dar imágenes
            sealAfterRelease()
        }

        /** release() espera al hilo del lector, así que aquí ya nadie toca el analizador. */
        private fun sealAfterRelease() = seal()

        internal fun stop() { if (!stopped) { stopped = true; releasePlayer() } }
    }
}
