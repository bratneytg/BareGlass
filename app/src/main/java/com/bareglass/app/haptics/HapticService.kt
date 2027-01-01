package com.bareglass.app.haptics

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import com.bareglass.app.R

/** Mantiene vivos el análisis y la vibración con la app en segundo plano o la pantalla apagada. */
class HapticService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private var idle = 0
    private var shown = ""

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Haptics.init(this)
        val n = note(text())
        if (Build.VERSION.SDK_INT >= 29) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        else startForeground(ID, n)
        if (intent?.action == STOP) {
            onStop?.invoke()
            Haptics.halt("pulsado «Parar» en la notificación"); Haptics.close()
            finishNow()
            return START_NOT_STICKY
        }
        idle = 0
        main.removeCallbacks(tick); main.post(tick)
        return START_NOT_STICKY
    }

    private val tick = object : Runnable {
        override fun run() {
            if (Haptics.job?.running == true || playing) idle = 0 else idle++
            if (idle > 5) { finishNow(); return }
            val t = text()
            if (t != shown) { shown = t; getSystemService(NotificationManager::class.java).notify(ID, note(t)) }
            main.postDelayed(this, 1000)
        }
    }

    private fun finishNow() {
        main.removeCallbacks(tick)
        @Suppress("DEPRECATION") stopForeground(true)
        stopSelf()
    }

    /** Se ha quitado la app de recientes: nada debe seguir moviéndose. */
    override fun onTaskRemoved(rootIntent: Intent?) { onStop?.invoke(); Haptics.close(); Haptics.disconnect(); finishNow() }
    override fun onDestroy() { main.removeCallbacks(tick); super.onDestroy() }

    private fun text(): String {
        val j = Haptics.job
        val a = if (j != null && j.running) "Preparando script: " + progress(j) else null
        return listOfNotNull(if (playing) "Reproduciendo" else null, a).joinToString(" · ").ifEmpty { "Listo" }
    }

    @Suppress("DEPRECATION")
    private fun note(t: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        val b = if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel(CH, "Vibración sincronizada", NotificationManager.IMPORTANCE_LOW))
            Notification.Builder(this, CH)
        } else Notification.Builder(this)
        val stop = PendingIntent.getService(this, 1, Intent(this, HapticService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        val open = packageManager.getLaunchIntentForPackage(packageName)?.let { PendingIntent.getActivity(this, 2, it, PendingIntent.FLAG_IMMUTABLE) }
        // Sin nombre de video ni detalles: puede verse en la pantalla de bloqueo.
        val j = Haptics.job
        val pr = if (j != null && j.running) j.progress() else -1
        if (pr >= 0) b.setProgress(100, pr, false)
        return b.setSmallIcon(R.drawable.ic_wave).setContentTitle("BareGlass").setContentText(t)
            .setVisibility(Notification.VISIBILITY_PRIVATE).setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Parar", stop).build()).build()
    }

    companion object {
        private const val ID = 71
        private const val CH = "haptics"
        private const val STOP = "com.bareglass.app.PARAR"
        /** Hay reproducción que debe seguir aunque no se vea la app. */
        @Volatile var playing = false
        /** El visor abierto se apunta aquí para que «Parar» también lo pause. */
        var onStop: (() -> Unit)? = null

        fun start(ctx: Context) {
            try {
                val i = Intent(ctx, HapticService::class.java)
                if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
            } catch (e: IllegalStateException) {
                // Android no deja arrancarlo desde segundo plano; si ya estaba en marcha, sigue.
            }
        }

        fun progress(j: Haptics.Job): String {
            val p = j.progress()
            val eta = j.etaMs
            return (if (p >= 0) "$p %" else "va por " + com.bareglass.app.Ui.fmtTime(j.frontierMs)) +
                (if (eta > 0) " · faltan ~" + com.bareglass.app.Ui.fmtTime(eta) else "")
        }
    }
}
