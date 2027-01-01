package com.bareglass.app

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.bareglass.app.haptics.Funscript
import com.bareglass.app.haptics.HapticService
import com.bareglass.app.haptics.Haptics
import com.bareglass.app.haptics.ScriptKeys
import com.bareglass.app.haptics.Sync

/** Une el visor con la vibración. Con la función apagada no hace nada: ni analiza, ni conecta, ni gasta datos. */
class PlayerHaptics(
    private val a: Activity,
    private val player: ExoPlayer,
    private val source: () -> VideoSource,
    private val layout: () -> Layout,
    private val onState: (Int) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val sync = Sync()
    private var seen = -1
    private var seenJob: Haptics.Job? = null
    /** Encendida para este video. */
    private var on = false
    private var used = false
    private var released = false
    private lateinit var btn: Button
    private lateinit var status: TextView
    private lateinit var more: LinearLayout
    private lateinit var bar: ProgressBar
    private lateinit var btnLog: Button
    private var lastSummary = 0L
    private var lastUi = 0L
    private val listener: () -> Unit = { refresh() }
    /** Medidor del sonido del vídeo (solo si «Vibración con el sonido» estaba activada al abrirlo). */
    var meter: com.bareglass.app.haptics.AudioMeter? = null
    private var audioLogged = false

    init {
        Haptics.init(a)
        Immersion.init(a)
        PrepQueue.init(a)
        PrepQueue.viewerOpened()
        used = Haptics.enabled
        on = used
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (!isPlaying) {
                    val why = when (player.playbackState) {
                        Player.STATE_BUFFERING -> "el vídeo se está cargando"
                        Player.STATE_ENDED -> "fin del vídeo"
                        else -> "vídeo en pausa"
                    }
                    if (on) AppLog.info(V, "⏸ " + why.replaceFirstChar { it.uppercase() } + " en " + AppLog.t(player.currentPosition) + ".")
                    stopDevice(if (on) why else null)
                    HapticService.playing = false
                } else if (on) {
                    AppLog.info(V, "▶ Reproduciendo desde " + AppLog.t(player.currentPosition) + ".")
                    if (!Haptics.ready) {
                        AppLog.warn(V, "El vídeo va, pero no hay aparato conectado: no se envía nada.")
                        AppLog.tip("no-device", V, "Abre Intiface, inicia el servidor y pulsa «Conectar aparato» en ⚙ o en Vibración.")
                    }
                }
            }
            override fun onPositionDiscontinuity(o: Player.PositionInfo, n: Player.PositionInfo, reason: Int) {
                if (on && reason == Player.DISCONTINUITY_REASON_SEEK) AppLog.info(V, "Salto de " + AppLog.t(o.positionMs) + " a " + AppLog.t(n.positionMs) + ": el aparato se recoloca despacio.")
                sync.reset()
            }
            override fun onPlayerError(e: PlaybackException) { AppLog.error(V, "El visor no puede reproducir: " + e.errorCodeName + (e.cause?.message?.let { " · " + it.take(100) } ?: "")) }
            override fun onPlaybackStateChanged(state: Int) { if (state == Player.STATE_READY) openJob() }
        })
        Haptics.listen(listener)
        HapticService.onStop = { player.pause(); on = false; stopDevice("«Parar» desde la notificación"); refresh() }
    }

    private val tick = object : Runnable {
        override fun run() {
            if (released) return
            val job = Haptics.job
            val pos = player.currentPosition
            val m = meter
            m?.anchor(pos)
            val scripted = on && job != null && job === seenJob
            if (scripted) {
                job!!.viewing(pos, player.playbackState == Player.STATE_BUFFERING)
                if (job.version != seen) { seen = job.version; sync.script(job.stroke, job.vibration) }
            }
            // Con «Vibración con el sonido», el sonido también manda (y basta solo él, p. ej. en directo).
            val mix = if (on && m != null) Immersion.audioMix / 100f else 0f
            sync.audioMix = mix
            sync.audio = if (mix > 0f && m != null) m.reader else null
            if ((scripted || mix > 0f) && player.isPlaying && Haptics.ready) {
                if (!HapticService.playing) { HapticService.playing = true; HapticService.start(a) }
                if (mix > 0f && !audioLogged) {
                    audioLogged = true
                    AppLog.info("Sonido", "La vibración sigue también al sonido (" + Immersion.audioLabel() + ")" + (if (m?.active == true) "." else ": esperando al audio del vídeo…"))
                }
                sync.at(pos + Haptics.offsetMs)?.let { Haptics.send(it) }
                if (scripted) summary(job!!, pos)
            }
            val now = System.currentTimeMillis()
            if (now - lastUi > 1000) { lastUi = now; refresh() }
            main.postDelayed(this, if (on && player.isPlaying) 15L else 300L)
        }
    }

    private fun openJob() {
        if (!on || released || player.playbackState == Player.STATE_IDLE) return
        // Sin script (en directo o sin duración) el sonido aún puede mover el aparato: el reloj sigue en marcha.
        if (player.isCurrentMediaItemLive) { main.removeCallbacks(tick); main.post(tick); refresh(); return }
        val d = player.duration
        if (d <= 0) { main.removeCallbacks(tick); main.post(tick); return }
        if (seenJob?.error != null && Haptics.job === seenJob) return    // se reintenta apagando y encendiendo
        val j = Haptics.open(source(), layout(), d, follow = true)
        if (j !== seenJob) { seenJob = j; seen = -1; sync.script(emptyList(), emptyList()); sync.reset() }
        j.viewing(player.currentPosition, false)
        main.removeCallbacks(tick); main.post(tick)
    }

    fun layoutChanged() { if (seenJob != null) openJob() }

    fun toggle() {
        if (on) {
            AppLog.info(V, "Vibración apagada para este vídeo.")
            on = false; stopDevice("vibración apagada"); HapticService.playing = false
            if (Haptics.job === seenJob) Haptics.close()
            seenJob = null
        } else {
            if (!Haptics.enabled) Haptics.enabled = true
            HapticActivity.askNotifications(a)
            used = true; on = true
            AppLog.info(V, "Vibración encendida para este vídeo.")
            if (Haptics.link == null) Haptics.connect()
            openJob()
        }
        refresh()
    }

    /** Para el aparato y lo deja quieto donde está. [why] sale en el registro. */
    private fun stopDevice(why: String? = null) {
        if (Haptics.link != null) Haptics.halt(why, sync.hold())
        sync.reset()
    }

    /** Cada 5 s, qué se ha mandado al aparato y si falta script. */
    private fun summary(job: Haptics.Job, pos: Long) {
        val now = System.currentTimeMillis()
        if (lastSummary == 0L) { lastSummary = now; sync.moves = 0; sync.levels = 0; return }
        if (now - lastSummary < 5000) return
        val secs = (now - lastSummary) / 1000
        lastSummary = now
        val m = sync.moves; val l = sync.levels
        sync.moves = 0; sync.levels = 0
        if (m == 0 && l == 0 && sync.lastLevel == 0) {
            val c = job.coveredMs
            AppLog.warn(V, "${secs} s sin órdenes en " + AppLog.t(pos) + ": " + when {
                job.error != null -> "el análisis ha fallado."
                job.stroke.isEmpty() && job.vibration.isEmpty() -> "todavía no hay script (" + (if (c > 0) "analizado " + AppLog.t(c) else "empezando") + ")."
                job.running && job.frontierMs < pos -> "el análisis va por detrás (" + AppLog.t(job.frontierMs) + "): esperando."
                else -> "en esta parte no hay movimiento repetido."
            })
        } else {
            val rate = (m + l).toFloat() / secs.coerceAtLeast(1)
            if (rate > 15f) AppLog.warn("Sincronía", "Demasiadas órdenes (${rate.toInt()}/s): el Bluetooth podría ir con retraso.")
            AppLog.info("Sincronía", "${secs} s: $m recorridos y $l cambios de vibración enviados (${String.format(java.util.Locale.US, "%.1f", rate)}/s) · posición ~${sync.estimate().coerceAtLeast(0)} % · vibración ${sync.lastLevel} %" + (if (sync.audioMix > 0f) " · sonido ${meter?.levelAt(pos) ?: -1} %" else "") + " · adelanto ${Haptics.offsetMs} ms.")
        }
    }

    /** ¿Debe seguir el video al salir de la app o apagar la pantalla? Solo con el aparato conectado. */
    fun keepsPlaying(): Boolean {
        val k = on && Haptics.background && Haptics.ready && player.isPlaying && !a.isFinishing
        if (!k) { stopDevice(if (on) "la app pasa a segundo plano" else null); HapticService.playing = false }
        return k
    }

    fun onResume() { if (on) { main.removeCallbacks(tick); main.post(tick) }; refresh() }

    /** Sube o baja la intensidad del aparato en marcha. Devuelve el texto a mostrar. */
    fun changeIntensity(delta: Int): String {
        if (!on) return "📳 La vibración está apagada"
        val v = (Haptics.intensity + delta).coerceIn(com.bareglass.app.haptics.Sync.GAIN_MIN, com.bareglass.app.haptics.Sync.GAIN_MAX)
        Haptics.intensity = v
        sync.refreshLevel()
        AppLog.info(V, "Intensidad del aparato: $v %.")
        return "📳 Intensidad $v %"
    }

    val isOn: Boolean get() = on

    /** La intensidad ha cambiado desde los ajustes: la vibración actual se reenvía con el nuevo valor. */
    fun intensityChanged() = sync.refreshLevel()

    fun release() {
        if (!released) PrepQueue.viewerClosed()
        released = true
        main.removeCallbacks(tick)
        Haptics.unlisten(listener)
        HapticService.onStop = null
        HapticService.playing = false
        Haptics.halt(if (on) "se cierra el visor" else null, sync.hold())
        // Si se estaba preparando el video entero, sigue en segundo plano.
        if (seenJob?.follow == true && Haptics.job === seenJob) Haptics.close()
    }

    // ---------------------------------------------------------------- ajustes del visor

    fun buildSettings(sp: LinearLayout) {
        val gap = Ui.dp(a, 8)
        btnLog = Ui.button(a, "", false) { AppLog.shown = !AppLog.shown; onLogToggled?.invoke(); refresh() }
        sp.addView(btnLog, Ui.lp(-1, -2, top = gap))
        btn = Ui.button(a, "", false) { toggle() }
        sp.addView(btn, Ui.lp(-1, -2, top = gap, bottom = gap))
        status = Ui.text(a, "", 13f, Ui.MUT)
        sp.addView(status, Ui.lp(-1, -2, bottom = Ui.dp(a, 4)))
        bar = Ui.progress(a)
        sp.addView(bar, Ui.lp(-1, -2, bottom = gap))
        more = LinearLayout(a)
        more.orientation = LinearLayout.VERTICAL
        more.addView(Ui.button(a, "Conectar aparato", false) { if (Haptics.link == null) Haptics.connect() else Haptics.disconnect() }.also { it.tag = "link" }, Ui.lp(-1, -2, bottom = gap))
        val lbl = Ui.text(a, "", 13f, Ui.MUT)
        fun show() { lbl.text = "Adelanto del aparato: ${Haptics.offsetMs} ms" }
        show()
        more.addView(lbl)
        val bar = SeekBar(a)
        bar.max = 40
        bar.progress = (Haptics.offsetMs + 1000) / 50
        bar.progressTintList = android.content.res.ColorStateList.valueOf(Ui.ACC)
        bar.thumbTintList = android.content.res.ColorStateList.valueOf(Ui.ACC)
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, user: Boolean) { if (user) { Haptics.offsetMs = p * 50 - 1000; show() } }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) { sync.reset() }
        })
        more.addView(bar, Ui.lp(-1, -2, bottom = gap))
        more.addView(Ui.button(a, "Usar un funscript mío", false) { pickScript() }.also { it.tag = "import" }, Ui.lp(-1, -2, bottom = gap))
        more.addView(Ui.button(a, "Guardar el funscript", false) { saveScript() }, Ui.lp(-1, -2, bottom = gap))
        more.addView(Ui.button(a, "Más ajustes de vibración", false) { a.startActivity(Intent(a, HapticActivity::class.java)) }, Ui.lp(-1, -2, bottom = gap))
        sp.addView(more)
        refresh()
    }

    private fun refresh() {
        if (released || !::btn.isInitialized) return
        if (!Haptics.enabled && on) { on = false; used = false }
        onState(if (!used) 0 else if (on) 2 else 1)
        btnLog.text = "📋 Registro en pantalla: " + (if (AppLog.shown) "sí" else "no")
        btn.text = "📳 Vibración: " + (if (on) "sí" else "no")
        more.visibility = if (on) View.VISIBLE else View.GONE
        status.visibility = if (on) View.VISIBLE else View.GONE
        (more.findViewWithTag<View>("link") as Button).text = if (Haptics.link == null) "Conectar aparato" else "Desconectar aparato"
        val j = seenJob
        (more.findViewWithTag<View>("import") as Button).text = if (j?.imported == true) "Volver al script automático" else "Usar un funscript mío"
        val script = when {
            player.isCurrentMediaItemLive -> "En directo no se puede preparar el script."
            j == null -> "Esperando al video…"
            j.error != null -> j.error!!
            j.imported -> "Usando tu funscript (${j.stroke.size} puntos)."
            j.finished -> if (j.stroke.isEmpty()) "No he encontrado movimiento repetido." else "Script listo."
            else -> "Preparando el script: " + HapticService.progress(j) + " (va por " + Ui.fmtTime(j.frontierMs) + ")."
        }
        status.text = Haptics.linkText + "\n" + script
        val pr = if (on && j != null && j.running) j.progress() else -1
        bar.visibility = if (pr >= 0) View.VISIBLE else View.GONE
        if (pr >= 0) bar.progress = pr
    }

    private fun key() = source().let { ScriptKeys.of(it.uri.toString(), it.referer) }

    @Suppress("DEPRECATION")
    private fun pickScript() {
        if (seenJob?.imported == true) { Haptics.import(key(), null); seenJob = null; openJob(); refresh(); return }
        a.startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), OPEN)
    }

    @Suppress("DEPRECATION")
    private fun saveScript() {
        val j = seenJob
        if (j == null || j.stroke.isEmpty()) { toast("Todavía no hay script."); return }
        val base = source().name.substringAfterLast("· ").substringBeforeLast('.').replace(Regex("[\\\\/:*?\"<>|]"), " ").trim().ifEmpty { "video" }
        a.startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE, "$base.funscript"), SAVE)
    }

    fun onFile(code: Int, uri: Uri) {
        try {
            if (code == OPEN) {
                val s = a.contentResolver.openInputStream(uri)!!.use { String(it.readBytes()) }
                if (!Haptics.import(key(), s)) { toast("Ese archivo no es un funscript válido."); return }
                seenJob = null; openJob(); refresh()
            } else if (code == SAVE) {
                val j = seenJob ?: return
                a.contentResolver.openOutputStream(uri)!!.use { it.write(Funscript.toJson(j.stroke, source().name, player.duration.coerceAtLeast(0)).toByteArray()) }
                toast(if (j.finished) "Guardado." else "Guardado lo que hay hasta ahora. Para tenerlo entero, prepáralo desde Inicio.")
            }
        } catch (e: Exception) { toast("No se pudo usar ese archivo.") }
    }

    private fun toast(s: String) = Toast.makeText(a, s, Toast.LENGTH_LONG).show()

    /** El visor lo usa para mostrar u ocultar su registro en pantalla. */
    var onLogToggled: (() -> Unit)? = null

    private companion object { const val OPEN = 71; const val SAVE = 72; const val V = "Vídeo" }
}
