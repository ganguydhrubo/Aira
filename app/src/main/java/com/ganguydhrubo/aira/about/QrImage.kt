package com.ganguydhrubo.aira.about

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import com.ganguydhrubo.aira.R

/** QR code for the Aira GitHub project (bundled; replace res/drawable-nodpi/aira_repo_qr.jpg to change it). */
object QrImage {
    val RES = R.drawable.aira_repo_qr
    private const val FILE_NAME = "Aira-github-qr.jpg"

    /**
     * Save into the gallery under Pictures/Aira. Writing a newly created image of its own through MediaStore needs no storage permission (since Android 10; Aira supports Android 11 at minimum).
     * Marked pending until the write finishes so other apps cannot see half an image; on failure that entry is deleted.
     */
    fun saveToPictures(context: Context): Boolean {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, FILE_NAME)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Aira")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = runCatching { resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) }.getOrNull() ?: return false
        return runCatching {
            resolver.openOutputStream(uri)!!.use { out -> context.resources.openRawResource(RES).use { it.copyTo(out) } }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            true
        }.getOrElse {
            runCatching { resolver.delete(uri, null, null) }
            false
        }
    }
}
