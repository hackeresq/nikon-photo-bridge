package com.hackeresq.photobridge

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import com.hackeresq.photobridge.ftp.MediaTypes
import com.hackeresq.photobridge.location.ExifLocation
import java.io.File

/** Copies a received file into the shared gallery so it shows up in photo apps straight away. */
object MediaSaver {
    fun save(context: Context, file: File, location: ExifLocation.Patch? = null): Uri? {
        val resolver = context.contentResolver
        val uri = createEntry(context, file.name, pending = true) ?: return null
        try {
            resolver.openOutputStream(uri)?.use { out ->
                if (location != null) location.write(file, out) else file.inputStream().use { it.copyTo(out, 256 * 1024) }
            } ?: error("Could not open $uri for writing")
            val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            resolver.update(uri, done, null, null)
            return uri
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }

    /**
     * Adds an empty photo or video named [fileName] to the gallery folder. While [pending], other
     * apps cannot see it. Returns null for file types the gallery does not hold.
     */
    fun createEntry(context: Context, fileName: String, pending: Boolean): Uri? {
        val info = MediaTypes.of(fileName) ?: return null
        val collection = when (info.kind) {
            MediaTypes.Kind.IMAGE -> MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            MediaTypes.Kind.VIDEO -> MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        }

        // Nikon names HEIF files .HIF, which gallery apps do not recognise. Save them as .heic.
        val displayName = if (fileName.endsWith(".hif", ignoreCase = true)) {
            fileName.dropLast(4) + ".heic"
        } else {
            fileName
        }

        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, info.mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, Settings.load(context).photoFolder)
            put(MediaStore.MediaColumns.IS_PENDING, if (pending) 1 else 0)
        }
        return context.contentResolver.insert(collection, values)
    }
}
