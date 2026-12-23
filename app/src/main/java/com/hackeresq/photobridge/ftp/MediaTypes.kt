package com.hackeresq.photobridge.ftp

/** File types the camera can send, by extension. */
object MediaTypes {
    enum class Kind { IMAGE, VIDEO }

    data class Info(val kind: Kind, val mimeType: String)

    private val byExtension = mapOf(
        "jpg" to Info(Kind.IMAGE, "image/jpeg"),
        "jpeg" to Info(Kind.IMAGE, "image/jpeg"),
        "hif" to Info(Kind.IMAGE, "image/heic"),
        "heic" to Info(Kind.IMAGE, "image/heic"),
        "heif" to Info(Kind.IMAGE, "image/heif"),
        "nef" to Info(Kind.IMAGE, "image/x-nikon-nef"),
        "tif" to Info(Kind.IMAGE, "image/tiff"),
        "tiff" to Info(Kind.IMAGE, "image/tiff"),
        "mov" to Info(Kind.VIDEO, "video/quicktime"),
        "mp4" to Info(Kind.VIDEO, "video/mp4"),
    )

    fun of(fileName: String): Info? =
        byExtension[fileName.substringAfterLast('.', "").lowercase()]

    fun isMedia(fileName: String): Boolean = of(fileName) != null
}
