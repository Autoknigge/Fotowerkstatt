package de.autoknigge.fotowerkstatt

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.ScrollView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat

/** Auswahl beim Aufräumen: Durchwischen oder Duplikate. */
class CleanActivity : AppCompatActivity() {
    private var target: Class<*>? = null
    private lateinit var adManager: AdManager
    private lateinit var dupTile: TextView
    private val observer: () -> Unit = { showDupState() }

    private val ask = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (MediaLib.hasAccess(this)) open() else denied()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_screen)
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        // Scrollbar, falls die Anzeige auf kleinen Handys nicht ganz passt
        root.addView(ScrollView(this).apply { addView(box) }, LinearLayout.LayoutParams(-1, 0, 1f))
        // Platz für das Banner fest reserviert, damit nichts springt
        val adBox = FrameLayout(this).apply { minimumHeight = dp(60) }
        root.addView(adBox, LinearLayout.LayoutParams(-1, -2))
        adManager = AdManager(this, adBox, null)
        fun add(v: android.view.View) =
            box.addView(v, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        add(label("Aufräumen", 24f))
        add(tileButton("Durchwischen\nhoch = behalten · runter = zurück · zur Seite = Papierkorb", R.drawable.bg_tile_rot)
            .apply { setOnClickListener { go(SwipeActivity::class.java) } })
        dupTile = tileButton(dupText, R.drawable.bg_tile_gruen)
            .apply { setOnClickListener { go(DupActivity::class.java) } }
        add(dupTile)
        add(label("Gelöscht wird nichts sofort: Markierte Dateien kommen nach deiner Bestätigung in den Papierkorb des Handys.", 14f))
        // Native Anzeige in der freien Fläche, mit Abstand zu den Kacheln
        val nativeBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(nativeBox, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(32) })
        setContentView(root)
        Ui.insets(root)
        adManager.start()
        adManager.loadNative(nativeBox, 0xFFF4DE9C.toInt(), 0xFFF4DE9C.toInt(), 0xFF1C3226.toInt())
    }

    override fun onPause() {
        adManager.pause()
        if (Build.VERSION.SDK_INT >= 30) DupScanner.observers.remove(observer)
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        adManager.resume()
        if (Build.VERSION.SDK_INT >= 30) {
            DupScanner.observers.add(observer)
            showDupState()
        }
    }

    override fun onDestroy() {
        adManager.destroy()
        super.onDestroy()
    }

    @RequiresApi(30)
    private fun showDupState() {
        dupTile.text = when {
            DupScanner.running && !DupScanner.done -> "Duplikate finden\n${DupScanner.progress} · ${DupScanner.found} gefunden"
            DupScanner.done -> "Duplikate finden\n${if (DupScanner.partial) "beendet" else "fertig"} · ${DupScanner.groups.size} Gruppen"
            else -> dupText
        }
    }

    private val dupText get() = "Duplikate finden\nFotos und Videos"

    private fun go(c: Class<*>) {
        if (Build.VERSION.SDK_INT < 30) {
            AlertDialog.Builder(this).setMessage("Aufräumen braucht mindestens Android 11 (Papierkorb).")
                .setPositiveButton("OK", null).show()
            return
        }
        target = c
        if (MediaLib.hasAccess(this)) open() else ask.launch(MediaLib.permissions())
    }

    private fun open() {
        target?.let { startActivity(Intent(this, it)) }
    }

    private fun denied() {
        AlertDialog.Builder(this)
            .setMessage("Ohne Zugriff auf Fotos und Videos kann nicht aufgeräumt werden.")
            .setPositiveButton("Einstellungen") { _, _ ->
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }
            .setNegativeButton("Abbrechen", null).show()
    }
}
