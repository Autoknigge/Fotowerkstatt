package de.autoknigge.fotowerkstatt

import android.app.Application
import android.content.Context
import android.os.Build
import androidx.appcompat.app.AlertDialog
import java.io.File

/** Speichert Abstürze und zeigt sie beim nächsten Start an. */
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        val old = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                val text = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), " +
                    "${Build.MANUFACTURER} ${Build.MODEL}\nThread: ${t.name}\n\n" + e.stackTraceToString()
                File(filesDir, "crash.txt").writeText(text.take(6000))
            } catch (_: Throwable) {}
            old?.uncaughtException(t, e)
        }
    }
}

object CrashLog {
    fun file(ctx: Context) = File(ctx.filesDir, "crash.txt")

    fun note(ctx: Context, where: String, e: Throwable) {
        try { file(ctx).writeText("Fehler bei: $where\n\n" + e.stackTraceToString().take(6000)) } catch (_: Throwable) {}
    }

    fun showIfAny(activity: androidx.appcompat.app.AppCompatActivity) {
        val f = file(activity)
        if (!f.exists()) return
        val text = try { f.readText() } catch (_: Throwable) { return }
        f.delete()
        val tv = android.widget.TextView(activity).apply {
            this.text = text; textSize = 11f; setTextIsSelectable(true); setPadding(40, 20, 40, 20)
        }
        AlertDialog.Builder(activity)
            .setTitle("Letzter Absturz")
            .setView(android.widget.ScrollView(activity).apply { addView(tv) })
            .setPositiveButton("Schließen", null)
            .show()
    }
}
