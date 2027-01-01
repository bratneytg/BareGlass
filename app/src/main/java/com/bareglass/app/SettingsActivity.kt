package com.bareglass.app

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.LinearLayout
import com.bareglass.app.haptics.Haptics

/** Ajustes generales: control sin tocar el móvil, inmersión en VR y vibración. Valen para todos los vídeos. */
class SettingsActivity : Activity() {
    private var refresh: () -> Unit = {}
    private val main = Handler(Looper.getMainLooper())
    private val tick = object : Runnable { override fun run() { refresh(); main.postDelayed(this, 1000) } }
    private val onChange: () -> Unit = { refresh() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Immersion.init(this); Haptics.init(this); PrepQueue.init(this)
        val (scroll, col) = Screens.page(this)
        val g = Ui.dp(this, 12)
        val head = LinearLayout(this)
        head.gravity = Gravity.CENTER_VERTICAL
        head.addView(Ui.text(this, "←", 24f, Ui.GOLD, true).also { it.setPadding(0, 0, Ui.dp(this, 16), 0); it.setOnClickListener { finish() } })
        head.addView(Ui.text(this, "⚙  Ajustes generales", 22f, Ui.TXT, true).also { it.typeface = android.graphics.Typeface.SERIF })
        col.addView(head, Ui.lp(-1, -2, bottom = g))
        col.addView(Ui.text(this, "Valen para todos los vídeos. Todo viene apagado: actívalo solo si lo quieres. Lo propio de cada vídeo (zoom, curva, Passthrough AR…) está en el ⚙ del visor.", 13f, Ui.MUT), Ui.lp(-1, -2, bottom = g))

        val card = Screens.card(this)
        refresh = ImmersionUi.build(this, card)
        col.addView(card, Ui.lp(-1, -2, bottom = g))

        col.addView(Ui.button(this, "📳  Vibración: aparato, zona a seguir y script", false) { startActivity(Intent(this, HapticActivity::class.java)) }, Ui.lp(-1, -2, bottom = g))
        setContentView(scroll)
    }

    override fun onResume() {
        super.onResume()
        Immersion.listen(onChange); PrepQueue.listen(onChange)
        main.post(tick)
    }

    override fun onPause() {
        Immersion.unlisten(onChange); PrepQueue.unlisten(onChange)
        main.removeCallbacks(tick)
        super.onPause()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        if (requestCode == ImmersionUi.MIC_REQUEST) { ImmersionUi.onMicResult(this, grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED); refresh(); return }
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
    }
}
