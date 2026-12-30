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
import java.security.MessageDigest
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max

/** Findet gleiche und sehr ähnliche Fotos; das beste je Gruppe wird zum Behalten vorgeschlagen. */
@RequiresApi(30)
class DupActivity : AppCompatActivity() {

    private class Print(val media: Media, val hash: Long, val gray: IntArray)
    private class Group(val items: List<Media>, val exact: Boolean)

    private val worker = Executors.newSingleThreadExecutor()
    private val pool = Executors.newFixedThreadPool(4)
    private val main = Handler(Looper.getMainLooper())
    private val thumbs = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 8).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }

    private var groups = ArrayList<Group>()
    private val marked = HashSet<String>()
    private lateinit var status: TextView
    private lateinit var list: ListView
    private lateinit var button: TextView
    private lateinit var trash: Trash
    @Volatile private var stopped = false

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
        worker.execute {
            try { search() } catch (e: Throwable) {
                if (!stopped) main.post { status.text = "Suche abgebrochen: ${e.message}" }
            }
        }
    }

    private fun search() {
        val all = MediaLib.load(this, false)
        val prints = ArrayList<Print>(all.size)
        var done = 0
        for (chunk in all.chunked(40)) {
            if (stopped) return
            pool.invokeAll(chunk.map { m -> Callable { print(m) } }).forEach { f -> f.get()?.let { prints.add(it) } }
            done += chunk.size
            val text = "Vergleiche $done von ${all.size} Fotos …"
            main.post { status.text = text }
        }

        val parent = IntArray(prints.size) { it }
        fun find(i: Int): Int {
            var x = i
            while (parent[x] != x) { parent[x] = parent[parent[x]]; x = parent[x] }
            return x
        }
        fun join(a: Int, b: Int) { parent[find(a)] = find(b) }

        // 1) Byte-gleiche Kopien: erst gleiche Größe, dann Prüfsumme.
        val checksum = HashMap<Int, String>()
        prints.indices.groupBy { prints[it].media.size }.values.filter { it.size > 1 && prints[it[0]].media.size > 0 }.forEach { same ->
            if (stopped) return
            same.forEach { i -> md5(prints[i].media.uri)?.let { checksum[i] = it } }
            same.filter { it in checksum }.groupBy { checksum[it] }.values.forEach { g -> g.drop(1).forEach { join(g[0], it) } }
        }
        // 2) Serienfotos: kurz nacheinander aufgenommen und sehr ähnlich. (Liste ist nach Zeit sortiert.)
        for (i in prints.indices) {
            var j = i + 1
            while (j < prints.size && prints[i].media.date - prints[j].media.date <= 60_000) {
                if (similar(prints[i], prints[j], 10, 14)) join(i, j)
                j++
            }
        }
        // 3) Neu gespeicherte Kopien (z. B. verschickt): fast identisches Bild, egal wann.
        prints.indices.groupBy { prints[it].hash }.values.filter { it.size in 2..200 }.forEach { g ->
            for (a in g.indices) for (b in a + 1 until g.size) {
                if (similar(prints[g[a]], prints[g[b]], 0, 3)) join(g[a], g[b])
            }
        }

        val result = prints.indices.groupBy { find(it) }.values.filter { it.size > 1 }.map { g ->
            val exact = g.all { it in checksum } && g.map { checksum[it] }.toSet().size == 1
            val scored = g.map { prints[it].media to if (exact) 0.0 else sharpness(prints[it].media) }
            val sharpest = max(1.0, scored.maxOf { it.second })
            val largest = max(1.0, scored.maxOf { it.first.width.toDouble() * it.first.height })
            val sorted = scored.sortedByDescending { (m, s) -> s / sharpest + m.width.toDouble() * m.height / largest }
            Group(sorted.map { it.first }, exact)
        }.sortedByDescending { it.items.maxOf { m -> m.date } }

        main.post {
            if (isDestroyed) return@post
            groups = ArrayList(result)
            result.forEach { g -> g.items.drop(1).forEach { marked.add(it.key) } }
            refresh()
        }
    }

    private fun print(m: Media): Print? = try {
        val thumb = contentResolver.loadThumbnail(m.uri, Size(128, 128), null)
        val small = Bitmap.createScaledBitmap(thumb, 9, 8, true)
        var hash = 0L
        var bit = 0
        for (y in 0 until 8) for (x in 0 until 8) {
            if (lum(small.getPixel(x, y)) > lum(small.getPixel(x + 1, y))) hash = hash or (1L shl bit)
            bit++
        }
        val g = Bitmap.createScaledBitmap(thumb, 16, 16, true)
        val gray = IntArray(256) { lum(g.getPixel(it % 16, it / 16)) }
        Print(m, hash, gray)
    } catch (e: Throwable) { null }

    private fun lum(c: Int) = (Color.red(c) * 30 + Color.green(c) * 59 + Color.blue(c) * 11) / 100

    private fun similar(a: Print, b: Print, maxBits: Int, maxDiff: Int): Boolean {
        if (java.lang.Long.bitCount(a.hash xor b.hash) > maxBits) return false
        val ra = a.media.width.toFloat() / max(1, a.media.height)
        val rb = b.media.width.toFloat() / max(1, b.media.height)
        if (abs(ra - rb) > 0.03f * max(ra, rb)) return false
        var sum = 0
        for (i in 0 until 256) sum += abs(a.gray[i] - b.gray[i])
        return sum / 256 <= maxDiff
    }

    /** Stärke der Kanten: je höher, desto schärfer. */
    private fun sharpness(m: Media): Double = try {
        val b = contentResolver.loadThumbnail(m.uri, Size(384, 384), null)
        val w = b.width
        val h = b.height
        val px = IntArray(w * h)
        b.getPixels(px, 0, w, 0, 0, w, h)
        val g = IntArray(w * h) { lum(px[it]) }
        var sum = 0.0
        for (y in 1 until h - 1) for (x in 1 until w - 1) {
            val i = y * w + x
            val l = 4 * g[i] - g[i - 1] - g[i + 1] - g[i - w] - g[i + w]
            sum += (l * l).toDouble()
        }
        sum / max(1, (w - 2) * (h - 2))
    } catch (e: Throwable) { 0.0 }

    private fun md5(uri: Uri): String? = try {
        val d = MessageDigest.getInstance("MD5")
        contentResolver.openInputStream(uri)!!.use { s ->
            val buf = ByteArray(65536)
            while (true) {
                val n = s.read(buf)
                if (n < 0) break
                d.update(buf, 0, n)
            }
        }
        d.digest().joinToString("") { "%02x".format(it) }
    } catch (e: Throwable) { null }

    private fun refresh() {
        status.text = if (groups.isEmpty()) "Keine Duplikate gefunden."
        else "${groups.size} Gruppen · Antippen: behalten/Korb · lange drücken: groß ansehen"
        adapter.notifyDataSetChanged()
        updateButton()
    }

    private fun updateButton() {
        button.visibility = if (marked.isEmpty()) View.GONE else View.VISIBLE
        button.text = "${marked.size} Bilder in den Papierkorb"
    }

    private fun groupView(position: Int): View {
        val group = groups[position]
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(6), 0, dp(10)) }
        box.addView(label("${group.items.size} ${if (group.exact) "gleiche" else "ähnliche"}", 14f))
        val row = LinearLayout(this)
        group.items.forEach { m ->
            val cell = FrameLayout(this)
            val img = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; tag = m.key }
            val tag = TextView(this).apply { gravity = Gravity.CENTER; textSize = 13f; setTextColor(Color.WHITE) }
            fun paint() {
                val off = m.key in marked
                tag.text = if (off) "Korb" else "behalten"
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
        val gone = moved.map { it.toString() }.toSet()
        if (gone.isEmpty()) return
        marked.removeAll(gone)
        groups = ArrayList(groups.map { g -> Group(g.items.filter { it.key !in gone }, g.exact) }.filter { it.items.size > 1 })
        val visible = groups.flatMap { g -> g.items.map { it.key } }.toSet()
        marked.retainAll(visible)
        refresh()
    }

    override fun onDestroy() {
        stopped = true
        worker.shutdownNow()
        pool.shutdownNow()
        super.onDestroy()
    }
}
