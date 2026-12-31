package de.autoknigge.fotowerkstatt

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.SoundPool
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.LruCache
import android.util.Size
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.VelocityTracker
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.min

/** Vollbild-Durchsicht: nach oben = behalten, nach links/rechts = Papierkorb. */
@RequiresApi(30)
class SwipeActivity : AppCompatActivity() {

    private class Step(val media: Media, val trashed: Boolean)

    private val prefs by lazy { getSharedPreferences("aufraeumen", Context.MODE_PRIVATE) }
    private val worker = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())
    private val cache = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 4).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }
    private val loading = HashSet<String>()

    private var items = ArrayList<Media>()
    private var everything: List<Media> = emptyList()
    private var folder: String? = null // null = alle
    private var loaded = false
    private var wasPartial = false
    private lateinit var folderButton: TextView
    private lateinit var partialHint: TextView
    private var pos = 0
    private val history = ArrayList<Step>()
    private val marked = LinkedHashMap<String, Media>()
    private val kept = HashSet<String>()
    private var earlier: Set<String> = emptySet() // vor diesem Durchlauf schon behalten
    private val swipeHint = "↑ behalten  ·  ↓ zurück  ·  ← Papierkorb →"

    private lateinit var stage: FrameLayout
    private lateinit var card: FrameLayout
    private lateinit var next: ImageView
    private lateinit var image: ImageView
    private lateinit var video: TextureView
    private lateinit var info: TextView
    private lateinit var hint: TextView
    private lateinit var count: TextView
    private lateinit var trashButton: TextView
    private lateinit var soundButton: TextView
    private lateinit var trash: Trash
    private lateinit var adManager: AdManager

    private var player: MediaPlayer? = null
    private var clip = 0
    private var animating = false
    private var closeAfterTrash = false

    private var sounds: SoundPool? = null
    private var soundKeep = 0
    private var soundTrash = 0
    private var soundOn = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        kept.addAll(prefs.getStringSet("behalten", emptySet()) ?: emptySet())
        soundOn = prefs.getBoolean("ton", true)
        trash = Trash(this) { moved -> afterTrash(moved) }
        sounds = SoundPool.Builder().setMaxStreams(3).setAudioAttributes(
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
        ).build().also {
            soundKeep = it.load(this, R.raw.wisch, 1)
            soundTrash = it.load(this, R.raw.korb, 1)
        }
        build()
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = leave()
        })
        folder = prefs.getString("ordner", null)
        reload()
    }

    private fun reload() {
        loaded = false
        wasPartial = MediaLib.partial(this)
        partialHint.visibility = if (wasPartial) View.VISIBLE else View.GONE
        info.text = "Lade …"
        worker.execute {
            val all = MediaLib.load(this, true)
            main.post {
                if (!isDestroyed) {
                    everything = all
                    loaded = true
                    if (folder != null && all.none { it.folder == folder }) folder = null
                    start()
                }
            }
        }
    }

    private fun inFolder(): List<Media> = everything.filter { folder == null || it.folder == folder }

    private fun chooseFolder() {
        if (!loaded || animating) return
        val folders = everything.groupingBy { it.folder }.eachCount().entries.sortedByDescending { it.value }
        val names = listOf<String?>(null) + folders.map { it.key }
        val labels = (listOf("Alle Ordner (${everything.size})") + folders.map { "${it.key} (${it.value})" }).toTypedArray()
        AlertDialog.Builder(this).setTitle("Ordner wählen")
            .setSingleChoiceItems(labels, names.indexOf(folder)) { d, i ->
                d.dismiss()
                folder = names[i]
                prefs.edit().putString("ordner", folder).apply()
                start()
            }
            .setNegativeButton("Abbrechen", null).show()
    }

    private fun build() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
        }
        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8), 0, dp(8), 0) }
        val back = label("‹  Durchsicht", 18f).apply { setOnClickListener { leave() } }
        count = label("", 14f).apply { gravity = Gravity.END }
        soundButton = label("", 20f).apply {
            setPadding(dp(14), dp(10), dp(6), dp(10))
            setOnClickListener {
                soundOn = !soundOn
                prefs.edit().putBoolean("ton", soundOn).apply()
                showSound()
            }
        }
        showSound()
        top.addView(back)
        top.addView(count, LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(soundButton)
        root.addView(top, LinearLayout.LayoutParams(-1, dp(52)))
        folderButton = label("", 16f).apply {
            setPadding(dp(16), dp(10), dp(16), dp(10))
            setOnClickListener { chooseFolder() }
        }
        root.addView(folderButton)
        partialHint = label("Nur ausgewählte Fotos freigegeben. Hier tippen → Berechtigungen → Fotos und Videos → Immer alle zulassen", 14f).apply {
            setPadding(dp(16), dp(8), dp(16), dp(8))
            setBackgroundColor(0xFF962D23.toInt())
            visibility = View.GONE
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }
        }
        root.addView(partialHint, LinearLayout.LayoutParams(-1, -2))

        stage = FrameLayout(this)
        next = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER; setBackgroundColor(Color.BLACK) }
        card = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        image = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        video = TextureView(this).apply { visibility = View.GONE }
        info = label("", 14f).apply { setShadowLayer(6f, 0f, 0f, Color.BLACK); setPadding(dp(12), 0, dp(12), dp(8)) }
        hint = label("↑ behalten   ·   ← Papierkorb →", 16f).apply {
            gravity = Gravity.CENTER
            setShadowLayer(8f, 0f, 0f, Color.BLACK)
        }
        card.addView(image, FrameLayout.LayoutParams(-1, -1))
        card.addView(video, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        card.addView(hint, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        card.addView(info, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        stage.addView(next, FrameLayout.LayoutParams(-1, -1))
        stage.addView(card, FrameLayout.LayoutParams(-1, -1))
        stage.setOnTouchListener(touch)
        root.addView(stage, LinearLayout.LayoutParams(-1, 0, 1f))

        val bottom = LinearLayout(this).apply { setPadding(dp(8), dp(8), dp(8), dp(8)) }
        val undo = tileButton("↶ Rückgängig", R.drawable.bg_tile_gruen).apply { setOnClickListener { undo() } }
        trashButton = tileButton("Korb (0)", R.drawable.bg_tile_rot).apply { setOnClickListener { empty() } }
        bottom.addView(undo, LinearLayout.LayoutParams(0, -2, 1f))
        bottom.addView(trashButton, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(8) })
        root.addView(bottom)
        // Banner unter den Tasten, mit Abstand gegen versehentliches Antippen
        val bannerBox = FrameLayout(this).apply { minimumHeight = dp(60) }
        root.addView(bannerBox, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        adManager = AdManager(this, bannerBox, null)
        setContentView(root)
        Ui.insets(root)
        adManager.start()
    }

    private fun showSound() {
        soundButton.text = if (soundOn) "🔊" else "🔇"
        soundButton.contentDescription = if (soundOn) "Geräusch ausschalten" else "Geräusch einschalten"
    }

    private fun start() {
        if (isDestroyed) return
        folderButton.text = "📁 ${folder ?: "Alle Ordner"}  ▾"
        val here = inFolder()
        // Auch Behaltenes bleibt in der Liste, damit man dorthin zurückwischen kann
        items = ArrayList(here.filter { it.key !in marked })
        earlier = HashSet(kept)
        pos = nextIndex(-1)
        history.clear()
        if (items.isNotEmpty() && pos == items.size) {
            AlertDialog.Builder(this).setMessage("Hier ist schon alles durchgesehen. Noch einmal von vorn?")
                .setPositiveButton("Von vorn") { _, _ ->
                    here.forEach { kept.remove(it.key) }
                    saveKept()
                    start()
                }
                .setNegativeButton("Nein", null).show()
        }
        show()
    }

    private fun current(): Media? = items.getOrNull(pos)

    /** Nächstes Bild: ohne Papierkorb und ohne früher schon Behaltenes. */
    private fun nextIndex(from: Int): Int {
        var i = from + 1
        while (i < items.size && (items[i].key in marked || items[i].key in earlier)) i++
        return i
    }

    /** Voriges Bild, das nicht im Papierkorb liegt; -1 wenn es keines gibt. */
    private fun previousIndex(): Int {
        var i = pos - 1
        while (i >= 0 && items[i].key in marked) i--
        return i
    }

    private fun showNext(index: Int) {
        val n = items.getOrNull(index)
        next.tag = n?.key
        next.setImageBitmap(n?.let { cache.get(it.key) })
        n?.let { load(it) }
    }

    private fun goBack() {
        val to = previousIndex()
        if (to < 0) return
        pos = to
        show()
        card.translationY = -stage.height.toFloat()
        card.animate().translationY(0f).setDuration(130).start()
    }

    private fun show() {
        stopVideo()
        card.translationX = 0f
        card.translationY = 0f
        card.rotation = 0f
        card.alpha = 1f
        next.translationY = 0f
        val m = current()
        updateTexts()
        if (m == null) {
            image.setImageDrawable(null)
            next.setImageDrawable(null)
            hint.text = ""
            info.text = if (items.isEmpty()) "Keine Fotos oder Videos." else "Fertig. Tippe auf „Korb“, um abzuschließen. ↓ = zurück"
            return
        }
        hint.text = swipeHint
        image.tag = m.key
        image.setImageBitmap(cache.get(m.key))
        showNext(nextIndex(pos))
        for (i in 0..3) items.getOrNull(pos + i)?.let { load(it) }
        if (m.video) startVideo(m)
    }

    private fun updateTexts() {
        val m = current()
        count.text = if (m == null) "" else "${pos + 1} / ${items.size}"
        trashButton.text = "Korb (${marked.size})"
        if (m != null) {
            val date = android.text.format.DateFormat.getDateFormat(this).format(java.util.Date(m.date))
            info.text = (if (m.video) "▶ Video · " else "") + date + " · " +
                android.text.format.Formatter.formatShortFileSize(this, m.size)
        }
    }

    private fun load(m: Media) {
        if (cache.get(m.key) != null || !loading.add(m.key)) return
        val dm = resources.displayMetrics
        val size = Size(dm.widthPixels, dm.heightPixels)
        worker.execute {
            val bmp = try { contentResolver.loadThumbnail(m.uri, size, null) } catch (e: Throwable) { null }
            main.post {
                loading.remove(m.key)
                if (bmp != null) {
                    cache.put(m.key, bmp)
                    if (image.tag == m.key) image.setImageBitmap(bmp)
                    if (next.tag == m.key) next.setImageBitmap(bmp)
                }
            }
        }
    }

    // ---- Wischen ----

    private var downX = 0f
    private var downY = 0f
    private var tracker: VelocityTracker? = null

    private val touch = View.OnTouchListener { v, e ->
        if (animating || items.isEmpty()) return@OnTouchListener true
        val dx = e.rawX - downX
        val dy = e.rawY - downY
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.rawX
                downY = e.rawY
                tracker?.recycle()
                tracker = VelocityTracker.obtain().also { it.addMovement(e) }
                next.translationY = 0f
            }
            MotionEvent.ACTION_MOVE -> {
                tracker?.addMovement(e)
                if (abs(dx) > abs(dy)) {
                    card.translationX = dx
                    card.translationY = 0f
                    card.rotation = dx / v.width * 10f
                    next.translationY = 0f
                    hint.text = "Papierkorb"
                } else if (dy < 0) {
                    card.translationX = 0f
                    card.rotation = 0f
                    showNext(nextIndex(pos))
                    card.translationY = dy
                    next.translationY = v.height + dy
                    hint.text = "behalten"
                } else {
                    // Nach unten: dahinter erscheint das vorige Bild
                    card.translationX = 0f
                    card.rotation = 0f
                    val to = previousIndex()
                    showNext(to)
                    next.translationY = 0f
                    card.translationY = if (to < 0) 0f else dy
                    hint.text = if (to < 0) swipeHint else "zurück"
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                tracker?.addMovement(e)
                tracker?.computeCurrentVelocity(1000)
                val vx = tracker?.xVelocity ?: 0f
                val vy = tracker?.yVelocity ?: 0f
                val fling = 900 * resources.displayMetrics.density
                val up = e.actionMasked == MotionEvent.ACTION_UP
                if (up && current() != null && abs(dx) > abs(dy) && (abs(dx) > v.width * 0.28f || (abs(vx) > fling && abs(dx) > dp(40)))) {
                    decide(true, if (dx > 0) 1 else -1)
                } else if (up && abs(dy) >= abs(dx) && dy > 0 && previousIndex() >= 0 &&
                    (dy > v.height * 0.16f || (vy > fling && dy > dp(40)))) {
                    goBack()
                } else if (up && current() != null && abs(dy) >= abs(dx) && dy < 0 && (-dy > v.height * 0.16f || (-vy > fling && -dy > dp(40)))) {
                    decide(false, 0)
                } else {
                    card.animate().translationX(0f).translationY(0f).rotation(0f).setDuration(120).start()
                    next.translationY = 0f
                    hint.text = if (current() == null) "" else swipeHint
                }
            }
        }
        true
    }

    private fun decide(toTrash: Boolean, direction: Int) {
        val m = current() ?: return
        animating = true
        stopVideo()
        showNext(nextIndex(pos))
        if (soundOn) sounds?.play(if (toTrash) soundTrash else soundKeep, 1f, 1f, 1, 0, 1f)
        val anim = card.animate().setDuration(130)
        if (toTrash) {
            next.translationY = stage.height.toFloat()
            next.animate().translationY(0f).setDuration(130).start()
            anim.translationX(direction * stage.width * 1.3f).rotation(direction * 18f).alpha(0.3f)
        } else {
            next.animate().translationY(0f).setDuration(130).start()
            anim.translationY(-stage.height.toFloat())
        }
        anim.withEndAction {
            animating = false
            history.add(Step(m, toTrash))
            if (toTrash) {
                marked[m.key] = m
                if (kept.remove(m.key)) saveKept()
            } else {
                kept.add(m.key)
                saveKept()
            }
            pos = nextIndex(pos)
            show()
        }.start()
    }

    private fun undo() {
        if (animating) return
        val step = history.removeLastOrNull() ?: return
        if (step.trashed) marked.remove(step.media.key) else {
            kept.remove(step.media.key)
            saveKept()
        }
        pos = items.indexOfFirst { it.key == step.media.key }.coerceAtLeast(0)
        show()
    }

    private fun saveKept() {
        prefs.edit().putStringSet("behalten", HashSet(kept)).apply()
    }

    private fun empty() {
        if (marked.isEmpty() || animating) return
        stopVideo()
        trash.move(marked.values.map { it.uri })
    }

    private fun afterTrash(moved: List<Uri>) {
        val gone = moved.map { it.toString() }.toSet()
        val here = current()?.key
        gone.forEach { marked.remove(it) }
        history.removeAll { it.media.key in gone }
        val before = items.take(pos).count { it.key in gone }
        items.removeAll { it.key in gone }
        everything = everything.filter { it.key !in gone }
        pos = if (here == null) items.size else pos - before
        if (closeAfterTrash && marked.isEmpty()) {
            finish()
            return
        }
        closeAfterTrash = false
        show()
    }

    private fun leave() {
        if (marked.isEmpty()) {
            finish()
            return
        }
        AlertDialog.Builder(this)
            .setMessage("${marked.size} Dateien sind für den Papierkorb markiert.")
            .setPositiveButton("In den Papierkorb") { _, _ ->
                closeAfterTrash = true
                empty()
            }
            .setNegativeButton("Nicht löschen") { _, _ -> finish() }
            .setNeutralButton("Weiter ansehen", null)
            .show()
    }

    // ---- Video: stumme Ausschnitte von Anfang, Mitte und Ende ----

    private val jump = object : Runnable {
        override fun run() {
            val p = player ?: return
            try {
                val d = p.duration
                if (d > 5000) {
                    clip = (clip + 1) % 3
                    val to = when (clip) { 0 -> 0; 1 -> d / 2; else -> d - 1600 }
                    p.seekTo(to.toLong(), MediaPlayer.SEEK_CLOSEST_SYNC)
                    p.start()
                }
            } catch (_: IllegalStateException) { return }
            main.postDelayed(this, 1500)
        }
    }

    private fun startVideo(m: Media) {
        video.visibility = View.VISIBLE
        video.alpha = 0f
        if (video.isAvailable) play(m, video.surfaceTexture!!)
        video.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(s: SurfaceTexture, w: Int, h: Int) {
                current()?.let { if (it.video && player == null) play(it, s) }
            }
            override fun onSurfaceTextureSizeChanged(s: SurfaceTexture, w: Int, h: Int) {}
            override fun onSurfaceTextureDestroyed(s: SurfaceTexture): Boolean {
                stopVideo()
                return true
            }
            override fun onSurfaceTextureUpdated(s: SurfaceTexture) {
                if (player != null) video.alpha = 1f
            }
        }
    }

    private fun play(m: Media, texture: SurfaceTexture) {
        try {
            player = MediaPlayer().apply {
                setDataSource(this@SwipeActivity, m.uri)
                setSurface(Surface(texture))
                setVolume(0f, 0f)
                isLooping = true
                setOnVideoSizeChangedListener { _, w, h -> fit(w, h) }
                setOnPreparedListener {
                    it.start()
                    clip = 0
                    main.postDelayed(jump, 1500)
                }
                prepareAsync()
            }
        } catch (e: Exception) {
            stopVideo()
        }
    }

    private fun fit(w: Int, h: Int) {
        if (w <= 0 || h <= 0 || card.width == 0) return
        val s = min(card.width.toFloat() / w, card.height.toFloat() / h)
        video.layoutParams = FrameLayout.LayoutParams((w * s).toInt(), (h * s).toInt(), Gravity.CENTER)
    }

    private fun stopVideo() {
        main.removeCallbacks(jump)
        player?.release()
        player = null
        video.visibility = View.GONE
    }

    override fun onPause() {
        stopVideo()
        adManager.pause()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        adManager.resume()
        if (loaded && MediaLib.partial(this) != wasPartial) reload()
        current()?.let { if (it.video && player == null) startVideo(it) }
    }

    override fun onDestroy() {
        adManager.destroy()
        sounds?.release()
        worker.shutdownNow()
        super.onDestroy()
    }
}
