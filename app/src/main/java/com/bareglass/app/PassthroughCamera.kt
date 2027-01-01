package com.bareglass.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Range
import android.util.Size
import android.view.Surface
import kotlin.math.abs

/**
 * Cámara trasera para el modo Passthrough AR. Elige el objetivo más gran angular disponible (en los Pixel,
 * el ultra gran angular a través del zoom 0,5×), una resolución con el encuadre completo del sensor y la
 * máxima frecuencia de imagen, sin estabilización (añade retraso y recorta). Avisa del campo de visión para
 * que la imagen se vea a escala real dentro de las gafas.
 */
class PassthroughCamera(private val ctx: Context) {
    /** Lo que la pantalla necesita para dibujar bien la cámara. */
    data class Info(val tanX: Float, val tanY: Float, val sensorOrientation: Int, val size: Size, val fps: Int, val zoom: Float)

    private val mgr = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private var thread: HandlerThread? = null
    private var bg: Handler? = null
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var surface: Surface? = null
    @Volatile private var wanted = false
    /** Se ha pedido abrir la cámara y aún no ha contestado: el hilo debe seguir vivo para poder cerrarla. */
    @Volatile private var opening = false
    @Volatile private var released = false
    val open: Boolean get() = device != null || opening

    fun hasBackCamera(): Boolean = try {
        mgr.cameraIdList.any { mgr.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK }
    } catch (_: Exception) { false }

    /** Abre la cámara y la manda a [st]. Las respuestas llegan en un hilo aparte. */
    @SuppressLint("MissingPermission")
    fun start(st: SurfaceTexture, onInfo: (Info) -> Unit, onError: (String) -> Unit) {
        if (wanted || released) return
        wanted = true
        val choice = try { pick() } catch (e: Exception) { null }
        if (choice == null) { wanted = false; onError("Este móvil no tiene cámara trasera disponible."); return }
        val (id, ch, zoom) = choice
        val size = bestSize(ch)
        st.setDefaultBufferSize(size.width, size.height)
        val s = Surface(st)
        surface = s
        val h = bg ?: Handler(HandlerThread("passthrough").also { it.start(); thread = it }.looper).also { bg = it }
        val fps = bestFps(ch)
        val (tx, ty) = fov(ch, size, zoom)
        try {
            opening = true
            mgr.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(d: CameraDevice) {
                    opening = false
                    // Si ya no se quiere (se salió mientras se abría), se cierra aquí: nunca queda encendida.
                    if (!wanted || surface !== s) { d.close(); if (released) quit(); return }
                    device = d
                    @Suppress("DEPRECATION")
                    d.createCaptureSession(listOf(s), object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(cs: CameraCaptureSession) {
                            if (!wanted) { cs.close(); return }
                            session = cs
                            try {
                                val r = d.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
                                r.addTarget(s)
                                r.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                                r.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
                                r.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
                                r.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_FAST)
                                r.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_FAST)
                                fps?.let { r.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it) }
                                if (Build.VERSION.SDK_INT >= 30 && zoom < 1f) r.set(CaptureRequest.CONTROL_ZOOM_RATIO, zoom)
                                cs.setRepeatingRequest(r.build(), null, h)
                                onInfo(Info(tx, ty, ch.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90, size, fps?.upper ?: 30, zoom))
                            } catch (e: Exception) { onError("La cámara no arranca: " + (e.message ?: e.javaClass.simpleName)) }
                        }
                        override fun onConfigureFailed(cs: CameraCaptureSession) { onError("La cámara no acepta la configuración.") }
                    }, h)
                }
                override fun onDisconnected(d: CameraDevice) { opening = false; d.close(); if (device === d) device = null; if (wanted) onError("Otra app ha tomado la cámara."); if (released) quit() }
                override fun onError(d: CameraDevice, error: Int) { opening = false; d.close(); if (device === d) device = null; if (wanted) onError("Error de la cámara ($error). ¿Está abierta en otra app?"); if (released) quit() }
            }, h)
        } catch (e: SecurityException) {
            opening = false; wanted = false; onError("Falta el permiso de la cámara.")
        } catch (e: Exception) {
            opening = false; wanted = false; onError("No se puede abrir la cámara: " + (e.message ?: e.javaClass.simpleName))
        }
    }

    /** Apaga la cámara. El hilo sigue para poder volver a abrirla (o cerrar una apertura a medias). */
    fun stop() {
        wanted = false
        runCatching { session?.close() }; session = null
        runCatching { device?.close() }; device = null
        runCatching { surface?.release() }; surface = null
    }

    /** Al cerrar el visor: apaga y termina el hilo (si hay una apertura a medias, cuando conteste). */
    fun release() {
        stop()
        released = true
        if (!opening) quit()
    }

    private fun quit() { thread?.quitSafely(); thread = null; bg = null }

    /** La cámara trasera con más campo de visión (contando el zoom < 1× que activa el ultra gran angular). */
    private fun pick(): Triple<String, CameraCharacteristics, Float>? {
        var best: Triple<String, CameraCharacteristics, Float>? = null
        var bestTan = 0f
        for (id in mgr.cameraIdList) {
            val ch = mgr.getCameraCharacteristics(id)
            if (ch.get(CameraCharacteristics.LENS_FACING) != CameraCharacteristics.LENS_FACING_BACK) continue
            val zoom = if (Build.VERSION.SDK_INT >= 30) (ch.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)?.lower ?: 1f).coerceIn(0.3f, 1f) else 1f
            val t = fov(ch, null, zoom).first
            if (t > bestTan) { bestTan = t; best = Triple(id, ch, zoom) }
        }
        return best
    }

    /** Resolución con la misma forma que el sensor (así no se recorta el encuadre), hasta ~1440 px de ancho. */
    private fun bestSize(ch: CameraCharacteristics): Size {
        val map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val sizes = map?.getOutputSizes(SurfaceTexture::class.java)?.toList().orEmpty()
        if (sizes.isEmpty()) return Size(1280, 960)
        val act = ch.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
        val aspect = if (act != null && act.height() > 0) act.width().toFloat() / act.height() else 4f / 3f
        val same = sizes.filter { abs(it.width.toFloat() / it.height - aspect) < 0.05f && it.width <= 1440 }
        return (if (same.isNotEmpty()) same else sizes.filter { it.width <= 1920 }.ifEmpty { sizes })
            .maxByOrNull { it.width * it.height }!!
    }

    /** La frecuencia más alta que la cámara mantiene fija (menos retraso y movimiento más suave). */
    private fun bestFps(ch: CameraCharacteristics): Range<Int>? {
        val ranges = ch.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES) ?: return null
        return ranges.filter { it.upper <= 60 }.maxWithOrNull(compareBy<Range<Int>> { it.upper }.thenBy { it.lower })
    }

    /** Tangente del medio campo de visión (horizontal, vertical) de la imagen que llega, con el zoom aplicado. */
    private fun fov(ch: CameraCharacteristics, size: Size?, zoom: Float): Pair<Float, Float> {
        val phys = ch.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
        val f = ch.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.minOrNull()
        if (phys == null || f == null || f <= 0f) return Pair(0.6f, 0.45f)
        val pix = ch.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
        val act = ch.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
        val fw = if (pix != null && act != null && pix.width > 0) act.width().toFloat() / pix.width else 1f
        val fh = if (pix != null && act != null && pix.height > 0) act.height().toFloat() / pix.height else 1f
        var tx = phys.width * fw / 2f / f / zoom
        var ty = phys.height * fh / 2f / f / zoom
        if (size != null) {
            val sa = size.width.toFloat() / size.height
            val ca = tx / ty
            if (sa > ca) ty = tx / sa else tx = ty * sa
        }
        return Pair(tx, ty)
    }
}
