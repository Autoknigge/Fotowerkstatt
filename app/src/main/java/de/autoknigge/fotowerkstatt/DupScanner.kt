package de.autoknigge.fotowerkstatt

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Size
import androidx.annotation.RequiresApi
import java.security.MessageDigest
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max

/**
 * Duplikatsuche, die weiterläuft, während man in der App etwas anderes macht.
 * Ergebnis und Auswahl bleiben erhalten, solange die App nicht beendet wird.
 */
@RequiresApi(30)
object DupScanner {
    class Group(val items: List<Media>, val exact: Boolean)
    private class Print(val media: Media, val hash: Long, val gray: IntArray)

    private val worker = Executors.newSingleThreadExecutor()
    private val pool = Executors.newFixedThreadPool(3)
    private val main = Handler(Looper.getMainLooper())
    private val cache = ConcurrentHashMap<String, Print>()
    private val sums = ConcurrentHashMap<String, String>()
    private var scanned: Set<String> = emptySet()
    @Volatile private var cancel = false
    private val sharp = ConcurrentHashMap<String, Double>()
    var found = 0 // bisher gefundene Duplikate
        private set
    var partial = false // Suche wurde vorzeitig beendet
        private set
    private val seen = HashSet<String>()

    // Nur im Haupt-Thread lesen und ändern
    var groups: List<Group> = emptyList()
        private set
    val marked = HashSet<String>()
    var running = false
        private set
    var done = false
        private set
    var progress = ""
        private set
    var error: String? = null
        private set
    val observers = LinkedHashSet<() -> Unit>()

    // Ordner-Vorgaben, dauerhaft gespeichert
    val keepDirs = HashSet<String>() // immer behalten
    val dropDirs = HashSet<String>() // Duplikate hier entfernen

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("aufraeumen", Context.MODE_PRIVATE)

    private fun loadRules(ctx: Context) {
        keepDirs.clear(); keepDirs.addAll(prefs(ctx).getStringSet("vorrang", emptySet()) ?: emptySet())
        dropDirs.clear(); dropDirs.addAll(prefs(ctx).getStringSet("nachrang", emptySet()) ?: emptySet())
    }

    /** rule: 1 = immer behalten, -1 = Duplikate entfernen, 0 = keine Vorgabe */
    fun setRule(ctx: Context, dir: String, rule: Int) {
        keepDirs.remove(dir); dropDirs.remove(dir)
        if (rule > 0) keepDirs.add(dir)
        if (rule < 0) dropDirs.add(dir)
        prefs(ctx).edit().putStringSet("vorrang", HashSet(keepDirs)).putStringSet("nachrang", HashSet(dropDirs)).apply()
        groups.filter { g -> g.items.any { it.dir == dir } }.forEach { apply(it) }
        publish()
    }

    /** Vorschlag je Treffer (Liste: bestes Bild zuerst). Mindestens eine Datei bleibt immer. */
    private fun apply(g: Group) {
        g.items.forEach { marked.remove(it.key) }
        val kept = g.items.filter { it.dir in keepDirs }
        if (kept.isNotEmpty()) {
            g.items.filter { it.dir !in keepDirs }.forEach { marked.add(it.key) }
        } else {
            val stays = g.items.firstOrNull { it.dir !in dropDirs } ?: g.items.first()
            g.items.filter { it.key != stays.key }.forEach { marked.add(it.key) }
        }
    }

    private fun publish() = observers.toList().forEach { it() }

    private fun id(m: Media) = "${m.key}:${m.size}"

    /** Beendet die Suche; das bisher Gefundene bleibt. */
    fun stop() {
        cancel = true
        progress = "Wird beendet …"
        publish()
    }

    /**
     * Sucht neu, wenn es neue Dateien gibt; sonst werden nur gelöschte aussortiert.
     * Nach „Beenden“ wird erst mit [resume] weitergesucht.
     */
    fun start(context: Context, resume: Boolean = false) {
        if (running) return
        val ctx = context.applicationContext
        loadRules(ctx)
        running = true
        cancel = false
        error = null
        if (resume) { done = false; partial = false }
        if (!done) { found = 0; progress = "Suche …" }
        publish()
        worker.execute {
            try {
                val all = MediaLib.load(ctx, true)
                val keys = all.mapTo(HashSet()) { it.key }
                if (done && (partial || scanned.containsAll(keys))) {
                    main.post {
                        remove(groups.flatMap { g -> g.items.map { it.key } }.filter { it !in keys }.toSet())
                        running = false
                        publish()
                    }
                } else {
                    val (result, stopped) = search(ctx, all)
                    main.post {
                        scanned = keys
                        show(result)
                        partial = stopped
                        done = true
                        running = false
                        publish()
                    }
                }
            } catch (e: Throwable) {
                main.post { running = false; error = "Suche abgebrochen: ${e.message}"; publish() }
            }
        }
    }

    private fun show(result: List<Group>) {
        groups = result
        // Bereits gesehene Treffer behalten die Auswahl des Nutzers
        result.forEach { g ->
            var fresh = false
            g.items.forEach { if (seen.add(it.key)) fresh = true }
            if (fresh) apply(g)
        }
        marked.retainAll(result.flatMapTo(HashSet()) { g -> g.items.map { it.key } })
    }

    fun remove(gone: Set<String>) {
        if (gone.isEmpty()) return
        groups = groups.map { g -> Group(g.items.filter { it.key !in gone }, g.exact) }.filter { it.items.size > 1 }
        marked.retainAll(groups.flatMapTo(HashSet()) { g -> g.items.map { it.key } })
    }

    private fun search(ctx: Context, all: List<Media>): Pair<List<Group>, Boolean> {
        val prints = ArrayList<Print>(all.size)
        var done = 0
        var counted = 0L
        for (chunk in all.chunked(40)) {
            if (cancel) break
            pool.invokeAll(chunk.map { m -> Callable { cache[id(m)] ?: print(ctx, m)?.also { cache[id(m)] = it } } })
                .forEach { f -> f.get()?.let { prints.add(it) } }
            done += chunk.size
            val text = "Vergleiche $done von ${all.size} …"
            // Zwischenstand höchstens alle 3 Sekunden neu zählen
            val now = System.currentTimeMillis()
            val count = if (now - counted > 3000) {
                counted = now
                cluster(ctx, prints).first.sumOf { it.size - 1 }
            } else null
            main.post {
                if (count != null) found = count
                if (!cancel) progress = text
                publish()
            }
        }
        val stopped = cancel && done < all.size
        val (clusters, checksum) = cluster(ctx, prints)
        val total = clusters.sumOf { it.size - 1 }
        main.post { found = total }
        return build(ctx, prints, clusters, checksum) to stopped
    }

    private fun cluster(ctx: Context, prints: List<Print>): Pair<List<List<Int>>, Map<Int, String>> {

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
            same.forEach { i ->
                val m = prints[i].media
                (sums[id(m)] ?: md5(ctx, m.uri)?.also { sums[id(m)] = it })?.let { checksum[i] = it }
            }
            same.filter { it in checksum }.groupBy { checksum[it] }.values.forEach { g -> g.drop(1).forEach { join(g[0], it) } }
        }
        // 2) Serienfotos: kurz nacheinander aufgenommen und sehr ähnlich. (Liste ist nach Zeit sortiert.)
        for (i in prints.indices) {
            if (prints[i].media.video) continue // verschiedene Clips sehen sich oft ähnlich
            var j = i + 1
            while (j < prints.size && prints[i].media.date - prints[j].media.date <= 60_000) {
                if (!prints[j].media.video && similar(prints[i], prints[j], 10, 14)) join(i, j)
                j++
            }
        }
        // 3) Neu gespeicherte Kopien (z. B. verschickt): fast identisches Bild, egal wann.
        prints.indices.filter { !prints[it].media.video }.groupBy { prints[it].hash }.values.filter { it.size in 2..200 }.forEach { g ->
            for (a in g.indices) for (b in a + 1 until g.size) {
                if (similar(prints[g[a]], prints[g[b]], 0, 3)) join(g[a], g[b])
            }
        }

        // 4) Neu gespeicherte Videos: gleiche Länge und fast gleiches Vorschaubild.
        val videos = prints.indices.filter { prints[it].media.video && prints[it].media.duration > 0 }
            .sortedBy { prints[it].media.duration }
        for (a in videos.indices) {
            var b = a + 1
            while (b < videos.size && prints[videos[b]].media.duration - prints[videos[a]].media.duration <= 500) {
                if (similar(prints[videos[a]], prints[videos[b]], 4, 6)) join(videos[a], videos[b])
                b++
            }
        }

        return prints.indices.groupBy { find(it) }.values.filter { it.size > 1 } to checksum
    }

    private fun build(ctx: Context, prints: List<Print>, clusters: List<List<Int>>, checksum: Map<Int, String>): List<Group> =
        clusters.map { g ->
            val exact = g.all { it in checksum } && g.map { checksum[it] }.toSet().size == 1
            val scored = g.map { prints[it].media to if (exact || prints[it].media.video) 0.0 else (sharp[id(prints[it].media)] ?: sharpness(ctx, prints[it].media).also { v -> sharp[id(prints[it].media)] = v }) }
            val sharpest = max(1.0, scored.maxOf { it.second })
            val largest = max(1.0, scored.maxOf { it.first.width.toDouble() * it.first.height })
            val sorted = scored.sortedByDescending { (m, s) -> s / sharpest + m.width.toDouble() * m.height / largest }
            Group(sorted.map { it.first }, exact)
        }.sortedByDescending { it.items.maxOf { m -> m.date } }

    private fun print(ctx: Context, m: Media): Print? = try {
        val thumb = ctx.contentResolver.loadThumbnail(m.uri, Size(128, 128), null)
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
    private fun sharpness(ctx: Context, m: Media): Double = try {
        val b = ctx.contentResolver.loadThumbnail(m.uri, Size(384, 384), null)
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

    private fun md5(ctx: Context, uri: Uri): String? = try {
        val d = MessageDigest.getInstance("MD5")
        ctx.contentResolver.openInputStream(uri)!!.use { s ->
            val buf = ByteArray(65536)
            while (true) {
                val n = s.read(buf)
                if (n < 0) break
                d.update(buf, 0, n)
            }
        }
        d.digest().joinToString("") { "%02x".format(it) }
    } catch (e: Throwable) { null }
}
