package com.bareglass.app.haptics

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max

/**
 * Lee el sonido mientras pasa hacia el altavoz (sin cambiarlo) y guarda el nivel de cada tramo con su
 * momento del vídeo. El sonido se procesa un poco antes de oírse, así que el nivel ya está listo cuando toca.
 * No necesita el permiso del micrófono: es el propio audio del vídeo.
 */
class AudioMeter : BaseAudioProcessor() {
    private val ring = IntArray(RING)
    @Volatile private var written = 0L
    /** Sube en cada salto del vídeo (el reproductor vacía el audio). */
    @Volatile var epoch = 0; private set
    @Volatile private var baseMs = -1L
    @Volatile private var baseEpoch = -1
    private var env: AudioEnvelope? = null
    private var channels = 2
    private var float = false
    @Volatile var active = false; private set

    override fun onConfigure(f: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (f.encoding != C.ENCODING_PCM_16BIT && f.encoding != C.ENCODING_PCM_FLOAT) { active = false; return AudioProcessor.AudioFormat.NOT_SET }
        channels = max(1, f.channelCount); float = f.encoding == C.ENCODING_PCM_FLOAT
        env = AudioEnvelope(f.sampleRate)
        active = true
        return f
    }

    override fun queueInput(input: ByteBuffer) {
        val n = input.remaining()
        if (n == 0) return
        val e = env
        if (e != null) {
            val b = input.duplicate().order(ByteOrder.nativeOrder())
            val frame = channels * (if (float) 4 else 2)
            var w = written
            while (b.remaining() >= frame) {
                var s = 0f
                for (c in 0 until channels) s += if (float) b.float else b.short / 32768f
                val lv = e.add(s / channels)
                if (lv >= 0) { ring[(w % RING).toInt()] = lv; w++ }
            }
            written = w
        }
        val out = replaceOutputBuffer(n)
        out.put(input)
        out.flip()
    }

    override fun onFlush() { written = 0L; epoch++; if (active) env = AudioEnvelope(inputAudioFormat.sampleRate.coerceAtLeast(8000)) }
    override fun onReset() { written = 0L; epoch++; env = null; active = false }

    /** Desde el visor: fija a qué momento del vídeo corresponde el principio del audio tras cada salto. */
    fun anchor(positionMs: Long) { val e = epoch; if (baseEpoch != e) { baseEpoch = e; baseMs = positionMs } }

    /** [levelAt] como función, para [Sync.audio]. */
    val reader: (Long) -> Int = { levelAt(it) }

    /** Nivel del sonido en el momento [t] del vídeo, o -1 si todavía no se ha leído. */
    fun levelAt(t: Long): Int {
        if (baseEpoch != epoch || baseMs < 0) return -1
        val k = (t - baseMs) / AudioEnvelope.HOP_MS
        val w = written
        if (k < 0 || k >= w || k < w - RING + 1) return -1
        return ring[(k % RING).toInt()]
    }

    private companion object { const val RING = 3000 }   // 60 s
}

/** Reproductor con el medidor de sonido enganchado a su salida de audio. */
class MeteredRenderersFactory(ctx: Context, private val meter: AudioMeter) : DefaultRenderersFactory(ctx) {
    override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink =
        DefaultAudioSink.Builder(context)
            .setEnableFloatOutput(enableFloatOutput)
            .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
            .setAudioProcessors(arrayOf<AudioProcessor>(meter))
            .build()
}
