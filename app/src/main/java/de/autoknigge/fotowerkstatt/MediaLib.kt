package de.autoknigge.fotowerkstatt

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.content.ContextCompat

class Media(val uri: Uri, val video: Boolean, val date: Long, val size: Long, val width: Int, val height: Int, val folder: String = "", val duration: Long = 0, val path: String = "") {
    val key: String get() = uri.toString()
    /** Eindeutiger Ordner (gleiche Namen an verschiedenen Orten bleiben getrennt). */
    val dir: String get() = path.ifEmpty { folder }
}

/** Zugriff auf alle Fotos und Videos des Geräts (für „Aufräumen“). */
object MediaLib {
    fun permissions(): Array<String> = when {
        Build.VERSION.SDK_INT >= 34 -> arrayOf(
            Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO,
            Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
        )
        Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
        else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    fun hasAccess(ctx: Context): Boolean =
        permissions().any { ContextCompat.checkSelfPermission(ctx, it) == PackageManager.PERMISSION_GRANTED }

    /** Android 14+: Der Nutzer hat nur einzelne Fotos freigegeben. */
    fun partial(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < 34) return false
        fun has(p: String) = ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED
        return !has(Manifest.permission.READ_MEDIA_IMAGES) && !has(Manifest.permission.READ_MEDIA_VIDEO)
    }

    /** Neueste zuerst; Dateien im Papierkorb liefert Android hier nicht mit. */
    fun load(ctx: Context, videos: Boolean): List<Media> {
        val out = ArrayList<Media>()
        query(ctx, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, false, out)
        if (videos) query(ctx, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, out)
        out.sortByDescending { it.date }
        return out
    }

    private fun query(ctx: Context, base: Uri, video: Boolean, out: MutableList<Media>) {
        val cols = arrayOf(
            MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DATE_ADDED, MediaStore.MediaColumns.DATE_TAKEN,
            MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.WIDTH, MediaStore.MediaColumns.HEIGHT,
            MediaStore.MediaColumns.BUCKET_DISPLAY_NAME
        ) + if (video) arrayOf(MediaStore.Video.VideoColumns.DURATION) else emptyArray<String>()
        val all = if (Build.VERSION.SDK_INT >= 29) cols + MediaStore.MediaColumns.RELATIVE_PATH else cols
        ctx.contentResolver.query(base, all, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val taken = c.getLong(2)
                out.add(
                    Media(
                        ContentUris.withAppendedId(base, c.getLong(0)), video,
                        if (taken > 0) taken else c.getLong(1) * 1000,
                        c.getLong(3), c.getInt(4), c.getInt(5), c.getString(6) ?: "Ohne Ordner",
                        if (video) c.getLong(7) else 0L,
                        if (Build.VERSION.SDK_INT >= 29) c.getString(all.size - 1) ?: "" else ""
                    )
                )
            }
        }
    }
}
