package com.bareglass.app

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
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
    private val listener: () -> Unit = { refresh() }

    init {
        Haptics.init(a)
        used = Haptics.enabled
        on = used
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (!isPlaying) { stopDevice(); HapticService.playing = false }
            }
            override fun onPositionDiscontinuity(o: Player.PositionInfo, n: Player.PositionInfo, reason: Int) { sync.reset() }
            override fun onPlaybackStateChanged(state: Int) { if (state == Player.STATE_READY) openJob() }
        })
        Haptics.listen(listener)
        HapticService.onStop = { player.pause(); on = false; stopDevice(); refresh() }
    }

    private val tick = object : Runnable {
        override fun run() {
            if (released) return
            val job = Haptics.job
            val pos = player.currentPosition
            if (on && job != null && job === seenJob) {
                job.viewing(pos, player.playbackState == Player.STATE_BUFFERING)
                if (job.version != seen) { seen = job.version; sync.script(job.stroke, job.vibration) }
                if (player.isPlaying && Haptics.ready) {
                    if (!HapticService.playing) { HapticService.playing = true; HapticService.start(a) }
                    sync.at(pos + Haptics.offsetMs)?.let { Haptics.send(it) }
                }
            }
            main.postDelayed(this, if (on && player.isPlaying) 15L else 300L)
        }
    }

    private fun openJob() {
        if (!on || released || player.playbackState == Player.STATE_IDLE) return
        if (player.isCurrentMediaItemLive) { refresh(); return }
        val d = player.duration
        if (d <= 0) return
        if (seenJob?.error != null && Haptics.job === seenJob) return    // se reintenta apagando y encendiendo
        val j = Haptics.open(source(), layout(), d, follow = true)
        if (j !== seenJob) { seenJob = j; seen = -1; sync.script(emptyList(), emptyList()); sync.reset() }
        j.viewing(player.currentPosition, false)
        main.removeCallbacks(tick); main.post(tick)
    }

    fun layoutChanged() { if (seenJob != null) openJob() }

    fun toggle() {
        if (on) {
            on = false; stopDevice(); HapticService.playing = false
            if (Haptics.job === seenJob) Haptics.close()
            seenJob = null
        } else {
            if (!Haptics.enabled) Haptics.enabled = true
            HapticActivity.askNotifications(a)
            used = true; on = true
            if (Haptics.link == null) Haptics.connect()
            openJob()
        }
        refresh()
    }

    private fun stopDevice() { if (sync.active) Haptics.halt(); sync.reset() }

    /** ¿Debe seguir el video al salir de la app o apagar la pantalla? Solo con el aparato conectado. */
    fun keepsPlaying(): Boolean {
        val k = on && Haptics.background && Haptics.ready && player.isPlaying && !a.isFinishing
        if (!k) { stopDevice(); HapticService.playing = false }
        return k
    }

    fun onResume() { if (on) { main.removeCallbacks(tick); main.post(tick) }; refresh() }

    fun release() {
        released = true
        main.removeCallbacks(tick)
        Haptics.unlisten(listener)
        HapticService.onStop = null
        HapticService.playing = false
        Haptics.halt()
        // Si se estaba preparando el video entero, sigue en segundo plano.
        if (seenJob?.follow == true && Haptics.job === seenJob) Haptics.close()
    }

    // ---------------------------------------------------------------- ajustes del visor

    fun buildSettings(sp: LinearLayout) {
        val gap = Ui.dp(a, 8)
        btn = Ui.button(a, "", false) { toggle() }
        sp.addView(btn, Ui.lp(-1, -2, top = gap, bottom = gap))
        status = Ui.text(a, "", 13f, Ui.MUT)
        sp.addView(status, Ui.lp(-1, -2, bottom = gap))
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
            else -> "Preparando el script: va por " + Ui.fmtTime(j.frontierMs) + "."
        }
        status.text = Haptics.linkText + "\n" + script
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

    private companion object { const val OPEN = 71; const val SAVE = 72 }
}
