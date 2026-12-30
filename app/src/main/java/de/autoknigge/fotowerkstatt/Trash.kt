package de.autoknigge.fotowerkstatt

import android.app.Activity
import android.net.Uri
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AppCompatActivity

/** Verschiebt viele Dateien mit möglichst wenigen Bestätigungen in den Android-Papierkorb. */
@RequiresApi(30)
class Trash(private val activity: AppCompatActivity, private val done: (List<Uri>) -> Unit) {
    private var rest: List<Uri> = emptyList()
    private var current: List<Uri> = emptyList()
    private val moved = ArrayList<Uri>()

    private val launcher = activity.registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        if (it.resultCode == Activity.RESULT_OK) {
            moved.addAll(current)
            next()
        } else {
            rest = emptyList()
            finish()
        }
    }

    fun move(uris: List<Uri>) {
        if (uris.isEmpty()) return
        moved.clear()
        rest = uris
        next()
    }

    private fun next() {
        if (rest.isEmpty()) { finish(); return }
        current = rest.take(500)
        rest = rest.drop(500)
        try {
            val pi = MediaStore.createTrashRequest(activity.contentResolver, current, true)
            launcher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
        } catch (e: Exception) {
            CrashLog.note(activity, "Papierkorb", e)
            Toast.makeText(activity, "Verschieben nicht möglich.", Toast.LENGTH_LONG).show()
            rest = emptyList()
            finish()
        }
    }

    private fun finish() {
        if (moved.isNotEmpty()) {
            Toast.makeText(activity, "${moved.size} im Papierkorb (dort meist 30 Tage wiederherstellbar)", Toast.LENGTH_LONG).show()
        }
        done(ArrayList(moved))
    }
}
