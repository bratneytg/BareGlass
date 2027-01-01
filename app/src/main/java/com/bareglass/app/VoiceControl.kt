package com.bareglass.app

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/**
 * Escucha órdenes mientras el visor está abierto. Usa el reconocimiento del propio móvil cuando lo hay
 * (sin internet); si no, el de Google. Se reinicia sola tras cada frase o silencio.
 */
class VoiceControl(private val ctx: Context, private val onCommand: (VoiceCmd) -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private var rec: SpeechRecognizer? = null
    private var running = false
    private var firedThisRound = false
    private var errors = 0

    val available: Boolean get() = SpeechRecognizer.isRecognitionAvailable(ctx) ||
        (Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(ctx))

    fun start() {
        if (running) return
        if (!available) { AppLog.warn(A, "Este móvil no tiene reconocimiento de voz: las órdenes de voz no funcionarán."); return }
        running = true; errors = 0
        val onDevice = Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(ctx)
        rec = (if (onDevice) SpeechRecognizer.createOnDeviceSpeechRecognizer(ctx) else SpeechRecognizer.createSpeechRecognizer(ctx)).also { it.setRecognitionListener(listener) }
        AppLog.ok(A, "Escuchando órdenes de voz" + (if (onDevice) " (en el móvil, sin internet)" else "") + ": «pausa», «sigue», «más fuerte», «más suave», «adelante», «atrás», «centrar».")
        AppLog.tip("voice-headphones", A, "Con auriculares funciona mejor: el micrófono no oye el sonido del vídeo.")
        listen()
    }

    fun stop() {
        if (!running) return
        running = false
        main.removeCallbacksAndMessages(null)
        rec?.let { runCatching { it.cancel(); it.destroy() } }
        rec = null
        AppLog.info(A, "Órdenes de voz desactivadas.")
    }

    private fun listen() {
        if (!running) return
        firedThisRound = false
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "es-ES")
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, ctx.packageName)
        try { rec?.startListening(i) } catch (e: Exception) { retry(1500L) }
    }

    private fun retry(ms: Long) { main.removeCallbacksAndMessages(null); main.postDelayed({ listen() }, ms) }

    private fun handle(b: Bundle?) {
        if (firedThisRound) return
        val list = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) ?: return
        for (s in list) {
            val c = VoiceCommands.parse(s) ?: continue
            firedThisRound = true
            AppLog.info(A, "Oído «$s» → ${c.label}.")
            onCommand(c)
            return
        }
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(eventType: Int, params: Bundle?) {}
        override fun onPartialResults(partialResults: Bundle?) = handle(partialResults)
        override fun onResults(results: Bundle?) { handle(results); errors = 0; retry(150L) }
        override fun onError(error: Int) {
            if (!running) return
            when (error) {
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                    AppLog.error(A, "Falta el permiso del micrófono: las órdenes de voz se apagan.")
                    running = false; Immersion.voice = false; return
                }
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> retry(150L)
                else -> {
                    errors++
                    if (errors == 5) AppLog.warn(A, "El reconocimiento de voz falla a menudo (código $error). Sigo intentándolo.")
                    retry(if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) 1200L else minOf(500L * errors, 5000L))
                }
            }
        }
    }

    private companion object { const val A = "Voz" }
}
