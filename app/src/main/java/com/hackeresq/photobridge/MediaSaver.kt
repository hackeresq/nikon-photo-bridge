package com.hackeresq.photobridge

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import com.hackeresq.photobridge.ftp.MediaTypes
import java.io.File

/** Copies a received file into the shared gallery so it shows up in photo apps straight away. */
object MediaSaver {
    private const val ALBUM = "Nikon"

    fun save(context: Context, file: File): Uri? {
        val info = MediaTypes.of(file.name) ?: return null
        val resolver = context.contentResolver

        val collection: Uri
        val folder: String
        when (info.kind) {
            MediaTypes.Kind.IMAGE -> {
                collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                folder = "${Environment.DIRECTORY_DCIM}/$ALBUM"
            }
            MediaTypes.Kind.VIDEO -> {
                collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                folder = "${Environment.DIRECTORY_DCIM}/$ALBUM"
            }
        }

        // Nikon names HEIF files .HIF, which gallery apps do not recognise. Save them as .heic.
        val displayName = if (file.extension.equals("hif", ignoreCase = true)) {
            "${file.nameWithoutExtension}.heic"
        } else {
            file.name
        }

        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, info.mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values) ?: return null
        try {
            resolver.openOutputStream(uri)?.use { out ->
                file.inputStream().use { it.copyTo(out, 256 * 1024) }
            } ?: error("Could not open $uri for writing")
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            return uri
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }
}
