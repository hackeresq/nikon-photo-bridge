package com.hackeresq.photobridge

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri

/** Hands a received photo to other apps. Both return false if no app can take it. */
object PhotoActions {
    fun open(context: Context, photo: Uri): Boolean = launch(
        context,
        Intent(Intent.ACTION_VIEW)
            .setDataAndType(photo, typeOf(context, photo))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
    )

    fun share(context: Context, photo: Uri): Boolean {
        val send = Intent(Intent.ACTION_SEND)
            .setType(typeOf(context, photo))
            .putExtra(Intent.EXTRA_STREAM, photo)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(null, photo)
        return launch(context, Intent.createChooser(send, null))
    }

    private fun typeOf(context: Context, photo: Uri) = context.contentResolver.getType(photo) ?: "image/*"

    private fun launch(context: Context, intent: Intent): Boolean = try {
        context.startActivity(intent)
        true
    } catch (e: ActivityNotFoundException) {
        false
    }
}
