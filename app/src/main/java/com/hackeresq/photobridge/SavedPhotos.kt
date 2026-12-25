package com.hackeresq.photobridge

import android.content.Context
import android.provider.MediaStore
import com.hackeresq.photobridge.remote.CameraPhoto
import kotlin.math.abs

/** Tells which of the camera's photos this app has already put in the gallery. */
class SavedPhotos(private val photos: Map<String, List<Saved>>) {
    /** [takenAt] is in milliseconds since 1970, or null if Android does not know. */
    data class Saved(val takenAt: Long?, val bytes: Long)

    /** The camera uses its file names again after 10,000 photos, so the date has to be about right too. */
    operator fun contains(photo: CameraPhoto): Boolean = photos[key(photo.name)].orEmpty().any {
        // Without a time zone in the photo, the two can be hours apart.
        val sameTime = it.takenAt == null || photo.takenAt == 0L || abs(it.takenAt - photo.takenAt) < TWO_DAYS_MS
        // An interrupted transfer leaves a part of the photo.
        sameTime && it.bytes >= photo.bytes / 10 * 9
    }

    companion object {
        private const val TWO_DAYS_MS = 2 * 24 * 3_600_000L
        private val COPY_NUMBER = Regex(""" \(\d+\)(?=\.[^.]*$)""")

        /** Android adds a number to a second file with the same name, and HEIF files get another ending. */
        fun key(name: String) = name.replace(COPY_NUMBER, "").uppercase().replace(Regex("\\.HIF$"), ".HEIC")

        /** Without access to other photos, Android only lists the ones this app saved. */
        fun load(context: Context): SavedPhotos {
            val columns = arrayOf(
                MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.DATE_TAKEN, MediaStore.MediaColumns.SIZE,
            )
            val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val rows = context.contentResolver.query(collection, columns, null, null, null)?.use {
                buildList {
                    while (it.moveToNext()) {
                        val taken = if (it.isNull(1)) null else it.getLong(1)
                        add(key(it.getString(0).orEmpty()) to Saved(taken, it.getLong(2)))
                    }
                }
            }
            return SavedPhotos(rows.orEmpty().groupBy({ it.first }, { it.second }))
        }
    }
}
