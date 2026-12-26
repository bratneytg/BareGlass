package com.bareglass.app.haptics

import android.graphics.RectF
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.MediaFormatUtil
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.BaseRenderer
import androidx.media3.exoplayer.MediaClock
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.source.MediaSource
import java.io.IOException

/**
 * «Pantalla» de ExoPlayer que no pinta nada: descodifica lo más rápido que puede y entrega
 * la imagen reducida. Hace también de reloj, así que el reproductor avanza a la velocidad
 * del análisis y sirve para lo mismo que el visor: archivos, enlaces directos, HLS y DASH.
 */
class ScoutRenderer(
    zone: RectF,
    private val onFrame: (ByteArray, Int, Int, Long) -> Unit,
    private val onJump: () -> Unit,
) : BaseRenderer(C.TRACK_TYPE_VIDEO), MediaClock {
    /** En pausa: ni descodifica ni sigue descargando más allá de lo ya pedido. */
    @Volatile var hold = false

    private val sampler = LumaSampler(zone)
    private val input = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_DISABLED)
    private val info = MediaCodec.BufferInfo()
    private var format: Format? = null
    private var codec: MediaCodec? = null
    private var inputIndex = -1
    private var inputEnded = false
    private var ended = false
    private var offsetUs = 0L
    private var clockUs = 0L
    private var lastUs = Long.MIN_VALUE

    override fun getName() = "BareGlassScout"
    override fun getMediaClock(): MediaClock = this
    override fun getPositionUs() = clockUs
    override fun setPlaybackParameters(playbackParameters: PlaybackParameters) {}
    override fun getPlaybackParameters(): PlaybackParameters = PlaybackParameters.DEFAULT
    override fun isEnded() = ended
    override fun isReady() = hold || isSourceReady || codec != null && inputEnded

    override fun supportsFormat(format: Format): Int = RendererCapabilities.create(
        when {
            !MimeTypes.isVideo(format.sampleMimeType) -> C.FORMAT_UNSUPPORTED_TYPE
            format.cryptoType != C.CRYPTO_TYPE_NONE || format.drmInitData != null -> C.FORMAT_UNSUPPORTED_DRM
            else -> C.FORMAT_HANDLED
        },
        RendererCapabilities.ADAPTIVE_NOT_SEAMLESS, RendererCapabilities.TUNNELING_NOT_SUPPORTED
    )

    override fun onStreamChanged(formats: Array<out Format>, startPositionUs: Long, offsetUs: Long, mediaPeriodId: MediaSource.MediaPeriodId) {
        this.offsetUs = offsetUs
    }

    override fun onPositionReset(positionUs: Long, joining: Boolean) {
        releaseCodec()
        inputEnded = false; ended = false
        clockUs = positionUs; lastUs = Long.MIN_VALUE
        onJump()
    }

    override fun onDisabled() { releaseCodec(); format = null }

    override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
        if (hold || ended) return
        val until = System.nanoTime() + 30_000_000L
        try {
            do { val moved = drain() or feed() } while (moved && !ended && !hold && System.nanoTime() < until)
        } catch (e: MediaCodec.CodecException) {
            throw createRendererException(IOException("Este móvil no puede descodificar el vídeo a la vez que lo reproduce.", e), format, 4003)
        }
    }

    private fun feed(): Boolean {
        if (inputEnded) return false
        val c = codec
        if (c == null) {
            if (format == null) {
                val h = formatHolder; input.clear()
                if (readSource(h, input, androidx.media3.exoplayer.source.SampleStream.FLAG_REQUIRE_FORMAT) != C.RESULT_FORMAT_READ) return false
                format = h.format
            }
            codec = open(format!!)
            return true
        }
        if (inputIndex < 0) inputIndex = c.dequeueInputBuffer(0)
        if (inputIndex < 0) return false
        input.clear()
        input.data = c.getInputBuffer(inputIndex)!!.also { it.clear() }
        val h = formatHolder
        when (readSource(h, input, 0)) {
            C.RESULT_FORMAT_READ -> {
                val old = format; format = h.format
                if (old == null || !same(old, h.format!!)) releaseCodec()
                return true
            }
            C.RESULT_BUFFER_READ -> {
                if (input.isEndOfStream) {
                    c.queueInputBuffer(inputIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    inputEnded = true
                } else {
                    if (input.isEncrypted) throw createRendererException(IOException("El vídeo está protegido y no se puede analizar."), format, 6006)
                    input.flip()
                    c.queueInputBuffer(inputIndex, 0, input.data!!.limit(), input.timeUs, 0)
                }
                inputIndex = -1
                return true
            }
            else -> return false
        }
    }

    private fun same(a: Format, b: Format) = a.sampleMimeType == b.sampleMimeType && a.width == b.width && a.height == b.height && a.initializationDataEquals(b)

    private fun drain(): Boolean {
        val c = codec ?: return false
        val o = c.dequeueOutputBuffer(info, 0)
        if (o < 0) return o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED
        val us = info.presentationTimeUs
        // Con 30 imágenes por segundo sobra: de los vídeos a 60 se usa una de cada dos.
        if (info.size > 0 && (lastUs == Long.MIN_VALUE || us - lastUs >= 30_000L)) {
            val img = c.getOutputImage(o)
            if (img != null) {
                sampler.sample(img)
                img.close()
                onFrame(sampler.out, sampler.width, sampler.height, (us - offsetUs) / 1000)
                lastUs = us
            }
        }
        if (info.size > 0) clockUs = maxOf(clockUs, us)
        c.releaseOutputBuffer(o, false)
        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) ended = true
        return true
    }

    private fun open(f: Format): MediaCodec {
        val mime = f.sampleMimeType!!
        val mf = MediaFormatUtil.createMediaFormatFromFormat(f)
        mf.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
        if (f.maxInputSize <= 0) mf.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, maxOf(1 shl 20, f.width * f.height * 3 / 4))
        fun start(make: () -> MediaCodec): MediaCodec {
            val c = make()
            try { c.configure(mf, null, null, 0); c.start(); return c } catch (e: Exception) { c.release(); throw e }
        }
        return try {
            start { MediaCodec.createDecoderByType(mime) }
        } catch (first: Exception) {
            // El visor puede estar ocupando el descodificador del chip: se prueba con los demás, incluidos los de software.
            for (i in MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos) {
                if (i.isEncoder || i.supportedTypes.none { it.equals(mime, true) }) continue
                try { return start { MediaCodec.createByCodecName(i.name) } } catch (_: Exception) { }
            }
            throw createRendererException(IOException("Este móvil no puede descodificar el vídeo a la vez que lo reproduce.", first), f, 4001)
        }
    }

    private fun releaseCodec() {
        val c = codec
        codec = null; inputIndex = -1
        if (c != null) { try { c.stop() } catch (_: Exception) { }; c.release() }
    }
}
