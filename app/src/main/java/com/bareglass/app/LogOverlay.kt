package com.bareglass.app

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Registro en directo encima del vídeo. No recoge toques: los controles de debajo siguen funcionando.
 * En VR se dibuja dos veces, una por ojo, para poder leerlo con las gafas puestas.
 */
class LogOverlay(ctx: Context) : LinearLayout(ctx) {
    private val left = line(ctx)
    private val right = line(ctx)
    private val cellL = FrameLayout(ctx)
    private val cellR = FrameLayout(ctx)
    private val flashL = bigLine(ctx)
    private val flashR = bigLine(ctx)
    private val hideFlash = Runnable { flashL.visibility = GONE; flashR.visibility = GONE }
    private val listener: () -> Unit = { update() }

    /** true en modo VR: una copia centrada en cada mitad de la pantalla. */
    var split = false
        set(v) { field = v; arrange(); update() }

    init {
        orientation = HORIZONTAL
        isClickable = false; isFocusable = false
        AppLog.init(ctx)
        cellL.addView(left); cellR.addView(right)
        cellL.addView(flashL); cellR.addView(flashR)
        addView(cellL, LayoutParams(0, -1, 1f))
        addView(cellR, LayoutParams(0, -1, 1f))
        arrange()
    }

    private fun line(c: Context) = TextView(c).apply {
        typeface = Typeface.MONOSPACE
        setTextColor(Color.WHITE)
        setBackgroundColor(Color.parseColor("#B8000000"))
        val p = Ui.dp(c, 6); setPadding(p, p, p, p)
        isClickable = false; isFocusable = false
    }

    private fun bigLine(c: Context) = TextView(c).apply {
        setTextColor(Color.WHITE)
        setTypeface(typeface, Typeface.BOLD)
        gravity = Gravity.CENTER
        background = Ui.rounded(c, Color.parseColor("#CC000000"), 14, Ui.ACC)
        val p = Ui.dp(c, 12); setPadding(p, Ui.dp(c, 8), p, Ui.dp(c, 8))
        visibility = GONE
        isClickable = false; isFocusable = false
    }

    /** Mensaje corto y grande en el centro (en VR, uno por ojo), aunque el registro esté oculto. */
    fun flash(msg: String) {
        flashL.text = msg; flashR.text = msg
        flashL.visibility = VISIBLE; flashR.visibility = if (split) VISIBLE else GONE
        removeCallbacks(hideFlash); postDelayed(hideFlash, 1600L)
    }

    private fun arrange() {
        val c = context
        cellR.visibility = if (split) VISIBLE else GONE
        for (f in listOf(flashL, flashR)) {
            f.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (split) 15f else 20f)
            f.layoutParams = FrameLayout.LayoutParams(-2, -2, Gravity.CENTER)
        }
        for (t in listOf(left, right)) {
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (split) 9f else 11f)
            t.layoutParams = if (split) {
                // Dentro de la zona que se ve bien con la lente: centrado y algo por debajo.
                FrameLayout.LayoutParams(-1, -2, Gravity.CENTER).also { val m = Ui.dp(c, 34); it.setMargins(m, Ui.dp(c, 70), m, 0) }
            } else {
                FrameLayout.LayoutParams(-1, -2, Gravity.TOP).also { val m = Ui.dp(c, 10); it.setMargins(m, Ui.dp(c, 64), m, 0) }
            }
        }
    }

    private fun update() {
        val on = AppLog.shown
        left.visibility = if (on) VISIBLE else GONE
        right.visibility = if (on) VISIBLE else GONE
        if (!on) return
        val txt = AppLog.render(if (split) 8 else 14)
        left.text = txt
        if (split) right.text = txt
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); AppLog.listen(listener); update() }
    override fun onDetachedFromWindow() { AppLog.unlisten(listener); super.onDetachedFromWindow() }

    /** Tras cambiar el interruptor desde otra pantalla. */
    fun refresh() = update()
}
