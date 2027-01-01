package com.bareglass.app.haptics

import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import com.bareglass.app.AppLog

/** Cliente de Intiface Central (protocolo Buttplug v3) por WebSocket local, sin librerías. */
class Intiface(
    private val host: String = "127.0.0.1",
    private val port: Int = 12345,
    private val onState: (String, Boolean) -> Unit,
) {
    class Device(val index: Int, val name: String, val linear: Int, val vibrate: List<Int>)

    val devices = ConcurrentHashMap<Int, Device>()
    @Volatile private var socket: Socket? = null
    @Volatile private var out: OutputStream? = null
    @Volatile private var closed = false
    private val ids = AtomicInteger(1)
    private val rnd = SecureRandom()

    /** Bloquea hasta que se cierra la conexión: llámalo desde un hilo propio. */
    fun run() {
        AppLog.info(AREA, "Conectando con Intiface Central en $host:$port…")
        try {
            val s = Socket()
            socket = s
            s.connect(InetSocketAddress(host, port), 3000)
            s.tcpNoDelay = true
            val input = DataInputStream(BufferedInputStream(s.getInputStream()))
            val key = base64(ByteArray(16).also(rnd::nextBytes))
            s.getOutputStream().write(("GET / HTTP/1.1\r\nHost: $host:$port\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
                "Sec-WebSocket-Key: $key\r\nSec-WebSocket-Version: 13\r\n\r\n").toByteArray())
            var status = ""
            while (true) { val l = line(input); if (status.isEmpty()) status = l; if (l.isEmpty()) break }
            check(" 101 " in "$status ") { "respuesta inesperada: $status" }
            out = s.getOutputStream()
            AppLog.ok(AREA, "Intiface ha contestado: conexión abierta.")
            if (closed) return
            send("RequestServerInfo", "\"ClientName\":\"BareGlass\",\"MessageVersion\":3")
            read(input)
        } catch (e: Exception) {
            if (!closed) {
                onState(if (out == null) "No encuentro Intiface. Ábrelo y pulsa el botón de iniciar." else "Se ha cortado la conexión con Intiface.", false)
                val why = (e.message ?: e.javaClass.simpleName).take(120)
                if (out == null) {
                    AppLog.error(AREA, "No encuentro Intiface en $host:$port ($why).")
                    AppLog.tip("intiface-off", AREA, "Abre Intiface Central en este móvil y pulsa el botón grande de iniciar servidor; luego «Conectar». Quítale el ahorro de batería para que Android no la cierre.")
                } else {
                    AppLog.error(AREA, "Se ha cortado la conexión con Intiface ($why).")
                    AppLog.tip("intiface-cut", AREA, "Si se corta a menudo, Android está cerrando Intiface en segundo plano: Ajustes → Aplicaciones → Intiface Central → Batería → Sin restricciones.")
                }
            }
        } finally { out = null; devices.clear(); runCatching { socket?.close() } }
    }

    private fun line(i: DataInputStream): String {
        val b = StringBuilder()
        while (true) { val c = i.readByte().toInt(); if (c == 10) return b.toString().trimEnd('\r'); b.append(c.toChar()) }
    }

    private fun read(i: DataInputStream) {
        val msg = java.io.ByteArrayOutputStream()
        while (true) {
            val b0 = i.readUnsignedByte(); val b1 = i.readUnsignedByte()
            var len = (b1 and 127).toLong()
            if (len == 126L) len = i.readUnsignedShort().toLong() else if (len == 127L) len = i.readLong()
            require(len in 0..4_000_000)
            val data = ByteArray(len.toInt()); i.readFully(data)
            when (b0 and 15) {
                0, 1 -> { msg.write(data); if (b0 and 128 != 0) { val s = msg.toString("UTF-8"); msg.reset(); handle(s) } }
                8 -> { if (!closed) { onState("Intiface se ha cerrado.", false); AppLog.warn(AREA, "Intiface ha cerrado la conexión.") }; return }
                9 -> frame(10, data)
            }
        }
    }

    private fun handle(s: String) {
        for (m in Json.parse(s) as? List<*> ?: return) for ((type, body) in m as? Map<*, *> ?: continue) {
            val b = body as? Map<*, *> ?: continue
            when (type) {
                "ServerInfo" -> {
                    val ping = (b["MaxPingTime"] as? Double)?.toLong() ?: 0
                    if (ping > 0) Thread { while (out != null) { Thread.sleep(ping / 2); runCatching { send("Ping") } } }.apply { isDaemon = true }.start()
                    send("RequestDeviceList"); send("StartScanning")
                    onState("Conectado a Intiface. Buscando el aparato…", false)
                    AppLog.info(AREA, "Servidor «${b["ServerName"]}», protocolo v${(b["MessageVersion"] as? Double)?.toInt()}. Buscando aparatos por Bluetooth…")
                }
                "DeviceList" -> { (b["Devices"] as? List<*>)?.forEach { add(it as Map<*, *>) } }
                "DeviceAdded" -> add(b)
                "DeviceRemoved" -> {
                    val gone = devices.remove((b["DeviceIndex"] as Double).toInt())
                    AppLog.warn(AREA, "Se ha desconectado «${gone?.name ?: "el aparato"}» (batería, distancia o apagado).")
                    onState(names() ?: "El aparato se ha desconectado.", devices.isNotEmpty())
                }
                "Error" -> { onState("Intiface avisa: ${b["ErrorMessage"]}", devices.isNotEmpty()); AppLog.error(AREA, "Intiface avisa: ${b["ErrorMessage"]}") }
            }
        }
    }

    private fun add(b: Map<*, *>) {
        val msgs = b["DeviceMessages"] as? Map<*, *> ?: return
        val scalar = msgs["ScalarCmd"] as? List<*> ?: emptyList<Any>()
        val vib = scalar.mapIndexedNotNull { i, x -> if ((x as? Map<*, *>)?.get("ActuatorType") == "Vibrate") i else null }
        val d = Device((b["DeviceIndex"] as Double).toInt(), b["DeviceName"].toString(), (msgs["LinearCmd"] as? List<*>)?.size ?: 0, vib)
        devices[d.index] = d
        onState(names()!!, true)
        val other = scalar.mapNotNull { (it as? Map<*, *>)?.get("ActuatorType")?.toString() }.filter { it != "Vibrate" } +
            msgs.keys.map { it.toString() }.filter { it == "RotateCmd" }
        val can = listOfNotNull(if (d.linear > 0) "vaivén" else null, if (vib.isNotEmpty()) "vibración (${vib.size} motor${if (vib.size > 1) "es" else ""})" else null)
        if (can.isEmpty()) {
            AppLog.error(AREA, "«${d.name}» conectado, pero no tiene vaivén ni vibración" + (if (other.isEmpty()) "." else " (tiene: ${other.distinct().joinToString()}).") + " BareGlass todavía no puede moverlo.")
            AppLog.tip("unsupported", AREA, "Este aparato necesita soporte de rotación/oscilación en BareGlass: es una mejora pendiente.")
        } else {
            AppLog.ok(AREA, "Aparato listo: «${d.name}» · usa ${can.joinToString(" y ")}" + (if (other.isEmpty()) "." else " · no usa: ${other.distinct().joinToString()}."))
        }
    }

    private fun names() = if (devices.isEmpty()) null else "Listo: " + devices.values.joinToString { it.name }

    /** Lleva los aparatos de vaivén a pos (0..100) en ms milisegundos. */
    fun move(pos: Int, ms: Int) {
        for (d in devices.values) if (d.linear > 0) send("LinearCmd", "\"DeviceIndex\":${d.index},\"Vectors\":[" +
            (0 until d.linear).joinToString(",") { "{\"Index\":$it,\"Duration\":${ms.coerceAtLeast(50)},\"Position\":${num(pos)}}" } + "]")
    }

    fun vibrate(level: Int) {
        for (d in devices.values) if (d.vibrate.isNotEmpty()) send("ScalarCmd", "\"DeviceIndex\":${d.index},\"Scalars\":[" +
            d.vibrate.joinToString(",") { "{\"Index\":$it,\"Scalar\":${num(level)},\"ActuatorType\":\"Vibrate\"}" } + "]")
    }

    /** Paro general y, por si algún aparato no lo atiende, paro de cada uno. */
    fun stop() {
        send("StopAllDevices")
        for (d in devices.values) send("StopDeviceCmd", "\"DeviceIndex\":${d.index}")
    }

    fun close() {
        closed = true
        runCatching { stop() }
        runCatching { frame(8, ByteArray(0)) }
        runCatching { socket?.close() }
    }

    private fun base64(d: ByteArray): String {
        val abc = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        val b = StringBuilder()
        for (i in d.indices step 3) {
            val n = (d[i].toInt() and 255 shl 16) or ((d.getOrNull(i + 1)?.toInt() ?: 0) and 255 shl 8) or ((d.getOrNull(i + 2)?.toInt() ?: 0) and 255)
            for (k in 0 until 4) b.append(if (i + k <= d.size) abc[n shr (18 - 6 * k) and 63] else '=')
        }
        return b.toString()
    }

    private companion object { const val AREA = "Aparato" }

    private fun num(p: Int) = String.format(Locale.US, "%.2f", p.coerceIn(0, 100) / 100.0)
    private fun send(type: String, body: String = "") =
        frame(1, "[{\"$type\":{\"Id\":${ids.getAndIncrement()}${if (body.isEmpty()) "" else ",$body"}}}]".toByteArray())

    @Synchronized private fun frame(op: Int, d: ByteArray) {
        val o = out ?: return
        val mask = ByteArray(4).also(rnd::nextBytes)
        val f = java.io.ByteArrayOutputStream(d.size + 14)
        f.write(128 or op)
        if (d.size < 126) f.write(128 or d.size) else { f.write(128 or 126); f.write(d.size shr 8); f.write(d.size and 255) }
        f.write(mask)
        for (i in d.indices) f.write(d[i].toInt() xor mask[i and 3].toInt())
        try { o.write(f.toByteArray()); o.flush() } catch (e: Exception) {
            if (AppLog.every("send-fail", 5000)) AppLog.error(AREA, "No se pudo enviar la orden a Intiface (${e.message ?: e.javaClass.simpleName}).")
            runCatching { socket?.close() }
        }
    }
}
