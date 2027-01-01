package com.bareglass.app

import android.content.Context
import android.content.SharedPreferences

/** Los tres tipos de vídeo de Inicio. Cada uno abre el visor con sus propios ajustes. */
enum class VideoKind(val icon: String, val label: String, val play: String, val hint: String) {
    NORMAL("🎬", "Normales", "▶ Ver", "En la pantalla del móvil, sin gafas."),
    VR("🥽", "VR", "▶ Ver en VR", "Con las gafas: una pantalla de cine a tu alrededor que sigue tu cabeza."),
    AR("🪟", "Passthrough AR", "▶ Ver en AR", "Con las gafas y la cámara trasera: ves tu habitación y la pantalla flota en ella.");

    companion object {
        fun of(i: Int) = values().getOrElse(i) { VR }
    }
}

/**
 * Ajustes del visor guardados por tipo de vídeo. Arrancan con los ideales de cada tipo; lo que cambies en el
 * visor (zoom, curva, altura…) se guarda solo para ese tipo. «Ajustes ideales» los devuelve al principio.
 */
object ViewProfile {
    data class Ideal(
        val mode: Int, val curved: Boolean, val zoom: Float, val heightScale: Float, val lens: Int, val separation: Float,
        val opacity: Float = 1f, val worldScale: Float = 1f, val camGain: Float = 1f
    )

    fun ideal(k: VideoKind): Ideal = when (k) {
        // Móvil en la mano: imagen entera, sin lentes ni seguimiento.
        VideoKind.NORMAL -> Ideal(StereoRenderer.MODE_2D, curved = false, zoom = 1f, heightScale = 1f, lens = 0, separation = 0f)
        // Cine envolvente: pantalla curva grande, algo estirada en alto para llenar la vista.
        VideoKind.VR -> Ideal(StereoRenderer.MODE_VR, curved = true, zoom = 1f, heightScale = 1.35f, lens = 2, separation = -0.08f)
        // Pantalla plana del tamaño de una tele grande flotando en la habitación, sin estirar; el mundo a escala real.
        VideoKind.AR -> Ideal(StereoRenderer.MODE_AR, curved = false, zoom = 0.62f, heightScale = 1f, lens = 2, separation = -0.08f, opacity = 1f, worldScale = 1f, camGain = 1f)
    }

    fun prefs(ctx: Context, k: VideoKind): SharedPreferences {
        migrate(ctx)
        return ctx.getSharedPreferences("player_" + k.name.lowercase(), Context.MODE_PRIVATE)
    }

    fun reset(ctx: Context, k: VideoKind) { prefs(ctx, k).edit().clear().apply() }

    /** Los ajustes de antes (un solo perfil) pasan al perfil VR, que era el uso normal. */
    private fun migrate(ctx: Context) {
        val old = ctx.getSharedPreferences("player", Context.MODE_PRIVATE)
        if (old.getBoolean("migrated", false)) return
        val vr = ctx.getSharedPreferences("player_vr", Context.MODE_PRIVATE).edit()
        for ((k, v) in old.all) when (v) {
            is Boolean -> vr.putBoolean(k, v)
            is Float -> vr.putFloat(k, v)
            is Int -> if (k != "mode") vr.putInt(k, v)
            is String -> vr.putString(k, v)
            is Long -> vr.putLong(k, v)
        }
        vr.apply()
        old.edit().putBoolean("migrated", true).apply()
    }
}
