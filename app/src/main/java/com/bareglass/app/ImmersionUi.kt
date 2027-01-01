package com.bareglass.app

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Button
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import com.bareglass.app.haptics.Haptics
import com.bareglass.app.haptics.Sync

/** Bloque de ajustes «Inmersión»: el mismo en el visor (⚙) y en Vibración. */
object ImmersionUi {
    const val MIC_REQUEST = 91

    fun micGranted(a: Activity) = Build.VERSION.SDK_INT < 23 || a.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** Activa las órdenes de voz, pidiendo antes el micrófono si hace falta (el resultado llega a la pantalla). */
    @Suppress("DEPRECATION")
    fun enableVoice(a: Activity) {
        if (micGranted(a)) { Immersion.voice = true; return }
        a.requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), MIC_REQUEST)
    }

    /** Lo llama la pantalla desde onRequestPermissionsResult. */
    fun onMicResult(a: Activity, granted: Boolean) {
        Immersion.voice = granted
        if (!granted) android.widget.Toast.makeText(a, "Sin el micrófono no se pueden usar las órdenes de voz.", android.widget.Toast.LENGTH_LONG).show()
    }

    /**
     * [onIntensity] se llama al mover la barra de intensidad (el visor la aplica al momento).
     * Con [extras] se añaden las opciones que no son del visor: preparar al guardar y la cola.
     */
    fun build(a: Activity, parent: LinearLayout, extras: Boolean, onIntensity: () -> Unit = {}): () -> Unit {
        Immersion.init(a); Haptics.init(a)
        val gap = Ui.dp(a, 8)
        parent.addView(Ui.text(a, "✨ Inmersión (todo opcional)", 15f, Ui.GOLD, true), Ui.lp(-1, -2, top = Ui.dp(a, 14), bottom = Ui.dp(a, 6)))
        val buttons = ArrayList<Pair<Button, () -> String>>()
        fun add(label: () -> String, click: () -> Unit) {
            lateinit var b: Button
            b = Ui.button(a, label(), false) { click(); b.text = label() }
            buttons.add(b to label)
            parent.addView(b, Ui.lp(-1, -2, bottom = gap))
        }
        fun yn(v: Boolean) = if (v) "sí" else "no"
        add({ "🎮 Mando Bluetooth o teclado: " + yn(Immersion.remote) }) { Immersion.remote = !Immersion.remote }
        add({ "🔊 Botones de volumen = intensidad: " + yn(Immersion.volumeKeys) }) { Immersion.volumeKeys = !Immersion.volumeKeys }
        add({ "🙆 Gestos con la cabeza (VR): " + yn(Immersion.headGestures) }) { Immersion.headGestures = !Immersion.headGestures }
        add({ "🎙 Órdenes de voz: " + yn(Immersion.voice) }) { if (Immersion.voice) Immersion.voice = false else enableVoice(a) }
        add({ "🎵 Vibración con el sonido: " + Immersion.audioLabel() }) { Immersion.audioMix = Immersion.nextAudioMix() }
        if (!extras) {
            add({ "🌌 Sala de cine oscura (VR): " + yn(Immersion.room) }) { Immersion.room = !Immersion.room }
            add({ "🎧 Sonido que gira con la cabeza (VR): " + yn(Immersion.spatial) }) { Immersion.spatial = !Immersion.spatial }
        }

        val lbl = Ui.text(a, "", 13f, Ui.MUT)
        fun showGain() { lbl.text = "📳 Intensidad del aparato: ${Haptics.intensity} %" }
        showGain()
        parent.addView(lbl)
        val bar = SeekBar(a)
        bar.max = (Sync.GAIN_MAX - Sync.GAIN_MIN) / 5
        bar.progress = (Haptics.intensity - Sync.GAIN_MIN) / 5
        bar.progressTintList = android.content.res.ColorStateList.valueOf(Ui.ACC)
        bar.thumbTintList = android.content.res.ColorStateList.valueOf(Ui.ACC)
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, user: Boolean) { if (user) { Haptics.intensity = Sync.GAIN_MIN + p * 5; showGain(); onIntensity() } }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })
        parent.addView(bar, Ui.lp(-1, -2, bottom = gap))

        var queue: TextView? = null
        if (extras) {
            add({ "📥 Preparar la vibración al guardar un enlace: " + yn(Haptics.prepOnSave) }) { Haptics.prepOnSave = !Haptics.prepOnSave }
            parent.addView(Ui.button(a, "Preparar ya todos mis enlaces guardados", false) { prepareAllSaved(a) }, Ui.lp(-1, -2, bottom = gap))
            queue = Ui.text(a, "", 13f, Ui.TXT)
            parent.addView(queue, Ui.lp(-1, -2, bottom = gap))
        }

        parent.addView(Ui.text(a,
            "Mando o teclado: Play/Pausa, OK o espacio = pausa · ← → = 10 s · ↑ ↓ = intensidad · Menú = centrar.\n" +
                "Cabeza (en VR): dos asentimientos seguidos = pausa/sigue · ladear la cabeza a la derecha o izquierda y mantener = más o menos intensidad.\n" +
                "Voz: «pausa», «sigue», «más fuerte», «más suave», «adelante», «atrás», «centrar». Mejor con auriculares.\n" +
                "Vibración con el sonido: mezcla el ritmo del audio con el script; funciona también en directo. Ajusta solo la vibración, no el vaivén." +
                (if (extras) "\nZona automática: elígela en «Zona a seguir»." else ""),
            12f, Ui.MUT), Ui.lp(-1, -2, bottom = gap))

        val refresh = {
            for ((b, l) in buttons) b.text = l()
            bar.progress = (Haptics.intensity - Sync.GAIN_MIN) / 5; showGain()
            queue?.text = when {
                PrepQueue.busy -> "Preparando: «${PrepQueue.currentName}» · en cola: ${PrepQueue.pending}"
                PrepQueue.pending > 0 -> "En cola: ${PrepQueue.pending} (se preparan con el visor cerrado)"
                else -> "Cola vacía."
            }
        }
        refresh()
        return refresh
    }

    private fun prepareAllSaved(a: Activity) {
        val app = a.applicationContext
        PrepQueue.init(app)
        if (!Haptics.enabled) { android.widget.Toast.makeText(a, "Activa antes la vibración.", android.widget.Toast.LENGTH_LONG).show(); return }
        val layout = MainActivity.LAYOUTS.getOrElse(a.getSharedPreferences("home", Activity.MODE_PRIVATE).getInt("layoutIdx", 0)) { Layout.MONO }
        Api.async({ LinkStore.list(app) }) { r ->
            r.onSuccess { l ->
                if (l.isEmpty()) android.widget.Toast.makeText(a, "No tienes enlaces guardados.", android.widget.Toast.LENGTH_LONG).show()
                else { PrepQueue.addAll(l.map { it.url }, layout); android.widget.Toast.makeText(a, "${l.size} enlaces en cola.", android.widget.Toast.LENGTH_LONG).show() }
            }.onFailure { android.widget.Toast.makeText(a, Api.message(it), android.widget.Toast.LENGTH_LONG).show() }
        }
    }
}
