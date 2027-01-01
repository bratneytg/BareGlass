package com.bareglass.app.haptics

import com.bareglass.app.AppLog
import org.junit.Assert.*
import org.junit.Test

class PauseAndLogTest {
    private val script = listOf(Action(1000, 0), Action(2000, 100), Action(3000, 0), Action(4000, 100))

    @Test fun alPausarSeQuedaDondeEsta() {
        val s = Sync()
        s.script(script, emptyList())
        assertEquals("sin moverse aún no hay posición", -1, s.estimate(0))
        // t=1100: va a 100 (punto de 2000). Cuando llega, t=2000: va a 0 en 1000 ms.
        assertEquals(100, s.at(1100, now = 10_000)!!.move!!.pos)
        val c = s.at(2000, now = 11_000)!!
        assertEquals(0, c.move!!.pos)
        assertEquals(1000, c.move!!.ms)
        val mid = s.estimate(11_500)
        assertTrue("a mitad de camino: $mid", mid in 40..60)
        val h = s.hold(11_500)
        assertEquals("se queda en la posición estimada", mid, h.move!!.pos)
        assertTrue("orden corta", h.move!!.ms <= 100)
        assertEquals("y sin vibrar", 0, h.level)
        assertEquals("después sigue ahí", mid, s.estimate(99_999))
    }

    @Test fun cuentaLasOrdenesParaElRegistro() {
        val s = Sync()
        s.script(script, emptyList())
        var t = 900L
        while (t < 4000) { s.at(t, now = t); t += 15 }
        assertTrue("recorridos contados: ${s.moves}", s.moves in 3..6)
    }

    @Test fun noSatureElBluetooth() {
        // Vibración que sube y baja entera cada segundo: sin límite saldrían decenas de órdenes por segundo.
        val vib = (0..40).map { Action(it * 250L, if (it % 2 == 0) 0 else 100) }
        val s = Sync()
        s.script(emptyList(), vib)
        var t = 0L; var n = 0
        while (t < 10_000) { if (s.at(t, now = t)?.level != null) n++; t += 15 }
        assertTrue("órdenes de vibración en 10 s: $n", n in 40..85)        // unas 8 por segundo como mucho
    }

    @Test fun registroLegibleYSinRepetirConsejos() {
        AppLog.clear()
        AppLog.ok("Aparato", "Aparato listo")
        AppLog.tip("x", "Análisis", "consejo")
        AppLog.tip("x", "Análisis", "consejo")
        val all = AppLog.snapshot()
        assertEquals(2, all.size)
        assertTrue(AppLog.format(all[0]).endsWith("✓ Aparato: Aparato listo"))
        assertTrue(AppLog.plain().contains("💡 Análisis: consejo"))
        assertTrue(AppLog.every("k", 60_000)); assertFalse(AppLog.every("k", 60_000))
        repeat(AppLog.MAX + 50) { AppLog.info("Prueba", "línea $it") }
        assertEquals("solo guarda las últimas", AppLog.MAX, AppLog.size())
    }
}
