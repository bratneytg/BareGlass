package com.bareglass.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.bareglass.app.haptics.Action
import com.bareglass.app.haptics.HapticService
import com.bareglass.app.haptics.Haptics
import com.bareglass.app.haptics.ScriptStore
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.DataInputStream
import java.io.InputStream
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs

/** Servidor web de prueba: exige Referer, redirige y acepta peticiones parciales, como los reales. */
class WebServer(private val assets: Context) {
    private val ss = ServerSocket(0)
    val base = "http://127.0.0.1:${ss.localPort}"
    val asked: MutableList<String> = Collections.synchronizedList(ArrayList())
    init { Thread { while (!ss.isClosed) try { val s = ss.accept(); Thread { try { serve(s) } catch (_: Exception) { } }.start() } catch (_: Exception) { } }.start() }
    fun close() = ss.close()

    private fun serve(s: Socket) = s.use {
        val r = s.getInputStream().bufferedReader()
        val path = r.readLine().split(" ")[1].substringBefore('?')
        val h = HashMap<String, String>()
        while (true) { val l = r.readLine(); if (l.isNullOrEmpty()) break; h[l.substringBefore(':').lowercase()] = l.substringAfter(':').trim() }
        val o = s.getOutputStream()
        asked.add(path)
        // /libre/…: el mismo archivo sin exigir Referer (enlace directo normal, como uno guardado).
        if (path.startsWith("/libre/")) { send(o, path.substring(6), h); return@use }
        if (path.startsWith("/go/")) { o.write("HTTP/1.1 302 Found\r\nLocation: $base/${path.substring(4)}\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); return@use }
        if (h["referer"] != "$base/pagina") { o.write("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); return@use }
        send(o, path, h)
    }

    private fun send(o: java.io.OutputStream, path: String, h: Map<String, String>) {
        val d = assets.assets.open(path.substring(1)).use { it.readBytes() }
        val range = Regex("bytes=(\\d+)-(\\d*)").find(h["range"] ?: "")
        val a = range?.groupValues?.get(1)?.toInt() ?: 0
        val b = range?.groupValues?.get(2)?.toIntOrNull()?.coerceAtMost(d.size - 1) ?: (d.size - 1)
        val type = if (path.endsWith("m3u8")) "application/vnd.apple.mpegurl" else if (path.endsWith("ts")) "video/mp2t" else "video/mp4"
        o.write(("HTTP/1.1 " + (if (range != null) "206 Partial Content\r\nContent-Range: bytes $a-$b/${d.size}" else "200 OK") +
            "\r\nContent-Type: $type\r\nAccept-Ranges: bytes\r\nContent-Length: ${b - a + 1}\r\nConnection: close\r\n\r\n").toByteArray())
        o.write(d, a, b - a + 1); o.flush()
    }
}

/** Intiface de mentira en el puerto de siempre, con un aparato de vaivén. */
class FakeIntiface(private val vibrator: Boolean = false) {
    private val ss = ServerSocket(12345)
    val got = CopyOnWriteArrayList<Pair<Long, String>>()
    init { Thread { while (!ss.isClosed) try { val s = ss.accept(); Thread { try { serve(s) } catch (_: Exception) { } }.start() } catch (_: Exception) { } }.start() }
    fun close() = ss.close()
    fun count(type: String, since: Long = 0) = got.count { it.first >= since && type in it.second }
    /** Niveles de vibración enviados (0..1). */
    fun levels(): List<Float> = got.filter { "ScalarCmd" in it.second }.mapNotNull { Regex("\"Scalar\":([0-9.]+)").find(it.second)?.groupValues?.get(1)?.toFloatOrNull() }

    private fun line(i: InputStream): String { val b = StringBuilder(); while (true) { val c = i.read(); if (c == 10 || c < 0) return b.toString().trim(); b.append(c.toChar()) } }
    private fun serve(s: Socket) = s.use {
        val i = DataInputStream(s.getInputStream()); var key = ""
        while (true) { val l = line(i); if (l.isEmpty()) break; if (l.startsWith("Sec-WebSocket-Key")) key = l.substringAfter(':').trim() }
        assertEquals("clave de 16 bytes", 16, android.util.Base64.decode(key, 0).size)
        val acc = android.util.Base64.encodeToString(MessageDigest.getInstance("SHA-1").digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray()), android.util.Base64.NO_WRAP)
        val o = s.getOutputStream()
        o.write("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: $acc\r\n\r\n".toByteArray())
        fun send(m: String) { val d = m.toByteArray(); o.write(0x81); if (d.size < 126) o.write(d.size) else { o.write(126); o.write(d.size shr 8); o.write(d.size and 255) }; o.write(d); o.flush() }
        while (true) {
            val op = i.readUnsignedByte() and 15; var n = i.readUnsignedByte() and 127; if (n == 126) n = i.readUnsignedShort()
            val k = ByteArray(4); i.readFully(k); val d = ByteArray(n); i.readFully(d)
            for (x in d.indices) d[x] = (d[x].toInt() xor k[x and 3].toInt()).toByte()
            if (op == 8) return@use
            val m = String(d); got.add(System.currentTimeMillis() to m)
            if ("RequestServerInfo" in m) send("""[{"ServerInfo":{"Id":1,"ServerName":"x","MessageVersion":3,"MaxPingTime":0}}]""")
            if ("RequestDeviceList" in m) send(if (vibrator)
                """[{"DeviceList":{"Id":2,"Devices":[{"DeviceName":"Vibrador","DeviceIndex":0,"DeviceMessages":{"ScalarCmd":[{"FeatureDescriptor":"","StepCount":20,"ActuatorType":"Vibrate"}],"StopDeviceCmd":{}}}]}}]"""
            else """[{"DeviceList":{"Id":2,"Devices":[{"DeviceName":"Prueba","DeviceIndex":0,"DeviceMessages":{"LinearCmd":[{"FeatureDescriptor":"","StepCount":100,"ActuatorType":"Position"}],"StopDeviceCmd":{}}}]}}]""")
        }
    }
}

@RunWith(AndroidJUnit4::class)
class HapticsDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app = inst.targetContext
    private lateinit var web: WebServer
    private fun ui(f: () -> Unit) = inst.runOnMainSync(f)
    private fun until(what: String, seconds: Int, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000
        while (System.currentTimeMillis() < end) { var r = false; ui { r = ok() }; if (r) return; Thread.sleep(100) }
        var st = ""; ui { val j = Haptics.job; st = "error=${j?.error} frontera=${j?.frontierMs} cubierto=${j?.coveredMs} puntos=${j?.stroke?.size} fin=${j?.finished} enlace=${Haptics.linkText}" }
        fail("No se cumplió: $what · $st · peticiones=${web.asked.takeLast(8)}")
    }

    @Before fun setUp() {
        web = WebServer(inst.context)
        ui { Haptics.init(app); Haptics.enabled = true; Haptics.options = com.bareglass.app.haptics.ScriptOptions(); Haptics.intensity = 100; resetImmersion() }
        ScriptStore.clear(app)
        inst.uiAutomation.executeShellCommand("pm grant ${app.packageName} android.permission.POST_NOTIFICATIONS").close()
    }
    @After fun tearDown() { ui { PrepQueue.init(app); PrepQueue.clear(); resetImmersion(); Haptics.intensity = 100; Haptics.close(); Haptics.disconnect(); Haptics.enabled = false }; web.close() }

    private fun resetImmersion() {
        Immersion.init(app)
        Immersion.remote = false; Immersion.volumeKeys = false; Immersion.headGestures = false; Immersion.voice = false
        Immersion.audioMix = 0; Immersion.room = false; Immersion.spatial = false
    }

    private fun field(o: Any, name: String): Any? = o.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(o)

    /** El objeto del clip sube y baja a 1,25 Hz: un giro cada 400 ms. */
    private fun checkRhythm(s: List<Action>, seconds: Int, tolerance: Int = 60) {
        val want = seconds * 2.5
        assertTrue("giros: ${s.size}, esperados $want", s.size > want * 0.93 && s.size < want * 1.07)
        val off = s.map { val c = it.at / 400.0 - 0.5; abs(c - Math.round(c)) * 400 }.sorted()
        assertTrue("desfase mediano ${off[off.size / 2]} ms", off[off.size / 2] < tolerance)
    }

    private fun prepare(path: String, hls: Boolean): Haptics.Job {
        lateinit var j: Haptics.Job
        ui { j = Haptics.open(VideoSource(Uri.parse(web.base + path), hls, web.base + "/pagina", "clip"), Layout.MONO, 0, follow = false) }
        return j
    }

    @Test fun hlsDeLaWebEnLaCalidadMasBaja() {
        val t = System.currentTimeMillis()
        val j = prepare("/hls/master.m3u8", true)
        until("script terminado", 60) { j.finished && j.stroke.isNotEmpty() }
        // En los .ts el video empieza 2 imágenes después que el sonido; el visor lo muestra con ese mismo retraso.
        checkRhythm(j.stroke, 40, tolerance = 90)
        assertTrue("usa la calidad baja: ${web.asked}", web.asked.count { it.contains("/hi") && it.endsWith(".ts") } <= 1)   // ExoPlayer mira un trozo de la primera para saber los códecs
        android.util.Log.i("BGTEST", "HLS de 40 s analizado en ${System.currentTimeMillis() - t} ms")
        // La segunda vez sale de lo guardado, sin tocar la red.
        ui { Haptics.close() }; Thread.sleep(500); web.asked.clear()
        val k = prepare("/hls/master.m3u8", true)
        until("script guardado", 10) { k.finished && k.stroke.isNotEmpty() }
        assertTrue(web.asked.isEmpty())
    }

    @Test fun mp4ConRedireccionYReferer() {
        val j = prepare("/go/clip.mp4", false)
        until("script terminado", 60) { j.finished && j.stroke.isNotEmpty() }
        checkRhythm(j.stroke, 40)
    }

    @Test fun servidorQueRechazaDaUnMensaje() {
        lateinit var j: Haptics.Job
        ui { j = Haptics.open(VideoSource(Uri.parse(web.base + "/clip.mp4"), false, null, "clip"), Layout.MONO, 0, false) }
        until("mensaje de error", 60) { j.error != null }
        assertTrue(j.error!!.contains("servidor"))
    }

    private fun open(kind: VideoKind? = null): Activity {
        val mon = inst.addMonitor(PlayerActivity::class.java.name, null, false)
        val i = Intent(app, PlayerActivity::class.java).setData(Uri.parse(web.base + "/hls/master.m3u8")).putExtra("live", true)
            .putExtra("hls", true).putExtra("referer", web.base + "/pagina").putExtra("name", "clip").putExtra("layout", Layout.MONO.ordinal).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (kind != null) i.putExtra("kind", kind.ordinal)
        app.startActivity(i)
        return inst.waitForMonitorWithTimeout(mon, 15_000)!!
    }

    @Test fun visorConAparatoYSegundoPlano() {
        val dev = FakeIntiface()
        try {
            ui { Haptics.connect() }
            until("aparato conectado", 10) { Haptics.ready }
            val a = open()
            until("órdenes mientras se ve", 40) { dev.count("LinearCmd") > 8 }
            inst.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME)
            Thread.sleep(3000)
            val t = System.currentTimeMillis()
            Thread.sleep(5000)
            assertTrue("órdenes en segundo plano: ${dev.count("LinearCmd", t)}", dev.count("LinearCmd", t) >= 8)
            // «Parar» de la notificación
            ui { HapticService.onStop!!.invoke() }
            until("orden de paro", 5) { dev.count("StopAllDevices", t) > 0 }
            Thread.sleep(500); val s = System.currentTimeMillis(); Thread.sleep(2000)
            assertEquals("nada tras parar", 0, dev.count("LinearCmd", s))
            ui { a.finish() }
        } finally { dev.close() }
    }

    @Test fun alPausarElVideoSeParaElAparatoYQuedaEnElRegistro() {
        val dev = FakeIntiface()
        try {
            ui { AppLog.clear(); Haptics.connect() }
            until("aparato conectado", 10) { Haptics.ready }
            val a = open()
            until("órdenes mientras se ve", 40) { dev.count("LinearCmd") > 8 }
            val player = a.javaClass.getDeclaredField("player").apply { isAccessible = true }.get(a) as androidx.media3.exoplayer.ExoPlayer
            val t = System.currentTimeMillis()
            ui { player.pause() }
            until("orden de paro al pausar", 5) { dev.count("StopAllDevices", t) > 0 }
            Thread.sleep(300); val s = System.currentTimeMillis(); Thread.sleep(2500)
            assertEquals("nada tras pausar", 0, dev.count("LinearCmd", s))
            val log = AppLog.plain()
            assertTrue("registro: $log", log.contains("Aparato listo") && log.contains("en pausa") && log.contains("Parado"))
            // Al reanudar vuelve a moverse.
            val r = System.currentTimeMillis()
            ui { player.play() }
            until("órdenes al reanudar", 15) { dev.count("LinearCmd", r) > 3 }
            ui { a.finish() }
        } finally { dev.close() }
    }

    @Test fun sinVibracionElVisorNoAnalizaYSePausaAlSalir() {
        ui { Haptics.enabled = false }
        val a = open()
        Thread.sleep(6000)
        ui { assertNull(Haptics.job); assertNull(Haptics.link) }
        assertTrue("el visor sí reproduce", web.asked.any { it.endsWith(".ts") })
        inst.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME)
        Thread.sleep(1500)
        ui { assertFalse(HapticService.playing); a.finish() }
    }

    @Test fun mandoBluetoothYBotonesDeVolumen() {
        ui { Immersion.remote = true; Immersion.volumeKeys = true }
        val a = open()
        val player = field(a, "player") as androidx.media3.exoplayer.ExoPlayer
        until("reproduciendo", 30) { player.isPlaying }
        Thread.sleep(1000)
        var pw = true
        inst.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        ui { pw = player.playWhenReady }; assertFalse("Play/Pausa del mando pausa", pw)
        inst.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_SPACE)
        ui { pw = player.playWhenReady }; assertTrue("espacio reanuda", pw)
        inst.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_DPAD_UP)
        ui { assertEquals("↑ sube la intensidad", 110, Haptics.intensity) }
        inst.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_VOLUME_DOWN)
        inst.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_VOLUME_DOWN)
        ui { assertEquals("volumen − baja la intensidad", 90, Haptics.intensity) }
        var p0 = 0L; ui { p0 = player.currentPosition }
        inst.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_DPAD_RIGHT)
        var p1 = 0L; ui { p1 = player.currentPosition }
        assertTrue("→ avanza 10 s ($p0 → $p1)", p1 - p0 >= 8000)
        ui { a.finish() }
    }

    @Test fun vibracionConElSonidoAunqueNoHayaScript() {
        ui { Immersion.audioMix = 100 }
        val dev = FakeIntiface(vibrator = true)
        try {
            ui { Haptics.connect() }
            until("aparato conectado", 10) { Haptics.ready }
            val a = open()
            val meter = field(a, "meter") as com.bareglass.app.haptics.AudioMeter
            val player = field(a, "player") as androidx.media3.exoplayer.ExoPlayer
            val end = System.currentTimeMillis() + 40_000
            // El audio de prueba es un tono constante: basta con que llegue vibración y el medidor lo esté leyendo.
            while (dev.levels().none { it > 0.5f }) {
                if (System.currentTimeMillis() > end) {
                    var st = ""
                    ui { st = "reproduciendo=${player.isPlaying} pos=${player.currentPosition} medidor=${meter.active} época=${meter.epoch} nivel=${meter.levelAt(player.currentPosition)}" }
                    fail("No vibra con el sonido · $st · niveles=${dev.levels().takeLast(12)} · mensajes=${dev.got.takeLast(4).map { it.second.take(160) }} · registro=${AppLog.plain().takeLast(2500)}")
                }
                Thread.sleep(200)
            }
            assertTrue("el medidor lee el audio", meter.active)
            var lv = -1; ui { lv = meter.levelAt(player.currentPosition) }
            assertTrue("hay nivel del sonido para el momento actual: $lv", lv >= 0)
            ui { a.finish() }
        } finally { dev.close() }
    }

    @Test fun salaOscuraSonidoQueGiraYGestosNoRompenElVisor() {
        ui { Immersion.room = true; Immersion.spatial = true; Immersion.headGestures = true }
        val a = open()
        val player = field(a, "player") as androidx.media3.exoplayer.ExoPlayer
        until("reproduciendo", 30) { player.isPlaying }
        Thread.sleep(4000)
        val r = field(a, "renderer")!!
        val prog = r.javaClass.getDeclaredField("sceneProgram").apply { isAccessible = true }.getInt(r)
        assertTrue("el shader de la sala compila", prog != 0)
        ui { assertTrue(player.isPlaying); assertFalse(a.isFinishing); assertTrue(r.javaClass.getDeclaredField("room").apply { isAccessible = true }.getBoolean(r)) }
        ui { a.finish() }
    }

    @Test fun colaPreparaLaVibracionDeLosEnlacesGuardados() {
        ui {
            PrepQueue.init(app); PrepQueue.clear()
            PrepQueue.add(web.base + "/libre/clip.mp4", Layout.MONO, "clip")
            PrepQueue.add(web.base + "/libre/hls/master.m3u8", Layout.MONO, "clip hls")
        }
        until("cola terminada", 180) { PrepQueue.pending == 0 && !PrepQueue.busy && Haptics.job?.finished == true }
        val log = AppLog.plain()
        assertTrue("registro: " + log.takeLast(1500), log.contains("Vibración lista para «clip»") && log.contains("Vibración lista para «clip hls»"))
        assertTrue("guardado", ScriptStore.count(app) >= 2)
    }

    @Test fun passthroughArAbreConSusAjustesYLaCamara() {
        inst.uiAutomation.grantRuntimePermission(app.packageName, android.Manifest.permission.CAMERA)
        ui { ViewProfile.reset(app, VideoKind.AR) }
        val a = open(VideoKind.AR)
        val player = field(a, "player") as androidx.media3.exoplayer.ExoPlayer
        until("reproduciendo", 30) { player.isPlaying }
        val r = field(a, "renderer") as StereoRenderer
        assertEquals(StereoRenderer.MODE_AR, r.viewMode)
        assertFalse("pantalla plana en AR", r.curved)
        assertEquals(0.62f, r.zoom, 0.001f)
        val hasCam = PassthroughCamera(app).hasBackCamera()
        if (hasCam) {
            until("fotogramas de la cámara", 20) { r.camFrames > 3 }
            assertTrue("registro: " + AppLog.plain().takeLast(800), AppLog.plain().contains("Cámara lista"))
        }
        // Salir de la app apaga la cámara.
        ui { a.finish() }
        Thread.sleep(1500)
        val cam = (field(a, "camera\$delegate") as Lazy<*>).value as PassthroughCamera
        assertFalse("cámara cerrada al salir", cam.open)
    }

    @Test fun videosNormalesSeAbrenEn2D() {
        ui { ViewProfile.reset(app, VideoKind.NORMAL) }
        val a = open(VideoKind.NORMAL)
        val r = field(a, "renderer") as StereoRenderer
        val player = field(a, "player") as androidx.media3.exoplayer.ExoPlayer
        until("reproduciendo", 30) { player.isPlaying }
        assertEquals(StereoRenderer.MODE_2D, r.viewMode)
        assertEquals(0, r.lensLevel)
        ui { a.finish() }
    }

    @Test fun ajustesDeUnTipoNoCambianLosDeOtro() {
        ui {
            ViewProfile.reset(app, VideoKind.VR); ViewProfile.reset(app, VideoKind.AR)
            ViewProfile.prefs(app, VideoKind.VR).edit().putFloat("zoom", 1.7f).commit()
        }
        val a = open(VideoKind.AR)
        val r = field(a, "renderer") as StereoRenderer
        assertEquals(0.62f, r.zoom, 0.001f)
        // Salir enseguida, con la cámara quizá aún abriéndose: no debe quedarse encendida.
        ui { a.finish() }
        val cam = (field(a, "camera\$delegate") as Lazy<*>).value as PassthroughCamera
        until("cámara apagada tras salir deprisa", 10) { !cam.open }
        val b = open(VideoKind.VR)
        assertEquals(1.7f, (field(b, "renderer") as StereoRenderer).zoom, 0.001f)
        ui { b.finish(); ViewProfile.reset(app, VideoKind.VR) }
    }
}
