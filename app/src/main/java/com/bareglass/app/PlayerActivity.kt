package com.bareglass.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.net.Uri
import android.opengl.GLSurfaceView
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import com.bareglass.app.haptics.AudioMeter
import com.bareglass.app.haptics.Haptics
import com.bareglass.app.haptics.MeteredRenderersFactory

/** Visor: reproduce un archivo del móvil o un enlace de internet en VR (Cardboard), rojo/cian o 2D. */
class PlayerActivity : Activity() {
    private companion object { const val CAM_REQUEST = 92 }

    private lateinit var glView: GLSurfaceView
    private lateinit var renderer: StereoRenderer
    private lateinit var player: ExoPlayer
    private lateinit var source: VideoSource
    private lateinit var haptics: PlayerHaptics
    private lateinit var overlay: FrameLayout
    private lateinit var logView: LogOverlay
    private lateinit var settingsPanel: ScrollView
    private lateinit var tvTitle: TextView
    private lateinit var tvPos: TextView
    private lateinit var tvDur: TextView
    private lateinit var seek: SeekBar
    private lateinit var btnPlay: Button
    private lateinit var btnMode: Button
    private lateinit var btnFormat: Button
    private lateinit var btnSwap: Button
    private lateinit var btnLens: Button
    private lateinit var btnCurve: Button
    private lateinit var lblSep: TextView
    private lateinit var lblZoom: TextView
    private lateinit var lblHeight: TextView

    private val handler = Handler(Looper.getMainLooper())
    private var uriString = ""
    private var triedHls = false
    private var name = "video"
    private var vw = 0
    private var vh = 0
    private var layoutPref = Layout.AUTO
    private var live = false
    private var seeking = false
    private var overlayVisible = true
    private val modeNames = arrayOf("VR · Cardboard", "Rojo / cian", "2D", "Passthrough AR")
    private val lensNames = arrayOf("apagada", "suave", "normal", "fuerte")

    /** Tipo de vídeo elegido en Inicio: decide el modo y los ajustes con los que se abre. */
    private var kind = VideoKind.VR
    private val ideal get() = ViewProfile.ideal(kind)
    private val prefs by lazy { ViewProfile.prefs(this, kind) }
    private var tracker: HeadTracker? = null

    // ---- Passthrough AR
    private val camera by lazy { PassthroughCamera(this) }
    private var camTexture: android.graphics.SurfaceTexture? = null
    private var camAsked = false
    private lateinit var arBox: LinearLayout
    private val bars = HashMap<String, SeekBar>()
    private lateinit var btnKey: Button
    private lateinit var btnFlip: Button

    private fun refreshArButtons() {
        if (::btnKey.isInitialized) btnKey.text = "Quitar el fondo del vídeo: " + keyNames[renderer.keyMode.coerceIn(0, keyNames.size - 1)]
        if (::btnFlip.isInitialized) btnFlip.text = "Girar la cámara 180°: " + (if (renderer.camFlip) "sí" else "no")
    }
    private var camSensor = -1

    // ---- inmersión (todo opcional; apagado no cambia nada)
    private enum class Ctl { PLAY_PAUSE, PLAY, PAUSE, FWD, BACK, STRONGER, SOFTER, RECENTER }
    private var meter: AudioMeter? = null
    private val gestures = HeadGestures()
    private val angles = FloatArray(2)
    private val gestureSink: (Long, FloatArray) -> Unit = { t, m ->
        HeadGestures.angles(m, angles)
        when (gestures.feed(t, angles[0], angles[1])) {
            HeadGestures.Event.NOD_TWICE -> control(Ctl.PLAY_PAUSE, "Cabeza")
            HeadGestures.Event.TILT_RIGHT -> control(Ctl.STRONGER, "Cabeza")
            HeadGestures.Event.TILT_LEFT -> control(Ctl.SOFTER, "Cabeza")
            null -> {}
        }
    }
    private val voice by lazy { VoiceControl(this) { c -> control(when (c) {
        VoiceCmd.PAUSE -> Ctl.PAUSE; VoiceCmd.PLAY -> Ctl.PLAY; VoiceCmd.STRONGER -> Ctl.STRONGER; VoiceCmd.SOFTER -> Ctl.SOFTER
        VoiceCmd.FORWARD -> Ctl.FWD; VoiceCmd.BACK -> Ctl.BACK; VoiceCmd.RECENTER -> Ctl.RECENTER
    }, "Voz") } }
    private val spatial = SpatialAudio()
    private var spatialOn = false
    private val spatialTick = object : Runnable {
        override fun run() { spatial.update(renderer.headYaw); handler.postDelayed(this, 33L) }
    }
    private var session: MediaSession? = null
    private var resumed = false
    private var refreshImmersion: (() -> Unit)? = null
    private val onImmersion: () -> Unit = { applyImmersion() }

    private val ticker = object : Runnable {
        override fun run() {
            val d = player.duration
            val p = player.currentPosition
            if (d > 0 && seek.max != d.toInt()) seek.max = d.toInt()
            if (!seeking) seek.progress = p.toInt()
            tvPos.text = Ui.fmtTime(p)
            tvDur.text = Ui.fmtTime(d)
            btnPlay.text = if (player.isPlaying) "⏸" else "▶"
            renderer.playing = player.isPlaying
            renderer.posMs = p
            renderer.durMs = if (d > 0) d else 0L
            // Girar el móvil 180° (de un apaisado al otro) no reinicia la pantalla: la cámara se endereza aquí.
            if (camSensor >= 0) renderer.displayRotation = displayDegrees()
            handler.postDelayed(this, 300)
        }
    }
    private val autoHide = Runnable { if (player.isPlaying) showOverlay(false) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri: Uri = intent.data ?: run {
            finish()
            return
        }
        uriString = uri.toString()
        kind = if (intent.hasExtra("kind")) VideoKind.of(intent.getIntExtra("kind", VideoKind.VR.ordinal)) else VideoKind.VR
        name = intent.getStringExtra("name") ?: displayName(uri)
        live = intent.getBooleanExtra("live", false)
        if (!live) Library.touch(this, uriString, name)

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= 28) {
            val lp = window.attributes
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            window.attributes = lp
        }

        renderer = StereoRenderer(
            onSurfaceReady = { s: Surface -> runOnUiThread { if (!isFinishing) player.setVideoSurface(s) } },
            requestRender = { glView.requestRender() }
        )
        // El tipo de vídeo fija el modo; el resto sale del perfil de ese tipo (sus ideales + lo que hayas ajustado).
        renderer.viewMode = ideal.mode
        loadProfile()
        renderer.onCameraTexture = { st -> runOnUiThread { camTexture = st; updateCamera() } }
        val ht = HeadTracker(this)
        tracker = ht
        renderer.headTracker = if (ht.available) ht else null
        renderer.onGaze = { id, frac -> runOnUiThread { handleGaze(id, frac) } }
        layoutPref = Layout.values()[prefs.getInt("layout", 0).coerceIn(0, Layout.values().size - 1)]
        if (live) {
            // Enlace de internet: el usuario elige el formato (2D por defecto: se muestra igual en los dos ojos).
            layoutPref = Layout.values()[intent.getIntExtra("layout", Layout.MONO.ordinal).coerceIn(0, Layout.values().size - 1)]
        } else if (intent.hasExtra("layout")) {
            layoutPref = Layout.values()[intent.getIntExtra("layout", Layout.AUTO.ordinal).coerceIn(0, Layout.values().size - 1)]
        }

        source = VideoSource(uri, live && intent.getBooleanExtra("hls", false), intent.getStringExtra("referer"), name)
        Haptics.init(this); Immersion.init(this)
        renderer.room = Immersion.room
        val pb = ExoPlayer.Builder(this)
        // Con la vibración activada, el sonido pasa por un medidor (sin cambiarlo) para «Vibración con el sonido».
        if (Haptics.enabled || Immersion.audioMix > 0) AudioMeter().also { meter = it; pb.setRenderersFactory(MeteredRenderersFactory(this, it)) }
        player = pb
            .setMediaSourceFactory(source.factory(this))
            .setAudioAttributes(AudioAttributes.DEFAULT, true)
            .setHandleAudioBecomingNoisy(true)
            .build()
        player.setWakeMode(if (source.online) C.WAKE_MODE_NETWORK else C.WAKE_MODE_LOCAL)
        haptics = PlayerHaptics(this, player, { source }, { effectiveLayout() }) { state -> renderer.hapticState = state; glView.requestRender() }
        haptics.meter = meter
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                renderer.playing = isPlaying
                updateSession()
            }

            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                if (spatialOn) { spatialOn = false; updateSpatial() }
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                vw = videoSize.width
                vh = videoSize.height
                applyLayout()
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) {
                    Library.setPosition(this@PlayerActivity, uriString, 0L)
                    showOverlay(true)
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                val container = error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
                    error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED
                if (container && !triedHls && uriString.startsWith("http")) {
                    // Algunos enlaces acaban en .mp4 pero en realidad son listas HLS: reintentamos como HLS.
                    triedHls = true
                    source = VideoSource(uri, true, source.referer, name)
                    player.setMediaItem(source.item())
                    player.prepare()
                    player.playWhenReady = true
                    return
                }
                showOverlay(true)
                showError(error)
            }
        })

        buildUi()
        applyMode()

        val saved = Library.find(this, uriString)?.positionMs ?: 0L
        player.setMediaItem(source.item())
        if (saved > 3000L) player.seekTo(saved)
        player.prepare()
        player.playWhenReady = true

        if (StereoRenderer.stereo(renderer.viewMode) && !ht.available) {
            Toast.makeText(this, "Tu móvil no tiene giroscopio: el modo VR no podrá seguir tu cabeza.", Toast.LENGTH_LONG).show()
        }
        AppLog.info("Vídeo", "Abierto como «${kind.label}» con sus ajustes (modo ${modeNames[renderer.viewMode]}).")
    }

    private fun errorHint(e: PlaybackException): String = when (e.errorCode) {
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ->
            "El enlace no devuelve un video que el reproductor entienda (a veces es una página, una lista .m3u8 o un video protegido). Prueba con el enlace directo del archivo (.mp4, .webm, .m3u8)."
        PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
        PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED ->
            "La lista de reproducción (.m3u8 / .mpd) no se pudo leer. Puede estar protegida o caducada."
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ->
            "El servidor rechazó la petición (enlace caducado, protegido o que exige iniciar sesión)."
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ->
            "No se pudo conectar. Revisa tu internet y que el enlace siga activo."
        PlaybackException.ERROR_CODE_DECODING_FAILED,
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ->
            "Tu móvil no puede decodificar este video (formato o resolución demasiado exigentes)."
        else -> "Prueba con otro enlace o con el archivo guardado en tu móvil."
    }

    private fun showError(e: PlaybackException) {
        var root: Throwable? = e.cause
        while (root?.cause != null) root = root.cause
        val detail = "Código: " + e.errorCodeName + " (" + e.errorCode + ")\n" +
            "Detalle: " + (root?.javaClass?.simpleName ?: "-") + ": " + (root?.message ?: e.message ?: "-") + "\n" +
            "Enlace: " + uriString.take(300) + "\n" +
            "Modo: " + (if (intent.getBooleanExtra("hls", false)) "HLS" else "directo") + (if (triedHls) " (reintentado como HLS)" else "") + "\n" +
            "Móvil: " + Build.MANUFACTURER + " " + Build.MODEL + " · Android " + Build.VERSION.RELEASE + " · BareGlass " + BuildConfig.VERSION_NAME
        if (isFinishing) return
        if (uriString.startsWith("http") && !errorProbing) {
            errorProbing = true
            Toast.makeText(this, "Analizando el enlace…", Toast.LENGTH_SHORT).show()
            val u = uriString
            val ref = intent.getStringExtra("referer")
            Api.async({ LinkResolver.probe(u, ref) }) { r ->
                errorProbing = false
                showErrorDialog(e, detail + "\n" + r.getOrDefault("Respuesta: no disponible"))
            }
        } else {
            showErrorDialog(e, detail)
        }
    }

    private var errorProbing = false

    private fun showErrorDialog(e: PlaybackException, detail: String) {
        if (isFinishing) return
        AlertDialog.Builder(this)
            .setTitle("No se pudo reproducir")
            .setMessage(errorHint(e) + "\n\n" + detail)
            .setPositiveButton("Cerrar", null)
            .setNeutralButton("Compartir informe") { _, _ ->
                val i = Intent(Intent.ACTION_SEND)
                i.type = "text/plain"
                i.putExtra(Intent.EXTRA_TEXT, "=== Informe BareGlass ===\n" + detail)
                startActivity(Intent.createChooser(i, "Enviar informe"))
            }
            .show()
    }

    /** Un control del panel VR se activó mirándolo fijamente. */
    private fun handleGaze(id: Int, frac: Float) {
        when (id) {
            GazePanel.BACK -> player.seekTo(maxOf(0L, player.currentPosition - 10_000L))
            GazePanel.FWD -> {
                val d = player.duration
                val t = player.currentPosition + 10_000L
                player.seekTo(if (d > 0) minOf(t, d - 500L) else t)
            }
            GazePanel.PLAY -> togglePlay()
            GazePanel.CENTER -> renderer.recenterRequested = true
            GazePanel.EXIT -> finish()
            GazePanel.HAPTIC -> haptics.toggle()
            GazePanel.SEEK -> {
                val d = player.duration
                if (d > 0) player.seekTo((d * frac).toLong())
            }
        }
    }

    private fun displayName(uri: Uri): String {
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val n = c.getString(0)
                    if (n != null) return n
                }
            }
        } catch (e: Exception) {
            // sin nombre disponible
        }
        return uri.lastPathSegment ?: "video"
    }

    // ------------------------------------------------------------------ interfaz

    private fun buildUi() {
        val root = FrameLayout(this)
        root.setBackgroundColor(Color.BLACK)

        glView = GLSurfaceView(this)
        glView.setEGLContextClientVersion(2)
        glView.setRenderer(renderer)
        glView.renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
        root.addView(glView, FrameLayout.LayoutParams(-1, -1))

        val gd = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (StereoRenderer.stereo(renderer.viewMode)) togglePlay() else showOverlay(!overlayVisible)
                return true
            }

            override fun onLongPress(e: MotionEvent) {
                showOverlay(true)
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (StereoRenderer.stereo(renderer.viewMode)) return true
                val back = e.x < glView.width / 2f
                player.seekTo(maxOf(0L, player.currentPosition + (if (back) -10_000L else 10_000L)))
                return true
            }
        })
        glView.setOnTouchListener { _, ev ->
            gd.onTouchEvent(ev)
            true
        }

        // Registro en pantalla: debajo de los controles y sin recoger toques.
        logView = LogOverlay(this)
        root.addView(logView, FrameLayout.LayoutParams(-1, -1))
        haptics.onLogToggled = { logView.refresh() }

        overlay = FrameLayout(this)
        root.addView(overlay, FrameLayout.LayoutParams(-1, -1))

        // barra superior
        val top = LinearLayout(this)
        top.orientation = LinearLayout.HORIZONTAL
        top.gravity = Gravity.CENTER_VERTICAL
        top.setBackgroundColor(Color.parseColor("#99000000"))
        top.setPadding(Ui.dp(this, 10), Ui.dp(this, 6), Ui.dp(this, 10), Ui.dp(this, 6))
        top.addView(smallButton("←") { finish() })
        tvTitle = Ui.text(this, name, 15f, Color.WHITE, true)
        tvTitle.maxLines = 1
        tvTitle.ellipsize = android.text.TextUtils.TruncateAt.END
        top.addView(tvTitle, Ui.lp(0, -2, left = Ui.dp(this, 10), right = Ui.dp(this, 10)).also { it.weight = 1f })
        top.addView(smallButton("⚙") { settingsPanel.visibility = if (settingsPanel.visibility == View.VISIBLE) View.GONE else View.VISIBLE })
        overlay.addView(top, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        // barra inferior
        val bottom = LinearLayout(this)
        bottom.orientation = LinearLayout.VERTICAL
        bottom.setBackgroundColor(Color.parseColor("#99000000"))
        bottom.setPadding(Ui.dp(this, 14), Ui.dp(this, 8), Ui.dp(this, 14), Ui.dp(this, 10))

        val seekRow = LinearLayout(this)
        seekRow.orientation = LinearLayout.HORIZONTAL
        seekRow.gravity = Gravity.CENTER_VERTICAL
        tvPos = Ui.text(this, "00:00", 12f, Color.WHITE)
        tvDur = Ui.text(this, "--:--", 12f, Color.WHITE)
        seek = SeekBar(this)
        seek.progressTintList = android.content.res.ColorStateList.valueOf(Ui.ACC)
        seek.thumbTintList = android.content.res.ColorStateList.valueOf(Ui.ACC)
        seek.max = 1000
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) tvPos.text = Ui.fmtTime(progress.toLong())
            }

            override fun onStartTrackingTouch(sb: SeekBar?) {
                seeking = true
                handler.removeCallbacks(autoHide)
            }

            override fun onStopTrackingTouch(sb: SeekBar?) {
                seeking = false
                player.seekTo((sb?.progress ?: 0).toLong())
                scheduleHide()
            }
        })
        seekRow.addView(tvPos)
        seekRow.addView(seek, Ui.lp(0, -2, left = Ui.dp(this, 8), right = Ui.dp(this, 8)).also { it.weight = 1f })
        seekRow.addView(tvDur)
        bottom.addView(seekRow, Ui.lp(-1, -2))

        val ctrl = LinearLayout(this)
        ctrl.orientation = LinearLayout.HORIZONTAL
        ctrl.gravity = Gravity.CENTER
        ctrl.addView(smallButton("⏪ 10") { player.seekTo(maxOf(0L, player.currentPosition - 10_000L)) })
        btnPlay = smallButton("⏸") { togglePlay() }
        ctrl.addView(btnPlay, Ui.lp(Ui.dp(this, 90), -2, left = Ui.dp(this, 16), right = Ui.dp(this, 16)))
        ctrl.addView(smallButton("10 ⏩") { player.seekTo(player.currentPosition + 10_000L) })
        bottom.addView(ctrl, Ui.lp(-1, -2, top = Ui.dp(this, 4)))
        overlay.addView(bottom, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))

        // panel de ajustes
        settingsPanel = ScrollView(this)
        settingsPanel.visibility = View.GONE
        settingsPanel.background = Ui.rounded(this, Color.parseColor("#EE1A0A10"), 16, Ui.LINE)
        val sp = LinearLayout(this)
        sp.orientation = LinearLayout.VERTICAL
        sp.setPadding(Ui.dp(this, 14), Ui.dp(this, 14), Ui.dp(this, 14), Ui.dp(this, 14))
        val gap = Ui.dp(this, 8)

        // Cambiar de modo aquí vale para este vídeo; la próxima vez se abre con el modo de su tipo.
        btnMode = Ui.button(this, "", false) {
            renderer.viewMode = (renderer.viewMode + 1) % modeNames.size
            applyMode()
        }
        btnFormat = Ui.button(this, "", false) {
            val all = Layout.values()
            layoutPref = all[(layoutPref.ordinal + 1) % all.size]
            prefs.edit().putInt("layout", layoutPref.ordinal).apply()
            applyLayout()
        }
        btnSwap = Ui.button(this, "", false) {
            renderer.swapEyes = !renderer.swapEyes
            prefs.edit().putBoolean("swap", renderer.swapEyes).apply()
            refreshTexts()
            glView.requestRender()
        }
        btnLens = Ui.button(this, "", false) {
            renderer.lensLevel = (renderer.lensLevel + 1) % lensNames.size
            prefs.edit().putInt("lens", renderer.lensLevel).apply()
            refreshTexts()
            glView.requestRender()
        }
        btnCurve = Ui.button(this, "", false) {
            renderer.curved = !renderer.curved
            prefs.edit().putBoolean("curve", renderer.curved).apply()
            refreshTexts()
            glView.requestRender()
        }
        sp.addView(btnMode, Ui.lp(-1, -2, bottom = gap))
        sp.addView(btnFormat, Ui.lp(-1, -2, bottom = gap))
        sp.addView(btnSwap, Ui.lp(-1, -2, bottom = gap))
        sp.addView(btnLens, Ui.lp(-1, -2, bottom = gap))
        sp.addView(btnCurve, Ui.lp(-1, -2, bottom = gap))

        lblSep = Ui.text(this, "", 13f, Ui.MUT)
        sp.addView(lblSep)
        val sepBar = SeekBar(this)
        sepBar.max = 200
        sepBar.progress = ((renderer.separation / 0.0025f) + 100f).toInt().coerceIn(0, 200)
        sepBar.progressTintList = android.content.res.ColorStateList.valueOf(Ui.ACC)
        sepBar.thumbTintList = android.content.res.ColorStateList.valueOf(Ui.ACC)
        bars["sep"] = sepBar
        sepBar.setOnSeekBarChangeListener(simpleSeek { p ->
            renderer.separation = (p - 100) * 0.0025f
            prefs.edit().putFloat("sep2", renderer.separation).apply()
            refreshTexts()
            glView.requestRender()
        })
        sp.addView(sepBar, Ui.lp(-1, -2, bottom = gap))

        lblZoom = Ui.text(this, "", 13f, Ui.MUT)
        sp.addView(lblZoom)
        val zoomBar = SeekBar(this)
        zoomBar.max = 200
        zoomBar.progress = ((renderer.zoom - 0.5f) * 100f).toInt().coerceIn(0, 200)
        zoomBar.progressTintList = android.content.res.ColorStateList.valueOf(Ui.ACC)
        zoomBar.thumbTintList = android.content.res.ColorStateList.valueOf(Ui.ACC)
        bars["zoom"] = zoomBar
        zoomBar.setOnSeekBarChangeListener(simpleSeek { p ->
            renderer.zoom = 0.5f + p / 100f
            prefs.edit().putFloat("zoom", renderer.zoom).apply()
            refreshTexts()
            glView.requestRender()
        })
        sp.addView(zoomBar, Ui.lp(-1, -2, bottom = gap))

        lblHeight = Ui.text(this, "", 13f, Ui.MUT)
        sp.addView(lblHeight)
        val heightBar = SeekBar(this)
        heightBar.max = 120
        heightBar.progress = ((renderer.heightScale - 1f) * 100f).toInt().coerceIn(0, 120)
        heightBar.progressTintList = android.content.res.ColorStateList.valueOf(Ui.ACC)
        heightBar.thumbTintList = android.content.res.ColorStateList.valueOf(Ui.ACC)
        bars["height"] = heightBar
        heightBar.setOnSeekBarChangeListener(simpleSeek { p ->
            renderer.heightScale = 1f + p / 100f
            prefs.edit().putFloat("hscale", renderer.heightScale).apply()
            refreshTexts()
            glView.requestRender()
        })
        sp.addView(heightBar, Ui.lp(-1, -2, bottom = gap))

        // Solo en Passthrough AR: cómo se mezcla la pantalla con tu habitación.
        arBox = LinearLayout(this)
        arBox.orientation = LinearLayout.VERTICAL
        arBox.addView(Ui.text(this, "🪟 Passthrough AR", 14f, Ui.GOLD, true), Ui.lp(-1, -2, top = gap, bottom = Ui.dp(this, 4)))
        // Fondo del vídeo (croma verde o gris) → tu habitación. Se hace en la GPU en cada fotograma, sin preparar nada.
        btnKey = Ui.button(this, "", false) {
            renderer.keyMode = (renderer.keyMode + 1) % keyNames.size
            prefs.edit().putInt("keymode", renderer.keyMode).apply()
            refreshArButtons()
        }
        arBox.addView(btnKey, Ui.lp(-1, -2, bottom = gap))
        arSlider("keytol", "Cuánto fondo se quita", 5, 60, { renderer.keyTol }, { renderer.keyTol = it }, "")
        arSlider("keysoft", "Suavidad del borde", 1, 30, { renderer.keySoft }, { renderer.keySoft = it }, "")
        arSlider("keyspill", "Quitar el reflejo verde de la piel", 0, 100, { renderer.keySpill }, { renderer.keySpill = it }, "%")
        arSlider("opacity", "Opacidad de la pantalla", 20, 100, { renderer.screenOpacity }, { renderer.screenOpacity = it }, "%")
        arSlider("world", "Tamaño de la habitación (100 % = escala real)", 60, 160, { renderer.worldScale }, { renderer.worldScale = it }, "%")
        arSlider("gain", "Brillo de la cámara", 50, 160, { renderer.camGain }, { renderer.camGain = it }, "%")
        btnFlip = Ui.button(this, "", false) {
            renderer.camFlip = !renderer.camFlip
            prefs.edit().putBoolean("camflip", renderer.camFlip).apply()
            refreshArButtons()
        }
        arBox.addView(btnFlip, Ui.lp(-1, -2, bottom = gap))
        refreshArButtons()
        arBox.addView(Ui.text(this, "«Automático» mira el color de los bordes del vídeo: si es verde (o azul) lo quita como un croma; si es gris liso, quita ese gris. Si se come parte de la persona, baja «Cuánto fondo se quita»; si queda fondo, súbelo. Si tu habitación se ve más grande o más pequeña de lo que es, ajusta el tamaño hasta que tu mano parezca de su tamaño real.", 12f, Ui.MUT), Ui.lp(-1, -2, bottom = gap))
        sp.addView(arBox, Ui.lp(-1, -2))

        sp.addView(Ui.button(this, "↺ Ajustes ideales para «${kind.label}»", false) { resetProfile() }, Ui.lp(-1, -2, top = gap, bottom = gap))

        haptics.buildSettings(sp)

        val hint = Ui.text(
            this,
            "Los ajustes que cambies aquí se guardan para los vídeos «${kind.label}». Mando, gestos, voz y sala oscura están en Inicio → ⚙ Ajustes generales.\n" +
            "En modo VR baja la vista (mirando hacia abajo, hacia donde sea) y aparece el botón «Menú»; mantén la mirada fija para abrirlo. " +
                "Con el menú abierto verás un punto para apuntar; lo mismo para cada control (se rellena una barrita). Se cierra solo a los 5 s o con ✕. " +
                "Tocar la pantalla (o el botón del visor) pausa o reanuda. Mantén pulsado para ver este menú.",
            12f, Ui.MUT
        )
        sp.addView(hint, Ui.lp(-1, -2, top = gap))
        settingsPanel.addView(sp)
        val spLp = FrameLayout.LayoutParams(Ui.dp(this, 300), -2, Gravity.END or Gravity.CENTER_VERTICAL)
        spLp.setMargins(0, Ui.dp(this, 70), Ui.dp(this, 12), Ui.dp(this, 90))
        overlay.addView(settingsPanel, spLp)

        setContentView(root)
        refreshTexts()
    }

    private fun smallButton(label: String, onClick: () -> Unit): Button {
        val b = Ui.button(this, label, false, onClick)
        b.minWidth = Ui.dp(this, 48)
        b.minimumWidth = Ui.dp(this, 48)
        b.minHeight = Ui.dp(this, 40)
        b.minimumHeight = Ui.dp(this, 40)
        return b
    }

    private fun simpleSeek(onChange: (Int) -> Unit): SeekBar.OnSeekBarChangeListener =
        object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) onChange(progress)
            }

            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        }

    private fun effectiveLayout(): Layout =
        if (layoutPref == Layout.AUTO) StereoDetect.detect(name, vw, vh) else layoutPref

    private fun applyLayout() {
        renderer.videoWidth = vw
        renderer.videoHeight = vh
        renderer.layout = effectiveLayout()
        haptics.layoutChanged()
        refreshTexts()
        glView.requestRender()
    }

    @Suppress("DEPRECATION")
    private fun applyMode() {
        val vr = StereoRenderer.stereo(renderer.viewMode)
        if (::arBox.isInitialized) arBox.visibility = if (renderer.viewMode == StereoRenderer.MODE_AR) View.VISIBLE else View.GONE
        if (::logView.isInitialized) logView.split = vr
        requestedOrientation = if (vr)
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        val tracked = vr && renderer.headTracker != null
        glView.renderMode = if (tracked) GLSurfaceView.RENDERMODE_CONTINUOUSLY else GLSurfaceView.RENDERMODE_WHEN_DIRTY
        if (tracked) {
            renderer.recenterRequested = true
            tracker?.start()
        } else {
            tracker?.stop()
        }
        refreshTexts()
        glView.requestRender()
        showOverlay(!vr)
        applyImmersion()
        updateCamera()
    }

    private fun refreshTexts() {
        btnMode.text = "Modo: " + modeNames[renderer.viewMode.coerceIn(0, modeNames.size - 1)]
        val eff = effectiveLayout()
        btnFormat.text = if (layoutPref == Layout.AUTO) "Formato: Auto (" + eff.label + ")" else "Formato: " + layoutPref.label
        btnSwap.text = "Intercambiar ojos: " + (if (renderer.swapEyes) "sí" else "no")
        btnCurve.text = "Pantalla VR: " + (if (renderer.curved) "curva (cóncava)" else "plana")
        btnLens.text = "Corrección de lente: " + lensNames[renderer.lensLevel.coerceIn(0, lensNames.size - 1)]
        lblSep.text = "Convergencia (negativo = imágenes más juntas): " + String.format("%+.0f", renderer.separation * 100f)
        lblHeight.text = "Altura de la pantalla (VR): " + String.format("%.0f%%", renderer.heightScale * 100f) + " · más alto = más imagen arriba y abajo (se estira)"
        lblZoom.text = "Zoom: " + String.format("%.0f%%", renderer.zoom * 100f)
    }

    private fun togglePlay() {
        // playWhenReady y no isPlaying: mientras carga, isPlaying es false y un toque debe pausar, no «reanudar».
        if (player.playWhenReady) player.pause() else player.play()
    }

    private fun showOverlay(show: Boolean) {
        overlayVisible = show
        overlay.visibility = if (show) View.VISIBLE else View.GONE
        handler.removeCallbacks(autoHide)
        if (show) scheduleHide() else settingsPanel.visibility = View.GONE
    }

    private fun scheduleHide() {
        handler.removeCallbacks(autoHide)
        handler.postDelayed(autoHide, 4500L)
    }

    @Suppress("DEPRECATION")
    private fun hideSystemUi() {
        window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            or View.SYSTEM_UI_FLAG_FULLSCREEN
            or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY)
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode == RESULT_OK) data?.data?.let { haptics.onFile(requestCode, it) }
    }

    // ------------------------------------------------------------------ perfil y Passthrough AR

    /** Pone en la pantalla los ajustes del perfil de este tipo de vídeo (o sus ideales si no has tocado nada). */
    private fun loadProfile() {
        val i = ideal
        renderer.swapEyes = prefs.getBoolean("swap", false)
        renderer.separation = prefs.getFloat("sep2", i.separation)
        renderer.zoom = prefs.getFloat("zoom", i.zoom)
        renderer.lensLevel = prefs.getInt("lens", i.lens)
        renderer.curved = prefs.getBoolean("curve", i.curved)
        renderer.heightScale = prefs.getFloat("hscale", i.heightScale)
        renderer.screenOpacity = prefs.getFloat("opacity", i.opacity)
        renderer.worldScale = prefs.getFloat("world", i.worldScale)
        renderer.camGain = prefs.getFloat("gain", i.camGain)
        renderer.camFlip = prefs.getBoolean("camflip", false)
        renderer.keyMode = prefs.getInt("keymode", 1)
        renderer.keyTol = prefs.getFloat("keytol", 0.18f)
        renderer.keySoft = prefs.getFloat("keysoft", 0.08f)
        renderer.keySpill = prefs.getFloat("keyspill", 0.6f)
        layoutPref = Layout.values()[prefs.getInt("layout", 0).coerceIn(0, Layout.values().size - 1)]
    }

    @Suppress("DEPRECATION")
    private fun displayDegrees() = when (windowManager.defaultDisplay.rotation) { Surface.ROTATION_90 -> 90; Surface.ROTATION_180 -> 180; Surface.ROTATION_270 -> 270; else -> 0 }

    private val keyNames = arrayOf("no", "automático", "verde", "gris")

    private fun resetProfile() {
        val keepLayout = layoutPref
        ViewProfile.reset(this, kind)
        loadProfile()
        layoutPref = keepLayout
        renderer.viewMode = ideal.mode
        bars["sep"]?.progress = ((renderer.separation / 0.0025f) + 100f).toInt().coerceIn(0, 200)
        bars["zoom"]?.progress = ((renderer.zoom - 0.5f) * 100f).toInt().coerceIn(0, 200)
        bars["height"]?.progress = ((renderer.heightScale - 1f) * 100f).toInt().coerceIn(0, 120)
        bars["opacity"]?.progress = (renderer.screenOpacity * 100f).toInt() - 20
        bars["world"]?.progress = (renderer.worldScale * 100f).toInt() - 60
        bars["gain"]?.progress = (renderer.camGain * 100f).toInt() - 50
        bars["keytol"]?.progress = (renderer.keyTol * 100f).toInt() - 5
        bars["keysoft"]?.progress = (renderer.keySoft * 100f).toInt() - 1
        bars["keyspill"]?.progress = (renderer.keySpill * 100f).toInt()
        refreshArButtons()
        applyMode()
        applyLayout()
        Toast.makeText(this, "Ajustes ideales para «${kind.label}»", Toast.LENGTH_SHORT).show()
    }

    private fun arSlider(key: String, title: String, min: Int, max: Int, get: () -> Float, set: (Float) -> Unit, unit: String) {
        val lbl = Ui.text(this, "", 13f, Ui.MUT)
        fun show() { lbl.text = "$title: ${(get() * 100f).toInt()} $unit" }
        show()
        arBox.addView(lbl)
        val bar = SeekBar(this)
        bar.max = max - min
        bar.progress = ((get() * 100f).toInt() - min).coerceIn(0, max - min)
        bar.progressTintList = android.content.res.ColorStateList.valueOf(Ui.ACC)
        bar.thumbTintList = android.content.res.ColorStateList.valueOf(Ui.ACC)
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, user: Boolean) {
                set((p + min) / 100f); show()
                if (user) prefs.edit().putFloat(key, get()).apply()
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
        bars[key] = bar
        arBox.addView(bar, Ui.lp(-1, -2, bottom = Ui.dp(this, 8)))
    }

    /** Enciende la cámara solo en Passthrough AR con la pantalla delante; si no, la apaga. */
    private fun updateCamera() {
        if (!::renderer.isInitialized) return
        val want = resumed && renderer.viewMode == StereoRenderer.MODE_AR
        val st = camTexture
        if (!want || st == null) { if (camera.open || !want) camera.stop(); return }
        if (checkSelfPermission(android.Manifest.permission.CAMERA) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            if (!camAsked) { camAsked = true; requestPermissions(arrayOf(android.Manifest.permission.CAMERA), CAM_REQUEST) }
            return
        }
        if (renderer.headTracker == null) AppLog.warn("AR", "Sin giroscopio la pantalla no se queda quieta en la habitación.")
        camera.start(st, onInfo = { info ->
            renderer.camTanX = info.tanX; renderer.camTanY = info.tanY
            camSensor = info.sensorOrientation
            renderer.displayRotation = displayDegrees()
            AppLog.ok("AR", "Cámara lista: ${info.size.width}×${info.size.height} a ${info.fps} fps, campo de visión ${Math.toDegrees(2 * Math.atan(info.tanX.toDouble())).toInt()}°" +
                (if (info.zoom < 1f) " (gran angular ${"%.1f".format(info.zoom)}×)." else "."))
        }, onError = { msg -> runOnUiThread { AppLog.error("AR", msg); Toast.makeText(this, msg, Toast.LENGTH_LONG).show() } })
    }

    // ------------------------------------------------------------------ inmersión

    /** Enciende o apaga cada opción de inmersión según los ajustes, el modo y si la pantalla está delante. */
    private fun applyImmersion() {
        if (!::glView.isInitialized) return
        val vr = StereoRenderer.stereo(renderer.viewMode) && renderer.headTracker != null
        renderer.room = Immersion.room
        val wantGestures = resumed && Immersion.headGestures && vr
        tracker?.onSample = if (wantGestures) gestureSink else null
        if (!wantGestures) gestures.reset()
        updateSession()
        if (resumed && Immersion.voice && ImmersionUi.micGranted(this)) voice.start() else voice.stop()
        updateSpatial()
        refreshImmersion?.invoke()
    }

    private fun updateSpatial() {
        val want = resumed && Immersion.spatial && StereoRenderer.stereo(renderer.viewMode) && renderer.headTracker != null
        if (want == spatialOn) return
        if (want) {
            if (!spatial.supported) { AppLog.warn("Sonido", "El sonido que gira con la cabeza necesita Android 9 o más."); return }
            if (!spatial.attach(player.audioSessionId)) return
            spatialOn = true
            handler.removeCallbacks(spatialTick); handler.post(spatialTick)
            AppLog.info("Sonido", "El sonido sale de la pantalla: al girar la cabeza se oye más por el lado donde queda.")
        } else {
            spatialOn = false
            handler.removeCallbacks(spatialTick)
            spatial.release()
        }
    }

    /** Sesión multimedia: recibe los botones de auriculares y mandos Bluetooth aunque no vayan como teclado. */
    private fun updateSession() {
        if (!::player.isInitialized) return
        if (!Immersion.remote || isFinishing) { session?.release(); session = null; return }
        val s = session ?: MediaSession(this, "BareGlass").also { ms ->
            ms.setCallback(object : MediaSession.Callback() {
                override fun onPlay() = control(Ctl.PLAY, "Mando")
                override fun onPause() = control(Ctl.PAUSE, "Mando")
                override fun onStop() = control(Ctl.PAUSE, "Mando")
                override fun onSkipToNext() = control(Ctl.FWD, "Mando")
                override fun onSkipToPrevious() = control(Ctl.BACK, "Mando")
                override fun onFastForward() = control(Ctl.FWD, "Mando")
                override fun onRewind() = control(Ctl.BACK, "Mando")
            })
            session = ms
            AppLog.info("Control", "Mando activado: Play/Pausa, ←/→ 10 s, ↑/↓ intensidad.")
        }
        s.setPlaybackState(PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_STOP or
                PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_FAST_FORWARD or PlaybackState.ACTION_REWIND)
            .setState(if (player.playWhenReady) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, player.currentPosition, 1f)
            .build())
        if (!s.isActive) s.isActive = true
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val c = keyControl(event.keyCode) ?: return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_DOWN) {
            val again = c == Ctl.STRONGER || c == Ctl.SOFTER
            if (event.repeatCount == 0 || (again && event.repeatCount % 4 == 0)) control(c, "Mando")
        }
        return true
    }

    private fun keyControl(code: Int): Ctl? {
        if (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN) {
            return if (Immersion.volumeKeys) (if (code == KeyEvent.KEYCODE_VOLUME_UP) Ctl.STRONGER else Ctl.SOFTER) else null
        }
        if (!Immersion.remote) return null
        return when (code) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_BUTTON_A -> Ctl.PLAY_PAUSE
            KeyEvent.KEYCODE_MEDIA_PLAY -> Ctl.PLAY
            KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_STOP -> Ctl.PAUSE
            KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_BUTTON_R1 -> Ctl.FWD
            KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_BUTTON_L1 -> Ctl.BACK
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_BUTTON_Y -> Ctl.STRONGER
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_BUTTON_X -> Ctl.SOFTER
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_BUTTON_SELECT, KeyEvent.KEYCODE_BUTTON_START -> Ctl.RECENTER
            else -> null
        }
    }

    /** Una orden del mando, la cabeza o la voz. Se ve un aviso grande (también con las gafas puestas). */
    private fun control(c: Ctl, from: String) {
        if (isFinishing || !::player.isInitialized) return
        val msg = when (c) {
            Ctl.PLAY_PAUSE -> { togglePlay(); if (player.playWhenReady) "▶ Sigue" else "⏸ Pausa" }
            Ctl.PLAY -> { player.play(); "▶ Sigue" }
            Ctl.PAUSE -> { player.pause(); "⏸ Pausa" }
            Ctl.FWD -> { seekBy(10_000L); "⏩ +10 s" }
            Ctl.BACK -> { seekBy(-10_000L); "⏪ −10 s" }
            Ctl.STRONGER -> haptics.changeIntensity(10)
            Ctl.SOFTER -> haptics.changeIntensity(-10)
            Ctl.RECENTER -> { renderer.recenterRequested = true; "🎯 Pantalla centrada" }
        }
        logView.flash(msg)
        AppLog.info("Control", "$from: $msg")
        refreshImmersion?.invoke()
    }

    private fun seekBy(ms: Long) {
        val d = player.duration
        val t = (player.currentPosition + ms).coerceAtLeast(0L)
        player.seekTo(if (d > 0) minOf(t, d - 500L) else t)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        if (requestCode == CAM_REQUEST) {
            if (grantResults.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED) updateCamera()
            else {
                Toast.makeText(this, "Sin permiso de la cámara no hay Passthrough AR: se ve en VR.", Toast.LENGTH_LONG).show()
                renderer.viewMode = StereoRenderer.MODE_VR
                applyMode()
            }
            return
        }
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
    }

    // ------------------------------------------------------------------ ciclo de vida

    override fun onResume() {
        super.onResume()
        if (!::glView.isInitialized) return
        resumed = true
        glView.onResume()
        hideSystemUi()
        if (StereoRenderer.stereo(renderer.viewMode) && renderer.headTracker != null) {
            renderer.recenterRequested = true
            tracker?.start()
        }
        handler.post(ticker)
        haptics.onResume()
        Immersion.listen(onImmersion)
        applyImmersion()
        updateCamera()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemUi()
    }

    override fun onPause() {
        resumed = false
        Immersion.unlisten(onImmersion)
        if (::renderer.isInitialized) applyImmersion()
        handler.removeCallbacks(ticker)
        handler.removeCallbacks(autoHide)
        tracker?.stop()
        updateCamera()
        if (::player.isInitialized) {
            Library.setPosition(this, uriString, player.currentPosition)
            // Con la vibración en marcha el video puede seguir (solo sonido) con la pantalla apagada o en otra app.
            if (haptics.keepsPlaying()) player.clearVideoSurface() else player.pause()
        }
        if (::glView.isInitialized) glView.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        camera.release()
        session?.release(); session = null
        spatial.release()
        if (::player.isInitialized) {
            haptics.release()
            Library.setPosition(this, uriString, player.currentPosition)
            player.release()
        }
        if (::renderer.isInitialized) renderer.release()
        super.onDestroy()
    }
}
