package com.hackeresq.photobridge

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import android.text.format.DateUtils
import android.util.Size
import android.widget.ImageView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A photo this app put in the gallery. [addedAt] is in milliseconds since 1970. */
data class ReceivedPhoto(val uri: Uri, val name: String, val addedAt: Long) {
    fun time(context: Context): String = DateUtils.formatDateTime(
        context, addedAt, if (DateUtils.isToday(addedAt)) DateUtils.FORMAT_SHOW_TIME else DateUtils.FORMAT_SHOW_DATE,
    )
}

object RecentPhotos {
    /** The newest first. Without access to other photos, Android only lists the ones this app saved. */
    suspend fun load(context: Context, limit: Int): List<ReceivedPhoto> = withContext(Dispatchers.IO) {
        runCatching { query(context, limit) }.getOrDefault(emptyList())
    }

    private fun query(context: Context, limit: Int): List<ReceivedPhoto> {
        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val columns = arrayOf(
            MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.DATE_ADDED,
        )
        val order = "${MediaStore.MediaColumns.DATE_ADDED} DESC, ${MediaStore.MediaColumns._ID} DESC"
        return context.contentResolver.query(collection, columns, null, null, order)?.use {
            buildList {
                while (size < limit && it.moveToNext()) {
                    add(
                        ReceivedPhoto(
                            ContentUris.withAppendedId(collection, it.getLong(0)), it.getString(1).orEmpty(), it.getLong(2) * 1000,
                        ),
                    )
                }
            }
        }.orEmpty()
    }

    /** Fills [view] with [photo], unless it already shows it. */
    fun show(view: ImageView, photo: Uri, pixels: Int, scope: CoroutineScope) {
        if (view.tag == photo) return
        view.tag = photo
        view.setImageDrawable(null)
        val resolver = view.context.contentResolver
        scope.launch {
            val picture = withContext(Dispatchers.IO) {
                runCatching { resolver.loadThumbnail(photo, Size(pixels, pixels), null) }.getOrNull()
            }
            if (view.tag == photo) view.setImageBitmap(picture)
        }
    }
}
