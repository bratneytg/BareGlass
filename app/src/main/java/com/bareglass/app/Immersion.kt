package com.bareglass.app

import android.content.Context
import android.content.SharedPreferences

/**
 * Opciones de inmersión. Todas vienen apagadas: sin tocarlas, la app funciona exactamente igual que antes.
 * Se guardan en el móvil y se leen desde el visor y desde los ajustes de vibración.
 */
object Immersion {
    private lateinit var p: SharedPreferences
    private val listeners = LinkedHashSet<() -> Unit>()

    fun init(ctx: Context) { if (!::p.isInitialized) p = ctx.applicationContext.getSharedPreferences("immersion", Context.MODE_PRIVATE) }

    private fun flag(key: String, v: Boolean) { p.edit().putBoolean(key, v).apply(); changed() }

    /** Mando Bluetooth, teclado o botones multimedia de unos auriculares controlan el visor. */
    var remote: Boolean
        get() = p.getBoolean("remote", false)
        set(v) = flag("remote", v)
    /** Los botones de volumen cambian la intensidad del aparato en vez del volumen. */
    var volumeKeys: Boolean
        get() = p.getBoolean("volkeys", false)
        set(v) = flag("volkeys", v)
    /** Doble asentimiento = pausa; inclinar la cabeza = intensidad. Solo en modo VR. */
    var headGestures: Boolean
        get() = p.getBoolean("gestures", false)
        set(v) = flag("gestures", v)
    /** Órdenes de voz («pausa», «sigue», «más fuerte»…). Necesita el permiso del micrófono. */
    var voice: Boolean
        get() = p.getBoolean("voice", false)
        set(v) = flag("voice", v)
    /** Cuánto manda el sonido en la vibración: 0 = nada (como antes), 100 = solo el sonido. */
    var audioMix: Int
        get() = p.getInt("audiomix", 0)
        set(v) { p.edit().putInt("audiomix", v.coerceIn(0, 100)).apply(); changed() }
    /** Sala de cine oscura: el vídeo ilumina el suelo y se refleja en él. Solo en modo VR. */
    var room: Boolean
        get() = p.getBoolean("room", false)
        set(v) = flag("room", v)
    /** El sonido sale de la pantalla: al girar la cabeza, se oye más por el lado donde queda. */
    var spatial: Boolean
        get() = p.getBoolean("spatial", false)
        set(v) = flag("spatial", v)

    val AUDIO_STEPS = intArrayOf(0, 25, 50, 75, 100)
    fun nextAudioMix(): Int = AUDIO_STEPS.firstOrNull { it > audioMix } ?: 0
    fun audioLabel(v: Int = audioMix) = if (v <= 0) "no" else if (v >= 100) "solo el sonido" else "$v %"

    fun listen(l: () -> Unit) { listeners.add(l) }
    fun unlisten(l: () -> Unit) { listeners.remove(l) }
    private fun changed() { for (l in listeners.toList()) l() }
}
