package com.hackeresq.photobridge.remote

import java.io.File
import java.io.IOException

/** [code] is a libgphoto2 result code, always negative. Created from native code. */
class GPhotoException(message: String, val code: Int) : IOException(message) {
    /** The network failed, as opposed to the camera answering with a refusal. */
    val isNetworkError: Boolean get() = code == IO || code == TIMEOUT

    private companion object {
        const val IO = -7
        const val TIMEOUT = -10
    }
}

data class CameraPhoto(val folder: String, val name: String) {
    companion object {
        /**
         * Which files of one shot to copy to the phone. With RAW + JPEG that is the JPEG alone,
         * since the RAW is slow to send and stays on the memory card. A camera that writes to two
         * cards reports the same photo once for each, in different folders. One copy is enough.
         */
        fun toCopy(shot: List<CameraPhoto>): List<CameraPhoto> {
            val withoutRaw = shot.filterNot { it.name.endsWith(".NEF", ignoreCase = true) }
            return withoutRaw.ifEmpty { shot }.distinctBy { it.name.uppercase() }
        }
    }
}

/**
 * One camera, controlled through libgphoto2. Calls block, and all of them must be made
 * from the same thread.
 */
object GPhoto {
    init {
        System.loadLibrary("photobridge")
    }

    fun connect(address: String, settingsDir: File) = nativeConnect(address, settingsDir.absolutePath)

    fun disconnect() = nativeDisconnect()

    /** What was said while connecting, for working out why a camera refused. */
    fun connectLog(): String = nativeConnectLog().toString(Charsets.ISO_8859_1)

    fun preview(): ByteArray = nativePreview()

    fun autofocus() = nativeAutofocus()

    /** Focuses on a spot in the live view picture. [x] and [y] run from 0 to 1, from the top left. */
    fun focusAt(x: Double, y: Double) = nativeFocusAt(x, y)

    fun capture(): List<CameraPhoto> = nativeCapture().toList().chunked(2) { (folder, name) -> CameraPhoto(folder, name) }

    /** Ends live view and gives the camera's own buttons back, while staying connected. */
    fun releaseControls() = nativeReleaseControls()

    /** Waits for the camera to save a photo or video, however it was taken. */
    fun waitForPhoto(timeoutMs: Int): CameraPhoto? =
        nativeWaitForPhoto(timeoutMs)?.let { (folder, name) -> CameraPhoto(folder, name) }

    fun download(photo: CameraPhoto, target: File) = nativeDownload(photo.folder, photo.name, target.absolutePath)

    private external fun nativeConnect(address: String, settingsDir: String)
    private external fun nativeDisconnect()
    private external fun nativeConnectLog(): ByteArray
    private external fun nativePreview(): ByteArray
    private external fun nativeAutofocus()
    private external fun nativeFocusAt(x: Double, y: Double)
    private external fun nativeCapture(): Array<String>
    private external fun nativeReleaseControls()
    private external fun nativeWaitForPhoto(timeoutMs: Int): Array<String>?
    private external fun nativeDownload(folder: String, name: String, target: String)
}
