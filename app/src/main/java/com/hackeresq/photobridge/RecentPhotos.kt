package com.hackeresq.photobridge

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.provider.MediaStore
import android.text.format.DateUtils
import android.util.LruCache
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

    /** Shows [photo] in [view], unless it already does. [pixels] is about how many its shorter side needs. */
    fun show(view: ImageView, photo: Uri, pixels: Int, scope: CoroutineScope) {
        if (view.tag == photo) return
        view.tag = photo
        val resolver = view.context.contentResolver
        scope.launch {
            val picture = small[photo].takeIf { pixels <= SMALL } ?: withContext(Dispatchers.IO) { decode(resolver, photo, pixels) }
            if (picture != null && pixels <= SMALL) small.put(photo, picture)
            if (view.tag == photo) view.setImageBitmap(picture)
        }
    }

    /**
     * Android's own thumbnails come from the preview inside the JPEG. The camera makes that very small
     * and with black bars, so it only serves for files that cannot be read directly, such as some RAW files.
     */
    private fun decode(resolver: ContentResolver, photo: Uri, pixels: Int): Bitmap? =
        runCatching {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, photo)) { decoder, info, _ ->
                decoder.setTargetSampleSize((minOf(info.size.width, info.size.height) / pixels).coerceAtLeast(1))
                decoder.setOnPartialImageListener { true }
            }
        }.recoverCatching { resolver.loadThumbnail(photo, Size(pixels, pixels), null) }.getOrNull()

    const val SMALL = 256

    /** The small ones move along with every new photo, so they are kept. Main thread only. */
    private val small = LruCache<Uri, Bitmap>(8)
}
