package de.autoknigge.fotowerkstatt

import android.app.Dialog
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.util.Size
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import java.util.concurrent.Executors

/** Findet gleiche und sehr ähnliche Fotos; das beste je Gruppe wird zum Behalten vorgeschlagen. */
@RequiresApi(30)
class DupActivity : AppCompatActivity() {

    private val pool = Executors.newFixedThreadPool(4)
    private val main = Handler(Looper.getMainLooper())
    private val thumbs = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 8).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }

    private var groups: List<DupScanner.Group> = emptyList()
    private val marked get() = DupScanner.marked
    private val observer: () -> Unit = { refresh() }
    private lateinit var status: TextView
    private lateinit var list: ListView
    private lateinit var button: TextView
    private lateinit var stopButton: TextView
    private lateinit var adArea: LinearLayout
    private lateinit var adManager: AdManager
    private lateinit var trash: Trash

    private val adapter = object : BaseAdapter() {
        override fun getCount() = groups.size
        override fun getItem(position: Int) = groups[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View = groupView(position)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        trash = Trash(this) { moved -> afterTrash(moved) }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_screen)
            setPadding(dp(8), 0, dp(8), 0)
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        box.addView(label("‹  Duplikate", 20f).apply { setOnClickListener { finish() } })
        status = label("Suche …", 14f)
        box.addView(status)
        // Freie Fläche während der Suche: native Anzeige, mit Abstand zur Taste unten
        adArea = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val nativeBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        adArea.addView(nativeBox, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(24) })
        box.addView(ScrollView(this).apply { addView(adArea) },
            LinearLayout.LayoutParams(-1, 0, 1f).apply { bottomMargin = dp(24) })
        list = ListView(this).apply { divider = null; adapter = this@DupActivity.adapter }
        box.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        button = tileButton("", R.drawable.bg_tile_rot).apply {
            visibility = View.GONE
            setOnClickListener { overview() }
        }
        box.addView(button, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        stopButton = tileButton("", R.drawable.bg_tile_gruen).apply { visibility = View.GONE }
        box.addView(stopButton, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        root.addView(box, LinearLayout.LayoutParams(-1, 0, 1f))
        // Banner ganz unten, Platz fest reserviert
        val bannerBox = FrameLayout(this).apply { minimumHeight = dp(60) }
        root.addView(bannerBox, LinearLayout.LayoutParams(-1, -2))
        setContentView(root)
        Ui.insets(root)
        adManager = AdManager(this, bannerBox, null)
        adManager.start()
        if (!DupScanner.done) adManager.loadNative(nativeBox, 0xFFF4DE9C.toInt(), 0xFFF4DE9C.toInt(), 0xFF1C3226.toInt())
    }

    override fun onResume() {
        super.onResume()
        adManager.resume()
        DupScanner.observers.add(observer)
        DupScanner.start(this)
        refresh()
    }

    override fun onPause() {
        DupScanner.observers.remove(observer)
        adManager.pause()
        super.onPause()
    }

    private fun refresh() {
        val searching = DupScanner.running && !DupScanner.done
        status.text = DupScanner.error ?: when {
            searching -> "${DupScanner.progress}\n${DupScanner.found} Duplikate gefunden\nDu kannst zurückgehen, die Suche läuft weiter."
            DupScanner.groups.isEmpty() -> "Keine Duplikate gefunden." + partialText()
            else -> "${DupScanner.groups.size} Gruppen · Bild antippen: groß · Ordnername: Vorgabe" + partialText()
        }
        (adArea.parent as View).visibility = if (searching) View.VISIBLE else View.GONE
        list.visibility = if (searching) View.GONE else View.VISIBLE
        stopButton.visibility = if (searching || DupScanner.partial) View.VISIBLE else View.GONE
        stopButton.text = if (searching) "Beenden und Ergebnis ansehen" else "Weitersuchen"
        stopButton.setOnClickListener { if (searching) DupScanner.stop() else DupScanner.start(this, true) }
        if (groups !== DupScanner.groups) {
            groups = DupScanner.groups
            adapter.notifyDataSetChanged()
        }
        updateButton()
    }

    private fun partialText() = if (DupScanner.partial) "\nSuche vorzeitig beendet." else ""

    private fun updateButton() {
        button.visibility = if (marked.isEmpty() || (DupScanner.running && !DupScanner.done)) View.GONE else View.VISIBLE
        button.text = "Übersicht: ${files(marked.size)} entfernen …"
    }

    private fun files(n: Int) = if (n == 1) "1 Datei" else "$n Dateien"

    /** Ein Treffer: die Dateien untereinander, je Zeile Bild, Ordner, Datum, Größe und Wahl. */
    private fun groupView(position: Int): View {
        val group = groups[position]
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(10), 0, dp(10)) }
        box.addView(label("${group.items.size} ${if (group.exact) "gleiche" else "ähnliche"}${if (group.items[0].video) " Videos" else ""}", 14f))
        group.items.forEach { m ->
            val row = LinearLayout(this).apply {
                setPadding(dp(8), dp(8), dp(8), dp(8))
                background = GradientDrawable().apply { setColor(0xFF101E16.toInt()); cornerRadius = dp(10).toFloat() }
            }
            val img = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; tag = m.key }
            row.addView(img, LinearLayout.LayoutParams(dp(96), dp(96)))
            val text = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(10), 0, 0, 0) }
            val rule = when (m.dir) { in DupScanner.keepDirs -> "★ "; in DupScanner.dropDirs -> "▽ "; else -> "" }
            text.addView(label("$rule${m.folder}  ▾", 17f).apply {
                setPadding(0, 0, 0, dp(2))
                setOnClickListener { folderMenu(m) }
            })
            val date = android.text.format.DateFormat.getDateFormat(this).format(java.util.Date(m.date))
            text.addView(label((if (m.video) "▶ " else "") + date + " · " +
                android.text.format.Formatter.formatShortFileSize(this, m.size), 13f))
            val choice = TextView(this).apply {
                gravity = Gravity.CENTER; textSize = 14f; setTextColor(Color.WHITE)
                setPadding(dp(14), dp(6), dp(14), dp(6))
            }
            fun paint() {
                val off = m.key in marked
                choice.text = if (off) "Korb" else "behalten"
                choice.background = GradientDrawable().apply {
                    setColor(if (off) 0xFF962D23.toInt() else 0xFF20643C.toInt()); cornerRadius = dp(8).toFloat()
                }
            }
            paint()
            choice.setOnClickListener {
                if (!marked.remove(m.key)) marked.add(m.key)
                paint()
                updateButton()
            }
            text.addView(choice, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(6) })
            row.addView(text, LinearLayout.LayoutParams(0, -2, 1f))
            img.setOnClickListener { big(m) }
            box.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
            val cached = thumbs.get(m.key)
            if (cached != null) img.setImageBitmap(cached) else pool.execute {
                val b = try { contentResolver.loadThumbnail(m.uri, Size(dp(96), dp(96)), null) } catch (e: Throwable) { null }
                if (b != null) main.post { thumbs.put(m.key, b); img.setImageBitmap(b) }
            }
        }
        return box
    }

    private fun folderMenu(m: Media) {
        val options = arrayOf(
            "Alle Duplikate aus „${m.folder}“ entfernen",
            "Diesen Ordner immer behalten",
            "Keine Vorgabe"
        )
        val current = when (m.dir) { in DupScanner.dropDirs -> 0; in DupScanner.keepDirs -> 1; else -> 2 }
        AlertDialog.Builder(this).setTitle(m.dir.trimEnd('/'))
            .setSingleChoiceItems(options, current) { dialog, i ->
                dialog.dismiss()
                DupScanner.setRule(this, m.dir, when (i) { 0 -> -1; 1 -> 1; else -> 0 })
                adapter.notifyDataSetChanged()
                updateButton()
            }
            .setNegativeButton("Abbrechen", null).show()
    }

    /** Vor dem Löschen: je Ordner die Anzahl, mit Haken zum Herausnehmen. */
    private fun overview() {
        val all = DupScanner.groups.flatMap { it.items }
        val byDir = all.groupBy { it.dir }.values.sortedByDescending { l -> l.count { it.key in marked } }
        val names = byDir.groupingBy { it[0].folder }.eachCount()
        val off = HashSet<String>() // abgewählte Ordner
        fun chosen() = all.filter { it.key in marked && it.dir !in off }

        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), dp(8)) }
        fun line(text: String) = TextView(this).apply { this.text = text; textSize = 14f; setPadding(0, dp(6), 0, dp(6)) }
        box.addView(line("Haken weg = Ordner bleibt unberührt."))
        val lost = DupScanner.groups.count { g -> g.items.all { it.key in marked } }
        if (lost > 0) box.addView(line("Achtung: Bei $lost Treffern sind alle Kopien markiert, davon bliebe nichts.").apply {
            setTextColor(0xFFD32F2F.toInt())
        })
        var update = {}
        byDir.forEach { list ->
            val m = list[0]
            val name = if ((names[m.folder] ?: 0) > 1) m.dir.trimEnd('/') else m.folder
            val n = list.count { it.key in marked }
            if (n == 0) {
                box.addView(line(name + if (m.dir in DupScanner.keepDirs) " ★ · immer behalten" else " · ${list.size} bleiben"))
            } else {
                box.addView(CheckBox(this).apply {
                    text = "$name · $n entfernen"
                    textSize = 16f
                    isChecked = true
                    setOnCheckedChangeListener { _, on ->
                        if (on) off.remove(m.dir) else off.add(m.dir)
                        update()
                    }
                })
            }
        }
        val dialog = AlertDialog.Builder(this).setTitle("Übersicht")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Entfernen") { _, _ ->
                val uris = chosen().map { it.uri }
                if (uris.isNotEmpty()) trash.move(uris)
            }
            .setNegativeButton("Abbrechen", null)
            .show()
        update = {
            val n = chosen().size
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).apply {
                text = "${files(n)} in den Papierkorb"
                isEnabled = n > 0
            }
        }
        update()
    }

    private fun big(m: Media) {
        val d = Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val img = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER; setOnClickListener { d.dismiss() } }
        d.setContentView(img)
        d.show()
        val dm = resources.displayMetrics
        pool.execute {
            val b = try { contentResolver.loadThumbnail(m.uri, Size(dm.widthPixels, dm.heightPixels), null) } catch (e: Throwable) { null }
            main.post { img.setImageBitmap(b) }
        }
    }

    private fun afterTrash(moved: List<Uri>) {
        DupScanner.remove(moved.map { it.toString() }.toSet())
        refresh()
    }

    override fun onDestroy() {
        adManager.destroy()
        pool.shutdownNow()
        super.onDestroy()
    }
}
