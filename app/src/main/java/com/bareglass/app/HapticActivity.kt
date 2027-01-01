package com.bareglass.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import com.bareglass.app.haptics.Focus
import com.bareglass.app.haptics.HapticService
import com.bareglass.app.haptics.Haptics
import com.bareglass.app.haptics.ScriptStore
import com.bareglass.app.haptics.Sync

/** Ajustes de la vibración sincronizada. */
class HapticActivity : Activity() {
    private lateinit var body: LinearLayout
    private lateinit var linkText: TextView
    private lateinit var btnLink: Button
    private lateinit var btnTest: Button
    private lateinit var work: TextView
    private lateinit var btnCancel: Button
    private lateinit var bar: ProgressBar
    private lateinit var logText: TextView
    private lateinit var logWrap: LinearLayout
    private val onLog: () -> Unit = { refreshLog() }
    private val ticker = object : Runnable { override fun run() { refresh(); main.postDelayed(this, 1000) } }
    private lateinit var saved: TextView
    private val listener: () -> Unit = { refresh() }
    private val main = Handler(Looper.getMainLooper())
    private var refreshImmersion: () -> Unit = {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Haptics.init(this)
        PrepQueue.init(this)
        val (scroll, col) = Screens.page(this)
        val g = Ui.dp(this, 12)
        val head = LinearLayout(this)
        head.gravity = Gravity.CENTER_VERTICAL
        head.addView(Ui.text(this, "←", 24f, Ui.GOLD, true).also { it.setPadding(0, 0, Ui.dp(this, 16), 0); it.setOnClickListener { finish() } })
        head.addView(Ui.text(this, "📳  Vibración", 22f, Ui.TXT, true).also { it.typeface = android.graphics.Typeface.SERIF })
        col.addView(head, Ui.lp(-1, -2, bottom = g))
        col.addView(Ui.text(this, "Mueve tu aparato al ritmo del video. El script se crea en tu móvil mientras lo ves: no se envía a ningún servidor.", 13f, Ui.MUT), Ui.lp(-1, -2, bottom = g))
        col.addView(toggle("Usar la vibración", Haptics.enabled) { on ->
            Haptics.enabled = on
            if (on) askNotifications(this)
            refresh()
        }, Ui.lp(-1, -2, bottom = g))

        body = LinearLayout(this)
        body.orientation = LinearLayout.VERTICAL
        col.addView(body)

        val dev = Screens.card(this)
        dev.addView(Ui.text(this, "Aparato", 16f, Ui.GOLD, true))
        linkText = Ui.text(this, "", 14f, Ui.TXT)
        dev.addView(linkText, Ui.lp(-1, -2, top = Ui.dp(this, 4), bottom = Ui.dp(this, 8)))
        dev.addView(Ui.text(this, "Necesitas la app gratuita Intiface Central en este móvil. Ábrela, enciende el aparato, pulsa el botón de iniciar y vuelve aquí.", 13f, Ui.MUT), Ui.lp(-1, -2, bottom = Ui.dp(this, 10)))
        dev.addView(Ui.button(this, "Abrir Intiface Central", false) { openIntiface() }, Ui.lp(-1, -2, bottom = Ui.dp(this, 8)))
        btnLink = Ui.button(this, "", true) { if (Haptics.link == null) Haptics.connect() else Haptics.disconnect() }
        dev.addView(btnLink, Ui.lp(-1, -2, bottom = Ui.dp(this, 8)))
        btnTest = Ui.button(this, "Probar con un movimiento suave", false) { test() }
        dev.addView(btnTest)
        body.addView(dev, Ui.lp(-1, -2, bottom = g))

        val opt = Screens.card(this)
        opt.addView(Ui.text(this, "Script", 16f, Ui.GOLD, true))
        val o = Haptics.options
        slider(opt, { "Recorrido: ${30 + it * 5} %" }, 14, ((o.range * 100 - 30) / 5 + 0.5f).toInt()) { Haptics.options = Haptics.options.copy(range = (30 + it * 5) / 100f) }
        slider(opt, { "Sensibilidad a movimientos pequeños: ${it * 10} %" }, 10, (o.sensitivity * 10 + 0.5f).toInt()) { Haptics.options = Haptics.options.copy(sensitivity = it / 10f) }
        slider(opt, { "Velocidad máxima: ${100 + it * 50} % del recorrido por segundo" }, 8, (o.maxSpeed - 100) / 50) { Haptics.options = Haptics.options.copy(maxSpeed = 100 + it * 50) }
        opt.addView(toggle("Invertir el sentido", o.invert) { Haptics.options = Haptics.options.copy(invert = it) })
        lateinit var f: Button
        f = Ui.button(this, "Zona a seguir: " + Haptics.focus.label, false) {
            Haptics.focus = Focus.values()[(Haptics.focus.ordinal + 1) % Focus.values().size]
            f.text = "Zona a seguir: " + Haptics.focus.label
        }
        opt.addView(f, Ui.lp(-1, -2, top = Ui.dp(this, 8)))
        opt.addView(Ui.text(this, "En videos 3D se analiza un solo ojo, según el formato elegido. «Automática» busca sola la parte de la imagen con el movimiento más rítmico y la va cambiando si hace falta. Un cambio de zona se aplica al volver a abrir el video.", 12f, Ui.MUT), Ui.lp(-1, -2, top = Ui.dp(this, 6)))
        body.addView(opt, Ui.lp(-1, -2, bottom = g))

        val imm = Screens.card(this)
        refreshImmersion = ImmersionUi.build(this, imm, extras = true)
        body.addView(imm, Ui.lp(-1, -2, bottom = g))

        val bg = Screens.card(this)
        bg.addView(Ui.text(this, "Segundo plano", 16f, Ui.GOLD, true))
        bg.addView(toggle("Seguir al salir de la app o apagar la pantalla", Haptics.background) { Haptics.background = it })
        bg.addView(Ui.text(this, "El video continúa solo con sonido y el aparato conectado. Siempre puedes pararlo desde la notificación.", 12f, Ui.MUT))
        work = Ui.text(this, "", 14f, Ui.TXT)
        bg.addView(work, Ui.lp(-1, -2, top = Ui.dp(this, 10)))
        bar = Ui.progress(this)
        bg.addView(bar, Ui.lp(-1, -2, top = Ui.dp(this, 6)))
        btnCancel = Ui.button(this, "Cancelar la preparación", false) { PrepQueue.clear(); Haptics.close() }
        bg.addView(btnCancel, Ui.lp(-1, -2, top = Ui.dp(this, 8)))
        body.addView(bg, Ui.lp(-1, -2, bottom = g))

        val st = Screens.card(this)
        saved = Ui.text(this, "", 14f, Ui.TXT)
        st.addView(saved, Ui.lp(-1, -2, bottom = Ui.dp(this, 8)))
        st.addView(Ui.button(this, "Borrar los scripts guardados", false) {
            AlertDialog.Builder(this).setMessage("Se borrarán los scripts de todos los videos. Se pueden volver a crear.")
                .setPositiveButton("Borrar") { _, _ -> Haptics.close(); ScriptStore.clear(this); refresh() }
                .setNegativeButton("Cancelar", null).show()
        })
        body.addView(st)

        // Registro: fuera de «body» para poder verlo aunque la vibración esté apagada.
        val lg = Screens.card(this)
        lg.addView(Ui.text(this, "📋  Registro", 16f, Ui.GOLD, true))
        lg.addView(Ui.text(this, "Cuenta en frases qué hace la app (aparato, análisis, script, envíos), qué falla y qué se podría mejorar. Solo se guarda en memoria y no sale del móvil.", 12f, Ui.MUT), Ui.lp(-1, -2, top = Ui.dp(this, 4)))
        lg.addView(toggle("Mostrar el registro en pantalla (también en el visor)", AppLog.shown) { AppLog.shown = it; refreshLog() })
        logWrap = LinearLayout(this)
        logWrap.orientation = LinearLayout.VERTICAL
        logText = Ui.text(this, "", 11f, Ui.TXT).also { it.typeface = android.graphics.Typeface.MONOSPACE; it.setTextIsSelectable(true) }
        logText.background = Ui.rounded(this, android.graphics.Color.parseColor("#0D0407"), 10, Ui.LINE)
        logText.setPadding(Ui.dp(this, 8), Ui.dp(this, 8), Ui.dp(this, 8), Ui.dp(this, 8))
        logWrap.addView(logText, Ui.lp(-1, -2, top = Ui.dp(this, 6)))
        val row = LinearLayout(this)
        for ((label, act) in listOf<Pair<String, () -> Unit>>("Ver todo" to { showAll() }, "Copiar" to { copyLog() }, "Compartir" to { shareLog() }, "Borrar" to { AppLog.clear() })) {
            row.addView(Ui.button(this, label, false, act).also { it.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13f); it.setPadding(Ui.dp(this, 6), 0, Ui.dp(this, 6), 0) },
                Ui.lp(0, -2, top = Ui.dp(this, 8), right = Ui.dp(this, 4)).also { it.weight = 1f })
        }
        logWrap.addView(row)
        lg.addView(logWrap)
        col.addView(lg, Ui.lp(-1, -2, top = g))
        setContentView(scroll)
        refresh()
    }

    override fun onResume() {
        super.onResume(); Haptics.listen(listener); AppLog.listen(onLog); refresh(); refreshLog()
        main.post(ticker)
    }
    override fun onPause() {
        Haptics.unlisten(listener); AppLog.unlisten(onLog)
        main.removeCallbacksAndMessages(null)
        if (testing) { testing = false; Haptics.halt("prueba interrumpida") }
        super.onPause()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        if (requestCode == ImmersionUi.MIC_REQUEST) { ImmersionUi.onMicResult(this, grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED); refreshImmersion(); return }
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
    }

    private fun refresh() {
        refreshImmersion()
        body.visibility = if (Haptics.enabled) View.VISIBLE else View.GONE
        linkText.text = Haptics.linkText
        btnLink.text = if (Haptics.link == null) "Conectar" else "Desconectar"
        btnTest.visibility = if (Haptics.ready) View.VISIBLE else View.GONE
        val j = Haptics.job
        work.text = when {
            j == null -> "Ahora mismo no se está preparando ningún script."
            j.error != null -> j.error
            j.running -> "Preparando «" + j.source.name + "»: " + HapticService.progress(j) +
                (if (j.speed > 0f) " · " + String.format(java.util.Locale.US, "%.1f", j.speed) + "× más rápido que verlo" else "")
            else -> "Listo: «" + j.source.name + "»"
        }
        val pr = if (j != null && j.running) j.progress() else -1
        bar.visibility = if (pr >= 0) View.VISIBLE else View.GONE
        if (pr >= 0) bar.progress = pr
        btnCancel.visibility = if (j?.running == true) View.VISIBLE else View.GONE
        saved.text = "Scripts guardados: " + ScriptStore.count(this)
    }

    private var testing = false
    private fun test() {
        if (testing) return
        testing = true
        val steps = listOf(35 to 1200, 65 to 1200, 35 to 1000, 65 to 1000, 50 to 1200)
        var at = 0L
        for ((p, ms) in steps) { main.postDelayed({ Haptics.send(Sync.Command(Sync.Move(p, ms), 25)) }, at); at += ms }
        AppLog.info("Aparato", "Prueba: movimiento suave de ${at / 1000} s.")
        main.postDelayed({ testing = false; Haptics.halt("fin de la prueba") }, at)
    }

    private fun refreshLog() {
        logWrap.visibility = if (AppLog.shown) View.VISIBLE else View.GONE
        if (AppLog.shown) logText.text = AppLog.render(40)
    }

    private fun showAll() {
        val t = Ui.text(this, AppLog.plain().ifEmpty { "Registro vacío." }, 11f, Ui.TXT).also { it.typeface = android.graphics.Typeface.MONOSPACE; it.setTextIsSelectable(true) }
        val p = Ui.dp(this, 12); t.setPadding(p, p, p, p)
        val sv = ScrollView(this); sv.addView(t)
        sv.post { sv.fullScroll(View.FOCUS_DOWN) }
        AlertDialog.Builder(this).setTitle("Registro (${AppLog.size()} líneas)").setView(sv).setPositiveButton("Cerrar", null).show()
    }

    private fun copyLog() {
        val cm = getSystemService(android.content.ClipboardManager::class.java)
        cm.setPrimaryClip(android.content.ClipData.newPlainText("Registro BareGlass", AppLog.plain()))
        android.widget.Toast.makeText(this, "Registro copiado.", android.widget.Toast.LENGTH_SHORT).show()
    }

    private fun shareLog() {
        val i = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, AppLog.plain())
        try { startActivity(Intent.createChooser(i, "Compartir el registro")) } catch (_: Exception) { }
    }

    private fun openIntiface() {
        val i = packageManager.getLaunchIntentForPackage("com.nonpolynomial.intiface_central")
            ?: Intent(Intent.ACTION_VIEW, Uri.parse("https://intiface.com/central"))
        try { startActivity(i) } catch (e: Exception) { Screens.info(this, "Intiface Central", "Descárgala desde intiface.com/central") }
    }

    private fun toggle(label: String, value: Boolean, change: (Boolean) -> Unit) = Switch(this).apply {
        text = label; setTextColor(Ui.TXT); textSize = 15f; minHeight = Ui.dp(context, 48); isChecked = value
        setOnCheckedChangeListener { _, v -> change(v) }
    }

    private fun slider(parent: LinearLayout, label: (Int) -> String, max: Int, value: Int, done: (Int) -> Unit) {
        val t = Ui.text(this, label(value), 13f, Ui.MUT)
        parent.addView(t, Ui.lp(-1, -2, top = Ui.dp(this, 10)))
        val b = SeekBar(this)
        b.max = max; b.progress = value
        b.progressTintList = android.content.res.ColorStateList.valueOf(Ui.ACC)
        b.thumbTintList = android.content.res.ColorStateList.valueOf(Ui.ACC)
        b.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, user: Boolean) { t.text = label(p) }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar) { done(s.progress) }
        })
        parent.addView(b)
    }

    companion object {
        fun askNotifications(a: Activity) {
            if (Build.VERSION.SDK_INT >= 33 && a.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                a.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 9)
        }
    }
}
