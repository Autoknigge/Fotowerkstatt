package de.autoknigge.fotowerkstatt

import android.app.Dialog
import android.graphics.Bitmap
import android.graphics.Color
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
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.annotation.RequiresApi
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
        list = ListView(this).apply { divider = null; adapter = this@DupActivity.adapter }
        box.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        button = tileButton("", R.drawable.bg_tile_rot).apply {
            visibility = View.GONE
            setOnClickListener {
                trash.move(groups.flatMap { it.items }.filter { it.key in marked }.map { it.uri })
            }
        }
        box.addView(button, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        root.addView(box, LinearLayout.LayoutParams(-1, -1))
        setContentView(root)
        Ui.insets(root)
    }

    override fun onResume() {
        super.onResume()
        DupScanner.observers.add(observer)
        DupScanner.start(this)
        refresh()
    }

    override fun onPause() {
        DupScanner.observers.remove(observer)
        super.onPause()
    }

    private fun refresh() {
        status.text = DupScanner.error ?: when {
            DupScanner.running && !DupScanner.done -> DupScanner.progress + "\nDu kannst zurückgehen, die Suche läuft weiter."
            groups.isEmpty() && DupScanner.groups.isEmpty() -> "Keine Duplikate gefunden."
            else -> "${DupScanner.groups.size} Gruppen · Antippen: behalten/Korb · lange drücken: groß ansehen" +
                if (DupScanner.running) "\n${DupScanner.progress}" else ""
        }
        if (groups !== DupScanner.groups) {
            groups = DupScanner.groups
            adapter.notifyDataSetChanged()
        }
        updateButton()
    }

    private fun updateButton() {
        button.visibility = if (marked.isEmpty()) View.GONE else View.VISIBLE
        button.text = "${marked.size} Dateien in den Papierkorb"
    }

    private fun groupView(position: Int): View {
        val group = groups[position]
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(6), 0, dp(10)) }
        box.addView(label("${group.items.size} ${if (group.exact) "gleiche" else "ähnliche"}${if (group.items[0].video) " Videos" else ""}", 14f))
        val row = LinearLayout(this)
        group.items.forEach { m ->
            val cell = FrameLayout(this)
            val img = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; tag = m.key }
            val tag = TextView(this).apply { gravity = Gravity.CENTER; textSize = 13f; setTextColor(Color.WHITE) }
            fun paint() {
                val off = m.key in marked
                tag.text = (if (m.video) "▶ " else "") + if (off) "Korb" else "behalten"
                tag.setBackgroundColor(if (off) 0xFF962D23.toInt() else 0xFF20643C.toInt())
            }
            paint()
            cell.addView(img, FrameLayout.LayoutParams(-1, -1))
            cell.addView(tag, FrameLayout.LayoutParams(-1, dp(28), Gravity.BOTTOM))
            cell.setOnClickListener {
                if (!marked.remove(m.key)) marked.add(m.key)
                paint()
                updateButton()
            }
            cell.setOnLongClickListener { big(m); true }
            row.addView(cell, LinearLayout.LayoutParams(dp(112), dp(160)).apply { marginEnd = dp(6) })
            val cached = thumbs.get(m.key)
            if (cached != null) img.setImageBitmap(cached) else pool.execute {
                val b = try { contentResolver.loadThumbnail(m.uri, Size(dp(160), dp(200)), null) } catch (e: Throwable) { null }
                if (b != null) main.post { thumbs.put(m.key, b); img.setImageBitmap(b) }
            }
        }
        box.addView(HorizontalScrollView(this).apply { addView(row) })
        return box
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
        pool.shutdownNow()
        super.onDestroy()
    }
}
