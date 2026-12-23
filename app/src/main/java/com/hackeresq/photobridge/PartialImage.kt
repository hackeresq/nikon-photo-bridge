package com.hackeresq.photobridge

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import com.hackeresq.photobridge.ftp.MediaTypes
import java.io.File

/** Decodes a photo that is still being received. The missing part comes out blank. */
object PartialImage {
    private const val TARGET_WIDTH = 1024

    /** Only JPEGs are stored top to bottom, so only they can be shown before they are complete. */
    fun isSupported(file: File): Boolean = MediaTypes.of(file.name)?.mimeType == "image/jpeg"

    fun decode(file: File): Bitmap? = runCatching {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
            decoder.setTargetSampleSize((info.size.width / TARGET_WIDTH).coerceAtLeast(1))
            decoder.setOnPartialImageListener { true }
        }
    }.getOrNull()
}
