package com.hackeresq.photobridge.remote

/**
 * Decides which files to copy as the camera reports them one by one. As in [CameraPhoto.toCopy], a
 * RAW is only copied when no JPEG comes with it, and a photo saved to both cards is copied once.
 */
class NewPhotos {
    private val copied = LinkedHashSet<String>()
    private val waitingRaws = mutableListOf<CameraPhoto>()
    private var lastAdded = 0L

    /** Returns [photo] if it should be copied right away. */
    fun added(photo: CameraPhoto, now: Long): CameraPhoto? {
        lastAdded = now
        val name = photo.name.uppercase()
        return when {
            name in copied -> null
            name.endsWith(".NEF") -> {
                waitingRaws += photo
                null
            }
            PICTURES.any(name::endsWith) -> photo
            else -> null // videos are too large to copy between photos
        }
    }

    fun copied(photo: CameraPhoto) {
        copied += photo.name.uppercase()
        // Only recent ones, because the camera starts numbering again at some point.
        if (copied.size > 3_000) copied.remove(copied.first())
    }

    /** RAWs that turned out to have no JPEG, once the camera has been quiet for a moment. */
    fun rawsToCopy(now: Long): List<CameraPhoto> {
        if (waitingRaws.isEmpty() || now - lastAdded < QUIET_MS) return emptyList()
        val shots = copied.map { it.substringBeforeLast('.') }.toSet()
        return waitingRaws.filter { it.name.uppercase().substringBeforeLast('.') !in shots }
            .distinctBy { it.name.uppercase() }
            .also { waitingRaws.clear() }
    }

    private companion object {
        const val QUIET_MS = 2_000L
        val PICTURES = listOf(".JPG", ".JPEG", ".HIF", ".HEIF", ".HEIC")
    }
}
