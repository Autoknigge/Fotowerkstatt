package de.autoknigge.fotowerkstatt

import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import java.io.BufferedOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/** Foto bearbeiten: Anpassen, Filter, Text, Sticker, Zeichnen, Drehen, Rahmen, Größe. */
class EditActivity : AppCompatActivity() {

    private val toolNames = listOf("Anpassen", "Text", "Sticker", "Zeichnen", "Drehen", "Rahmen", "Größe")
    private val emojis = listOf(
        "😀", "😍", "😂", "😎", "🥳", "❤️", "🔥", "⭐", "👍", "🎉", "🌸", "🌈", "☀️", "🌙", "🎈", "🎂",
        "🐶", "🐱", "🦋", "🍕", "✅", "❌", "❗", "💯"
    )
    private val colors = listOf(
        0xFFE53935.toInt(), 0xFFFFEB3B.toInt(), 0xFFFFFFFF.toInt(), 0xFF111111.toInt(),
        0xFF1E88E5.toInt(), 0xFF43A047.toInt(), 0xFFD4AF37.toInt()
    )
    private val frameColors = listOf(
        0xFFFFFFFF.toInt(), 0xFF111111.toInt(), 0xFFF3EFE0.toInt(), 0xFFD4AF37.toInt(), 0xFF1F4D3A.toInt(), 0xFFA63D2F.toInt()
    )
    private val sizeOptions = listOf("Original" to 0, "2560" to 2560, "1920" to 1920, "1280" to 1280, "1080" to 1080, "720" to 720)
    private val qualityOptions = listOf("Hoch" to 92, "Mittel" to 80, "Klein" to 60)

    private lateinit var adManager: AdManager
    private lateinit var view: EditView
    private lateinit var panel: LinearLayout
    private val worker = Executors.newSingleThreadExecutor()

    private val st = EditState()
    private var srcUri: Uri? = null
    private var preview: Bitmap? = null
    private var baseBmp: Bitmap? = null
    private var tool = 0
    private var sizeIndex = 0
    private var qualityIndex = 1
    private var busy = false
    private val toolViews = ArrayList<TextView>()

    private val picker = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) load(uri) else if (preview == null) finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_edit)
        Ui.insets(findViewById(R.id.root))

        view = findViewById(R.id.editView)
        panel = findViewById(R.id.panel)
        view.state = st
        view.onOverlay = { overlay() }
        view.onBase = { rebase() }
        view.onSelect = { if (tool == 1 || tool == 2) showTool(tool) }
        findViewById<View>(R.id.btnBack).setOnClickListener { finish() }
        findViewById<View>(R.id.btnNew).setOnClickListener { pick() }
        findViewById<View>(R.id.btnSave).setOnClickListener { save() }

        val box = findViewById<LinearLayout>(R.id.llTools)
        toolNames.forEachIndexed { i, n ->
            val c = chip(n)
            c.setOnClickListener { showTool(i) }
            box.addView(c)
            toolViews.add(c)
        }

        adManager = AdManager(this, findViewById<FrameLayout>(R.id.adContainer), null)
        Intro.run(this) { adManager.start() }

        showTool(0)
        if (savedInstanceState == null) pick()
    }

    override fun onPause() { adManager.pause(); super.onPause() }
    override fun onResume() { super.onResume(); adManager.resume() }
    override fun onDestroy() {
        adManager.destroy()
        worker.shutdown()
        super.onDestroy()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private fun pick() { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }

    // ---------- Laden / Rendern ----------

    private fun load(uri: Uri) {
        worker.execute {
            val bmp = try { Photos.loadOriented(this, uri, 1280) } catch (e: Exception) { null } catch (e: OutOfMemoryError) { null }
            runOnUiThread {
                if (bmp == null) {
                    Toast.makeText(this, "Das Foto konnte nicht geladen werden.", Toast.LENGTH_LONG).show()
                    if (preview == null) finish()
                } else {
                    srcUri = uri
                    preview = bmp
                    st.rot = 0; st.flip = false; st.angle = 0f; st.bright = 0; st.contrast = 0; st.sat = 0; st.filter = 0
                    st.frame = 0f; st.radius = 0f
                    st.texts.clear(); st.stickers.clear(); st.strokes.clear(); st.pix.clear(); st.undo.clear()
                    view.selText = -1; view.selSticker = -1
                    view.resetView()
                    showTool(tool)
                    rebase()
                }
            }
        }
    }

    private fun rebase() {
        val p = preview ?: return
        try {
            baseBmp?.recycle()
            baseBmp = EditRender.base(p, st)
            overlay()
        } catch (e: OutOfMemoryError) {
            Toast.makeText(this, "Zu wenig Speicher für die Vorschau.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun overlay() {
        val b = baseBmp ?: return
        try {
            view.setBitmap(EditRender.withOverlays(this, b, st))
        } catch (e: OutOfMemoryError) {
            Toast.makeText(this, "Zu wenig Speicher für die Vorschau.", Toast.LENGTH_SHORT).show()
        }
    }

    // ---------- Bedienelemente ----------

    private fun chip(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 14f
        gravity = Gravity.CENTER
        setPadding(dp(14), dp(8), dp(14), dp(8))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { marginEnd = dp(8) }
        isClickable = true
        styleChip(this, false)
    }

    private fun styleChip(tv: TextView, selected: Boolean) {
        tv.setBackgroundResource(if (selected) R.drawable.bg_chip_sel else R.drawable.bg_chip)
        tv.setTextColor(if (selected) 0xFF2E2108.toInt() else 0xFFF3EFE0.toInt())
    }

    private fun scrollRow(): LinearLayout {
        val h = HorizontalScrollView(this)
        h.isHorizontalScrollBarEnabled = false
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(dp(14), dp(4), dp(6), dp(4))
        h.addView(row)
        panel.addView(h)
        return row
    }

    private fun chipRow(labels: List<String>, current: Int, typefaces: Boolean = false, onSel: (Int) -> Unit) {
        val row = scrollRow()
        val views = ArrayList<TextView>()
        labels.forEachIndexed { i, l ->
            val c = chip(l)
            if (typefaces) c.typeface = Fonts.face(this, i)
            styleChip(c, i == current)
            c.setOnClickListener {
                onSel(i)
                views.forEachIndexed { idx, v -> styleChip(v, idx == i) }
            }
            row.addView(c)
            views.add(c)
        }
    }

    private fun actionRow(vararg actions: Pair<String, () -> Unit>) {
        val row = scrollRow()
        for ((l, a) in actions) {
            val c = chip(l)
            c.setOnClickListener { a() }
            row.addView(c)
        }
    }

    private fun dotBackground(color: Int, selected: Boolean) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
        setStroke(if (selected) dp(3) else dp(1), if (selected) 0xFFD9B954.toInt() else 0x88FFFFFF.toInt())
    }

    private fun dotRow(list: List<Int>, current: Int, onSel: (Int) -> Unit) {
        val row = scrollRow()
        val views = ArrayList<View>()
        list.forEachIndexed { i, col ->
            val v = View(this)
            v.layoutParams = LinearLayout.LayoutParams(dp(34), dp(34)).apply { marginEnd = dp(10) }
            v.background = dotBackground(col, i == current)
            v.setOnClickListener {
                onSel(i)
                views.forEachIndexed { idx, d -> d.background = dotBackground(list[idx], idx == i) }
            }
            row.addView(v)
            views.add(v)
        }
    }

    private fun label(text: String): TextView = TextView(this).apply {
        this.text = text
        setTextColor(0xFFD4AF37.toInt())
        textSize = 13f
        setPadding(dp(14), dp(4), dp(14), 0)
        panel.addView(this)
    }

    /** Schieberegler: Wert min..max, onChange mit dem Wert. */
    private fun seek(title: String, min: Int, max: Int, value: Int, fmt: (Int) -> String = { it.toString() }, onChange: (Int) -> Unit) {
        val tv = label("$title: ${fmt(value)}")
        val sb = SeekBar(this)
        sb.max = max - min
        sb.progress = value - min
        sb.setPadding(dp(22), dp(2), dp(22), dp(2))
        sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                val v = p + min
                tv.text = "$title: ${fmt(v)}"
                if (fromUser) onChange(v)
            }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })
        panel.addView(sb)
    }

    private fun hint(text: String) {
        val tv = TextView(this)
        tv.text = text
        tv.setTextColor(0xFFCFC38E.toInt())
        tv.textSize = 12f
        tv.setPadding(dp(14), dp(2), dp(14), dp(2))
        panel.addView(tv)
    }

    // ---------- Werkzeuge ----------

    private fun showTool(i: Int) {
        tool = i
        toolViews.forEachIndexed { idx, v -> styleChip(v, idx == i) }
        view.tool = when (i) { 1 -> EditView.T_TEXT; 2 -> EditView.T_STICKER; 3 -> EditView.T_DRAW; else -> EditView.T_NONE }
        panel.removeAllViews()
        when (i) {
            0 -> panelAdjust()
            1 -> panelText()
            2 -> panelSticker()
            3 -> panelDraw()
            4 -> panelRotate()
            5 -> panelFrame()
            else -> panelSize()
        }
        view.invalidate()
    }

    private fun panelAdjust() {
        chipRow(EditRender.filterNames, st.filter) { st.filter = it; rebase() }
        seek("Helligkeit", -100, 100, st.bright) { st.bright = it; rebase() }
        seek("Kontrast", -100, 100, st.contrast) { st.contrast = it; rebase() }
        seek("Sättigung", -100, 100, st.sat) { st.sat = it; rebase() }
    }

    private fun selectedText(): TextLayer? = st.texts.getOrNull(view.selText)

    private fun panelText() {
        actionRow(
            "＋ Text" to {
                st.texts.add(TextLayer("Text", 0.5f, 0.5f))
                view.selText = st.texts.size - 1
                overlay(); showTool(1)
            },
            "🗑 Löschen" to {
                val t = selectedText()
                if (t != null) { st.texts.remove(t); view.selText = st.texts.size - 1; overlay(); showTool(1) }
            }
        )
        val t = selectedText()
        if (t == null) {
            hint("Mit „＋ Text“ einen Text anlegen. Text ziehen = verschieben, mit zwei Fingern auf dem Text = Größe. Mit zwei Fingern neben dem Text zoomst du das Foto.")
            return
        }
        val et = EditText(this)
        et.setText(t.text)
        et.setTextColor(0xFFF8E7A4.toInt())
        et.setHintTextColor(0xFFCFC38E.toInt())
        et.hint = "Text"
        et.textSize = 15f
        et.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        et.maxLines = 3
        et.setBackgroundResource(R.drawable.bg_chip)
        et.setPadding(dp(12), dp(8), dp(12), dp(8))
        et.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(dp(14), dp(4), dp(14), dp(4)) }
        et.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { t.text = s?.toString().orEmpty(); overlay() }
        })
        panel.addView(et)
        chipRow(Fonts.names, t.font, typefaces = true) { t.font = it; overlay() }
        chipRow(TextDraw.styleNames, t.style) { t.style = it; overlay() }
        seek("Größe", 2, 30, (t.size * 100).toInt().coerceIn(2, 30)) { t.size = it / 100f; overlay() }
    }

    private fun panelSticker() {
        val row = scrollRow()
        for (e in emojis) {
            val c = chip(e)
            c.textSize = 22f
            c.setOnClickListener {
                st.stickers.add(Sticker(e))
                view.selSticker = st.stickers.size - 1
                overlay(); showTool(2)
            }
            row.addView(c)
        }
        actionRow("🗑 Löschen" to {
            val s = st.stickers.getOrNull(view.selSticker)
            if (s != null) { st.stickers.remove(s); view.selSticker = st.stickers.size - 1; overlay(); showTool(2) }
        })
        val s = st.stickers.getOrNull(view.selSticker)
        if (s != null) seek("Größe", 4, 80, (s.size * 100).toInt().coerceIn(4, 80)) { s.size = it / 100f; overlay() }
        else hint("Sticker antippen zum Einfügen. Ziehen = verschieben, zwei Finger = Größe.")
    }

    private fun panelDraw() {
        chipRow(listOf("Stift", "Pfeil", "Kreis", "Rechteck", "Verpixeln"), view.drawKind) { view.drawKind = it }
        dotRow(colors, colors.indexOf(view.drawColor).coerceAtLeast(0)) { view.drawColor = colors[it] }
        seek("Strichstärke", 2, 30, (view.drawWidth * 1000).toInt().coerceIn(2, 30)) { view.drawWidth = it / 1000f }
        actionRow("↶ Rückgängig" to {
            val last = st.undo.removeLastOrNull()
            when (last) {
                is Stroke -> { st.strokes.remove(last); overlay() }
                is Pix -> { st.pix.remove(last); rebase() }
            }
        })
        hint("Ein Finger zeichnet, zwei Finger zoomen das Foto. „Verpixeln“: Rechteck aufziehen.")
    }

    private fun panelRotate() {
        actionRow(
            "⟳ 90° drehen" to { st.rot = (st.rot + 1) % 4; rebase() },
            "⇋ Spiegeln" to { st.flip = !st.flip; rebase() },
            "Zurücksetzen" to { st.rot = 0; st.flip = false; st.angle = 0f; rebase(); showTool(4) }
        )
        seek("Gerade richten", -150, 150, (st.angle * 10).toInt(), { String.format(Locale.GERMANY, "%.1f°", it / 10f) }) {
            st.angle = it / 10f; rebase()
        }
        hint("Hinweis: Texte, Zeichnungen und Sticker bleiben an ihrer Stelle im Bild.")
    }

    private fun panelFrame() {
        seek("Rahmen", 0, 100, (st.frame * 1000).toInt(), { "${it / 10f}%" }) { st.frame = it / 1000f; rebase() }
        dotRow(frameColors, frameColors.indexOf(st.frameColor).coerceAtLeast(0)) { st.frameColor = frameColors[it]; rebase() }
        seek("Abgerundete Ecken", 0, 200, (st.radius * 1000).toInt(), { "${it / 10f}%" }) { st.radius = it / 1000f; rebase() }
        hint("Mit runden Ecken wird als PNG mit durchsichtigen Ecken gespeichert.")
    }

    private fun panelSize() {
        label("Längste Seite in Pixeln (beim Speichern)")
        chipRow(sizeOptions.map { it.first }, sizeIndex) { sizeIndex = it }
        label("Qualität")
        chipRow(qualityOptions.map { it.first }, qualityIndex) { qualityIndex = it }
        hint("Kleinere Größe und Qualität = kleinere Datei, z. B. für WhatsApp oder E-Mail.")
    }

    // ---------- Speichern ----------

    private fun save() {
        val uri = srcUri
        if (busy || uri == null) return
        busy = true
        Toast.makeText(this, "Speichere …", Toast.LENGTH_SHORT).show()
        val maxSide = sizeOptions[sizeIndex].second
        val quality = qualityOptions[qualityIndex].second
        val png = st.radius > 0f
        worker.execute {
            val result = try {
                var src: Bitmap? = null
                try { src = Photos.loadOriented(this, uri, 3000) } catch (e: OutOfMemoryError) {}
                if (src == null) src = Photos.loadOriented(this, uri, 1800)
                    ?: throw IllegalStateException("Foto konnte nicht geladen werden.")
                val out = EditRender.finalImage(this, src, st, maxSide)
                src.recycle()
                try { Result.success(write(out, png, quality) to png) } finally { out.recycle() }
            } catch (t: Throwable) {
                Result.failure(t)
            }
            runOnUiThread {
                busy = false
                result
                    .onSuccess { showDone(it.first, it.second) }
                    .onFailure {
                        Toast.makeText(this, "Speichern fehlgeschlagen: ${it.message ?: "unbekannter Fehler"}", Toast.LENGTH_LONG).show()
                    }
            }
        }
    }

    private fun write(bmp: Bitmap, png: Boolean, quality: Int): Uri {
        val ext = if (png) ".png" else ".jpg"
        val name = "Foto_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.GERMANY).format(Date()) + ext
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, if (png) "image/png" else "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Profi Fotowerkstatt")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val resolver = contentResolver
        val target = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("Datei konnte nicht angelegt werden.")
        try {
            val stream = resolver.openOutputStream(target) ?: throw IllegalStateException("Datei konnte nicht geschrieben werden.")
            BufferedOutputStream(stream, 64 * 1024).use {
                if (png) bmp.compress(Bitmap.CompressFormat.PNG, 100, it)
                else {
                    // JPEG kennt keine Transparenz: auf Weiß setzen
                    val flat = Bitmap.createBitmap(bmp.width, bmp.height, Bitmap.Config.ARGB_8888)
                    val c = android.graphics.Canvas(flat)
                    c.drawColor(0xFFFFFFFF.toInt())
                    c.drawBitmap(bmp, 0f, 0f, null)
                    flat.compress(Bitmap.CompressFormat.JPEG, quality, it)
                    flat.recycle()
                }
            }
            resolver.update(target, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            return target
        } catch (t: Throwable) {
            try { resolver.delete(target, null, null) } catch (ignored: Exception) {}
            throw t
        }
    }

    private fun showDone(uri: Uri, png: Boolean) {
        AlertDialog.Builder(this)
            .setTitle("Foto gespeichert")
            .setMessage("Du findest es in „Bilder“ im Ordner „Profi Fotowerkstatt“.")
            .setPositiveButton("Teilen") { _, _ ->
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = if (png) "image/png" else "image/jpeg"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(send, "Foto teilen"))
            }
            .setNegativeButton("Schließen", null)
            .show()
    }
}
