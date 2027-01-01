package com.bareglass.app

import com.bareglass.app.haptics.HapticService
import com.bareglass.app.haptics.Haptics
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.Gravity
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/**
 * Inicio: eliges el tipo de vídeo (normal, VR o Passthrough AR), pegas un enlace o abres un archivo y se abre
 * con los ajustes ideales de ese tipo; tus enlaces guardados; cuenta.
 */
class MainActivity : Activity() {

    private val layouts = arrayOf(
        Layout.MONO to "2D · pantalla gigante",
        Layout.LR_FULL to "3D lado a lado",
        Layout.TB to "3D arriba-abajo",
        Layout.LR_HALF to "3D lado a lado (comprimido)",
        Layout.AUTO to "Auto (detecta si es 3D)"
    )
    private var layoutIdx = 0
    private var kind = VideoKind.VR
    private val tabs = HashMap<VideoKind, android.widget.Button>()
    private lateinit var kindHint: TextView
    private lateinit var btnPlay: android.widget.Button

    companion object {
        /** Formatos de Inicio, en el mismo orden que el botón «Formato». */
        val LAYOUTS = arrayOf(Layout.MONO, Layout.LR_FULL, Layout.TB, Layout.LR_HALF, Layout.AUTO)

        /** Sección elegida en Inicio (se recuerda). */
        fun currentKind(ctx: Context) = VideoKind.of(ctx.getSharedPreferences("home", MODE_PRIVATE).getInt("kind", VideoKind.VR.ordinal))

        /** Formato elegido para la sección actual: los vídeos normales siempre en 2D. */
        fun currentLayout(ctx: Context): Layout {
            val k = currentKind(ctx)
            if (k == VideoKind.NORMAL) return Layout.MONO
            val p = ctx.getSharedPreferences("home", MODE_PRIVATE)
            return LAYOUTS.getOrElse(p.getInt("layoutIdx_" + k.name, p.getInt("layoutIdx", 0))) { Layout.MONO }
        }
    }

    private lateinit var urlField: EditText
    private lateinit var status: TextView
    private lateinit var linksBox: LinearLayout
    private lateinit var recentBox: LinearLayout
    private lateinit var promo: LinearLayout
    private lateinit var chip: TextView
    private lateinit var btnScript: android.widget.Button
    private lateinit var hapticRow: LinearLayout
    private lateinit var hapticText: TextView
    private lateinit var hapticBar: android.widget.ProgressBar
    private val hapticTick = object : Runnable {
        override fun run() { refreshHaptics() }     // refreshHaptics vuelve a programarlo mientras se prepara
    }
    private val onHaptics: () -> Unit = { refreshHaptics() }
    private lateinit var btnLayout: android.widget.Button
    private var working = false

    private val prefs by lazy { getSharedPreferences("home", MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!gate()) return
        kind = currentKind(this)
        layoutIdx = layoutIdxFor(kind)
        PrepQueue.init(this)
        Immersion.init(this)

        val (scroll, col) = Screens.page(this)

        val header = LinearLayout(this)
        header.orientation = LinearLayout.HORIZONTAL
        header.gravity = Gravity.CENTER_VERTICAL
        val brandCol = LinearLayout(this)
        brandCol.orientation = LinearLayout.VERTICAL
        brandCol.addView(Ui.brand(this, 28f))
        brandCol.addView(Ui.text(this, "Tu cine en realidad virtual.", 12f, Ui.GOLD).also { it.typeface = android.graphics.Typeface.SERIF })
        header.addView(brandCol, LinearLayout.LayoutParams(0, -2, 1f))
        chip = Ui.text(this, "", 13f, Ui.TXT, true)
        chip.gravity = Gravity.CENTER
        chip.background = Ui.rounded(this, Ui.CARD, 20, Ui.LINE)
        chip.setPadding(Ui.dp(this, 14), Ui.dp(this, 8), Ui.dp(this, 14), Ui.dp(this, 8))
        chip.setOnClickListener { startActivity(Intent(this, if (Session.loggedIn(this)) AccountActivity::class.java else AuthActivity::class.java)) }
        val gear = Ui.text(this, "⚙", 22f, Ui.GOLD, true)
        gear.gravity = Gravity.CENTER
        gear.contentDescription = "Ajustes generales"
        gear.setPadding(Ui.dp(this, 12), Ui.dp(this, 4), Ui.dp(this, 12), Ui.dp(this, 4))
        gear.setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        header.addView(gear, LinearLayout.LayoutParams(-2, -2))
        header.addView(chip, LinearLayout.LayoutParams(-2, -2))
        col.addView(header, Ui.lp(-1, -2, bottom = Ui.dp(this, 18)))

        // Tres secciones: cada una abre el visor con los ajustes ideales para ese tipo de vídeo.
        val tabRow = LinearLayout(this)
        tabRow.orientation = LinearLayout.HORIZONTAL
        for ((i, k) in VideoKind.values().withIndex()) {
            val b = Ui.button(this, k.icon + "\n" + k.label, false) { selectKind(k) }
            b.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13f)
            b.minHeight = Ui.dp(this, 64); b.minimumHeight = Ui.dp(this, 64)
            b.setPadding(Ui.dp(this, 6), Ui.dp(this, 8), Ui.dp(this, 6), Ui.dp(this, 8))
            tabs[k] = b
            tabRow.addView(b, Ui.lp(0, -2, right = if (i < 2) Ui.dp(this, 8) else 0).also { it.weight = 1f })
        }
        col.addView(tabRow, Ui.lp(-1, -2, bottom = Ui.dp(this, 8)))
        kindHint = Ui.text(this, "", 12f, Ui.GOLD)
        col.addView(kindHint, Ui.lp(-1, -2, bottom = Ui.dp(this, 12)))

        // Tarjeta principal: pegar enlace
        val hero = LinearLayout(this)
        hero.orientation = LinearLayout.VERTICAL
        hero.background = Ui.hero(this, 22)
        val hp = Ui.dp(this, 18)
        hero.setPadding(hp, hp, hp, hp)
        hero.addView(Ui.text(this, "Pega un enlace.", 22f, Ui.TXT, true).also { it.typeface = android.graphics.Typeface.SERIF })
        hero.addView(Ui.text(this, "Enlace directo (.mp4, .webm, .m3u8) o una página con el video.", 12f, Ui.GOLD), Ui.lp(-1, -2, top = Ui.dp(this, 6), bottom = Ui.dp(this, 12)))
        urlField = Ui.input(this, "https://…")
        urlField.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
        hero.addView(urlField, Ui.lp(-1, -2, bottom = Ui.dp(this, 10)))
        btnLayout = Ui.button(this, "", false) {
            layoutIdx = (layoutIdx + 1) % layouts.size
            prefs.edit().putInt("layoutIdx_" + kind.name, layoutIdx).apply()
            updateLayoutBtn()
        }
        hero.addView(btnLayout, Ui.lp(-1, -2, bottom = Ui.dp(this, 10)))
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.addView(Ui.button(this, "Pegar", false) { paste() }, Ui.lp(0, -2, right = Ui.dp(this, 8)).also { it.weight = 1f })
        row.addView(Ui.button(this, "Guardar", false) { saveCurrent() }, Ui.lp(0, -2, right = Ui.dp(this, 8)).also { it.weight = 1f })
        btnPlay = Ui.button(this, kind.play, true) { playTyped() }
        row.addView(btnPlay, Ui.lp(0, -2).also { it.weight = 1.4f })
        hero.addView(row)
        btnScript = Ui.button(this, "📳  Preparar la vibración sin verlo", false) {
            typedUrl()?.let { u -> find(u) { prepareScript(it) } }
        }
        hero.addView(btnScript, Ui.lp(-1, -2, top = Ui.dp(this, 10)))
        status = Ui.text(this, "", 13f, Ui.GOLD)
        hero.addView(status, Ui.lp(-1, -2, top = Ui.dp(this, 8)))
        col.addView(hero, Ui.lp(-1, -2, bottom = Ui.dp(this, 12)))

        hapticRow = Screens.card(this)
        hapticText = Ui.text(this, "", 13f, Ui.MUT)
        hapticRow.addView(Ui.text(this, "📳  Vibración sincronizada", 16f, Ui.GOLD, true))
        hapticRow.addView(hapticText, Ui.lp(-1, -2, top = Ui.dp(this, 4)))
        hapticBar = Ui.progress(this)
        hapticRow.addView(hapticBar, Ui.lp(-1, -2, top = Ui.dp(this, 6)))
        hapticRow.setOnClickListener { startActivity(Intent(this, HapticActivity::class.java)) }
        col.addView(hapticRow, Ui.lp(-1, -2, bottom = Ui.dp(this, 12)))

        promo = Screens.card(this)
        col.addView(promo, Ui.lp(-1, -2, bottom = Ui.dp(this, 8)))

        if (BuildConfig.DEMO) {
            col.addView(Ui.button(this, "▶  Probar con un video de ejemplo", false) {
                urlField.setText(Demo.SAMPLE_VIDEO)
                playTyped()
            }, Ui.lp(-1, -2, bottom = Ui.dp(this, 12)))
            val more = Screens.card(this)
            more.addView(Ui.text(this, "Más", 15f, Ui.GOLD, true), Ui.lp(-1, -2, bottom = Ui.dp(this, 6)))
            for ((k, label) in listOf("settings" to "⚙  Ajustes", "collections" to "📁  Colecciones ★", "profiles" to "🥽  Perfiles de gafas ★", "invite" to "🎁  Invitar amigos", "help" to "❓  Ayuda", "legal" to "⚖  Legal y privacidad")) {
                val t = Ui.text(this, label, 15f, Ui.TXT)
                t.setPadding(0, Ui.dp(this, 10), 0, Ui.dp(this, 10))
                t.setOnClickListener { startActivity(Intent(this, MockupActivity::class.java).putExtra("key", k)) }
                more.addView(t)
            }
            val map = Ui.text(this, "🧭  Mapa de la app (demo)", 15f, Ui.GOLD, true)
            map.setPadding(0, Ui.dp(this, 10), 0, Ui.dp(this, 4))
            map.setOnClickListener { startActivity(Intent(this, StructureActivity::class.java)) }
            more.addView(map)
            col.addView(more, Ui.lp(-1, -2, bottom = Ui.dp(this, 8)))
        }

        col.addView(Ui.text(this, "Mis enlaces", 15f, Ui.GOLD, true), Ui.lp(-1, -2, top = Ui.dp(this, 14), bottom = Ui.dp(this, 8)))
        linksBox = LinearLayout(this)
        linksBox.orientation = LinearLayout.VERTICAL
        col.addView(linksBox, Ui.lp(-1, -2))

        // Vídeos del propio móvil: al final.
        col.addView(Ui.text(this, "Vídeos de mi móvil", 15f, Ui.GOLD, true), Ui.lp(-1, -2, top = Ui.dp(this, 18), bottom = Ui.dp(this, 8)))
        col.addView(Ui.button(this, "📂  Abrir un video de mi móvil", false) { openVideo() }, Ui.lp(-1, -2, bottom = Ui.dp(this, 10)))
        recentBox = LinearLayout(this)
        recentBox.orientation = LinearLayout.VERTICAL
        col.addView(recentBox, Ui.lp(-1, -2))

        selectKind(kind)
        setContentView(scroll)
    }

    /** Cuenta o invitado antes de entrar. Devuelve false si se ha redirigido a otra pantalla. */
    private fun gate(): Boolean {
        if (!Session.loggedIn(this) && !Session.guest(this)) {
            startActivity(Intent(this, AuthActivity::class.java))
            finish()
            return false
        }
        return true
    }

    override fun onResume() {
        super.onResume()
        if (!Session.loggedIn(this) && !Session.guest(this)) {
            gate()
            return
        }
        if (!::chip.isInitialized) return
        Haptics.init(this)
        Haptics.listen(onHaptics)
        refreshHaptics()
        refreshChip()
        refreshPromo()
        refreshLinks()
        refreshRecents()
        if (Session.loggedIn(this)) {
            val app = applicationContext
            Api.async({ Api.me(app) }) { refreshChip(); refreshPromo() }
        }
    }

    override fun onPause() {
        Haptics.unlisten(onHaptics)
        if (::hapticRow.isInitialized) hapticRow.removeCallbacks(hapticTick)
        super.onPause()
    }

    private fun refreshHaptics() {
        val on = Haptics.enabled
        btnScript.visibility = if (on) android.view.View.VISIBLE else android.view.View.GONE
        val j = Haptics.job
        hapticText.text = when {
            !on -> "Apagada. Actívala si tienes un aparato compatible."
            j == null -> "Activada · " + Haptics.linkText
            j.error != null -> j.source.name + ": " + j.error
            j.running -> "Preparando «" + j.source.name + "»: " + HapticService.progress(j)
            else -> "Script listo: «" + j.source.name + "»"
        }
        val pr = if (on && j != null && j.running) j.progress() else -1
        hapticBar.visibility = if (pr >= 0) android.view.View.VISIBLE else android.view.View.GONE
        if (pr >= 0) hapticBar.progress = pr
        // Mientras se prepara, la barra se mueve sola cada segundo.
        hapticRow.removeCallbacks(hapticTick)
        if (j?.running == true) hapticRow.postDelayed(hapticTick, 1000)
    }

    /** Analiza el video entero en segundo plano, para tenerlo listo antes de verlo. */
    private fun prepareScript(p: Playable) {
        val src = VideoSource(Uri.parse(p.url), p.hls, p.referer, p.label)
        Haptics.open(src, prepLayout(p.label), 0L, follow = false)
        setStatus("Preparando la vibración. Puedes salir de la app.")
    }

    private fun updateLayoutBtn() {
        btnLayout.text = "Formato: " + layouts[layoutIdx].second + "  ⟳"
        btnLayout.visibility = if (kind == VideoKind.NORMAL) android.view.View.GONE else android.view.View.VISIBLE
    }

    private fun layoutIdxFor(k: VideoKind) = prefs.getInt("layoutIdx_" + k.name, prefs.getInt("layoutIdx", 0)).coerceIn(0, layouts.size - 1)

    /** Formato con el que se abre: los vídeos normales, en 2D. */
    private fun chosenLayout(): Layout = if (kind == VideoKind.NORMAL) Layout.MONO else layouts[layoutIdx].first

    /** Para preparar la vibración sin ver el vídeo: «Auto» se decide por el nombre. */
    private fun prepLayout(label: String): Layout = chosenLayout().let { if (it == Layout.AUTO) StereoDetect.detect(label, 0, 0) else it }

    private fun selectKind(k: VideoKind) {
        kind = k
        prefs.edit().putInt("kind", k.ordinal).apply()
        layoutIdx = layoutIdxFor(k)
        for ((t, b) in tabs) {
            val on = t == k
            b.background = if (on) Ui.accent(this, 18) else Ui.rounded(this, android.graphics.Color.parseColor("#240C15"), 18, Ui.LINE)
            b.setTextColor(if (on) android.graphics.Color.WHITE else Ui.MUT)
        }
        kindHint.text = k.hint
        btnPlay.text = k.play
        updateLayoutBtn()
    }

    private fun refreshChip() {
        chip.text = if (Session.loggedIn(this)) {
            val e = Session.email(this)
            (if (Session.plan(this) == "premium") "★ " else "") + e.substringBefore('@').take(12)
        } else "Entrar"
    }

    private fun refreshPromo() {
        promo.removeAllViews()
        if (Session.loggedIn(this)) {
            if (Session.plan(this) == "premium") {
                promo.visibility = android.view.View.GONE
                return
            }
            promo.visibility = android.view.View.VISIBLE
            promo.addView(Ui.text(this, "✦ Hazte Premium", 16f, Ui.GOLD, true))
            promo.addView(Ui.text(this, "Hasta 5.000 enlaces guardados y sincronizados en todos tus dispositivos.", 13f, Ui.MUT), Ui.lp(-1, -2, top = Ui.dp(this, 4), bottom = Ui.dp(this, 10)))
            promo.addView(Ui.button(this, "Ver Premium", true) { startActivity(Intent(this, PremiumActivity::class.java)) })
        } else {
            promo.visibility = android.view.View.VISIBLE
            promo.addView(Ui.text(this, "Crea tu cuenta gratis", 16f, Ui.GOLD, true))
            promo.addView(Ui.text(this, "Guarda más enlaces y sincronízalos entre tus dispositivos. Tus enlaces se guardan cifrados.", 13f, Ui.MUT), Ui.lp(-1, -2, top = Ui.dp(this, 4), bottom = Ui.dp(this, 10)))
            promo.addView(Ui.button(this, "Crear cuenta o entrar", true) { startActivity(Intent(this, AuthActivity::class.java)) })
        }
    }

    private fun setStatus(s: String) {
        status.text = s
    }

    private fun paste() {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val t = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()?.trim().orEmpty()
        if (t.isEmpty()) Toast.makeText(this, "El portapapeles está vacío", Toast.LENGTH_SHORT).show() else urlField.setText(t)
    }

    private fun typedUrl(): String? {
        val t = urlField.text.toString().trim()
        if (t.isEmpty()) {
            setStatus("Pega primero un enlace")
            return null
        }
        return LinkResolver.normalize(t)
    }

    private fun playTyped() {
        val u = typedUrl() ?: return
        playLink(u)
    }

    private fun saveCurrent() {
        val u = typedUrl() ?: return
        val app = applicationContext
        setStatus("Guardando…")
        val title = LinkResolver.labelFor(u)
        Api.async({ LinkStore.add(app, u, title) }) { r ->
            r.onSuccess {
                setStatus("Guardado ✓")
                refreshLinks()
                if (Haptics.enabled && Haptics.prepOnSave) {
                    PrepQueue.add(u, prepLayout(title), title)
                    setStatus("Guardado ✓ · preparando su vibración en segundo plano")
                }
            }.onFailure { limitOrError(it) }
        }
    }

    private fun limitOrError(e: Throwable) {
        setStatus("")
        if (e is ApiError && e.code == 402) {
            AlertDialog.Builder(this)
                .setTitle("Límite de enlaces")
                .setMessage(e.message)
                .setPositiveButton(if (Session.loggedIn(this)) "Ver Premium" else "Crear cuenta") { _, _ ->
                    startActivity(Intent(this, if (Session.loggedIn(this)) PremiumActivity::class.java else AuthActivity::class.java))
                }
                .setNegativeButton("Ahora no", null)
                .show()
        } else {
            setStatus(Api.message(e))
        }
    }

    /** Analiza el enlace (directo o página) y abre el visor. */
    private fun playLink(url: String) = find(url) { launch(it) }

    private fun find(url: String, use: (Playable) -> Unit) {
        if (working) return
        working = true
        setStatus("Buscando el video…")
        Api.async({ LinkResolver.resolve(url) }) { r ->
            working = false
            r.onSuccess { list ->
                setStatus("")
                if (list.size == 1) {
                    use(list[0])
                } else {
                    val names = list.mapIndexed { i, p -> "Video ${i + 1} · ${p.label}" }.toTypedArray()
                    AlertDialog.Builder(this).setTitle("Encontré ${list.size} videos")
                        .setItems(names) { _, i -> use(list[i]) }
                        .setNegativeButton("Cancelar", null).show()
                }
            }.onFailure {
                setStatus(it.message ?: "No se pudo abrir el enlace")
            }
        }
    }

    private fun launch(p: Playable) {
        val i = Intent(this, PlayerActivity::class.java)
        i.data = Uri.parse(p.url)
        i.putExtra("name", p.label)
        i.putExtra("live", true)
        i.putExtra("kind", kind.ordinal)
        i.putExtra("hls", p.hls)
        i.putExtra("referer", p.referer)
        i.putExtra("layout", chosenLayout().ordinal)
        startActivity(i)
    }

    private fun refreshLinks() {
        val app = applicationContext
        Api.async({ LinkStore.list(app) }) { r ->
            linksBox.removeAllViews()
            r.onFailure {
                linksBox.addView(Ui.text(this, Api.message(it), 13f, Ui.ERR))
            }.onSuccess { items ->
                val cap = LinkStore.limit(this)
                if (items.isEmpty()) {
                    linksBox.addView(Ui.text(this, "Aún no has guardado ningún enlace. Pega uno arriba y pulsa «Guardar».", 13f, Ui.MUT))
                    return@onSuccess
                }
                linksBox.addView(Ui.text(this, "${items.size} de $cap", 12f, Ui.MUT), Ui.lp(-1, -2, bottom = Ui.dp(this, 6)))
                for (l in items) linksBox.addView(linkRow(l), Ui.lp(-1, -2, bottom = Ui.dp(this, 8)))
            }
        }
    }

    private fun linkRow(l: SavedLink): LinearLayout {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.background = Ui.rounded(this, Ui.CARD, 14, Ui.LINE)
        val p = Ui.dp(this, 14)
        row.setPadding(p, p, p, p)
        val texts = LinearLayout(this)
        texts.orientation = LinearLayout.VERTICAL
        val title = if (l.title.isNotBlank()) l.title else LinkResolver.labelFor(l.url)
        texts.addView(Ui.text(this, title, 15f, Ui.TXT, true).also { it.maxLines = 1; it.ellipsize = android.text.TextUtils.TruncateAt.END })
        texts.addView(Ui.text(this, l.url, 11f, Ui.MUT).also { it.maxLines = 1; it.ellipsize = android.text.TextUtils.TruncateAt.END })
        row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
        val del = Ui.text(this, "✕", 18f, Ui.MUT)
        del.setPadding(Ui.dp(this, 12), 0, 0, 0)
        del.setOnClickListener {
            AlertDialog.Builder(this).setMessage("¿Quitar este enlace de tu lista?")
                .setPositiveButton("Quitar") { _, _ ->
                    val app = applicationContext
                    Api.async({ LinkStore.remove(app, l.id) }) { r ->
                        r.onFailure { setStatus(Api.message(it)) }
                        refreshLinks()
                    }
                }.setNegativeButton("Cancelar", null).show()
        }
        row.addView(del)
        row.setOnClickListener { playLink(l.url) }
        return row
    }

    private fun refreshRecents() {
        recentBox.removeAllViews()
        val items = Library.load(this)
        if (items.isEmpty()) {
            recentBox.addView(Ui.text(this, "Aquí aparecerán los videos que abras desde tu móvil.", 13f, Ui.MUT))
            return
        }
        for (e in items) {
            val row = LinearLayout(this)
            row.orientation = LinearLayout.VERTICAL
            row.background = Ui.rounded(this, Ui.CARD, 14, Ui.LINE)
            val p = Ui.dp(this, 14)
            row.setPadding(p, p, p, p)
            row.addView(Ui.text(this, e.name, 15f, Ui.TXT, true).also { it.maxLines = 1; it.ellipsize = android.text.TextUtils.TruncateAt.END })
            row.addView(Ui.text(this, if (e.positionMs > 3000L) "Continuar en " + Ui.fmtTime(e.positionMs) else "Sin empezar", 12f, Ui.MUT))
            row.setOnClickListener {
                val i = Intent(this, PlayerActivity::class.java)
                i.data = Uri.parse(e.uri)
                i.putExtra("name", e.name)
                i.putExtra("kind", kind.ordinal)
                localLayout()?.let { i.putExtra("layout", it.ordinal) }
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                startActivity(i)
            }
            row.setOnLongClickListener {
                AlertDialog.Builder(this)
                    .setMessage("¿Quitar «" + e.name + "» de la lista? (el archivo no se borra)")
                    .setPositiveButton("Quitar") { _, _ ->
                        Library.remove(this, e.uri)
                        refreshRecents()
                    }
                    .setNegativeButton("Cancelar", null)
                    .show()
                true
            }
            recentBox.addView(row, Ui.lp(-1, -2, bottom = Ui.dp(this, 8)))
        }
    }

    /** Archivos del móvil: en «Normales» el formato se detecta solo; en VR y AR, el elegido. */
    private fun localLayout(): Layout? = if (kind == VideoKind.NORMAL) null else layouts[layoutIdx].first

    @Suppress("DEPRECATION")
    private fun openVideo() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
        i.addCategory(Intent.CATEGORY_OPENABLE)
        i.type = "video/*"
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        startActivityForResult(i, 11)
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 11 && resultCode == RESULT_OK) {
            val u = data?.data ?: return
            try {
                contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (e: Exception) {
                // algunos proveedores no permiten acceso persistente
            }
            var name = "video"
            try {
                contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        val n = c.getString(0)
                        if (n != null) name = n
                    }
                }
            } catch (e: Exception) {
                // sin nombre
            }
            val i = Intent(this, PlayerActivity::class.java)
            i.data = u
            i.putExtra("name", name)
            i.putExtra("kind", kind.ordinal)
            localLayout()?.let { i.putExtra("layout", it.ordinal) }
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(i)
        }
    }
}
