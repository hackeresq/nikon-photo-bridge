package com.hackeresq.photobridge.remote

import java.io.File
import java.io.IOException

/** [code] is a libgphoto2 result code, always negative. Created from native code. */
class GPhotoException(message: String, val code: Int) : IOException(message) {
    /** The network failed, as opposed to the camera answering with a refusal. */
    val isNetworkError: Boolean get() = code == IO || code == TIMEOUT

    companion object {
        /** Any refusal by the camera without a code of its own. */
        const val REFUSED = -1
        private const val IO = -7
        private const val TIMEOUT = -10
    }
}

/** [handle] is the camera's number for the file, or 0 when only its folder is known. */
data class CameraPhoto(val folder: String, val name: String, val handle: Int = 0) {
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

    /** How full the camera's battery is in percent, or null if it does not say. */
    fun battery(): Int? = nativeBattery().takeIf { it >= 0 }

    /** Null if the camera does not offer it. */
    fun exposure(setting: ExposureSetting): ExposureValue? = setting.names.firstNotNullOfOrNull { name ->
        nativeSetting(name)?.let { ExposureValue.from(name, it.toList()) }
    }

    fun change(value: ExposureValue, choice: String) = nativeChangeSetting(value.name, choice)

    /** Asks for a photo or video the camera saved since the last time, however it was taken. */
    fun nextPhoto(): CameraPhoto? =
        nativeNextPhoto()?.let { (folder, name) -> CameraPhoto(folder, name) }

    /** The camera's numbers for everything on its cards. Also empty if the camera did not answer. */
    fun listFiles(): IntArray = nativeListFiles()

    /** How many files and folders are on the camera, or null if it does not say. */
    fun countFiles(): Int? = nativeCountFiles().takeIf { it >= 0 }

    /** Returns null for a folder. */
    fun photo(handle: Int): CameraPhoto? =
        nativeFileName(handle).takeIf { it.isNotEmpty() }?.let { CameraPhoto("", it, handle) }

    fun download(photo: CameraPhoto, target: File) =
        if (photo.handle != 0) {
            nativeDownloadFile(photo.handle, target.absolutePath)
        } else {
            nativeDownload(photo.folder, photo.name, target.absolutePath)
        }

    private external fun nativeConnect(address: String, settingsDir: String)
    private external fun nativeDisconnect()
    private external fun nativeConnectLog(): ByteArray
    private external fun nativePreview(): ByteArray
    private external fun nativeAutofocus()
    private external fun nativeFocusAt(x: Double, y: Double)
    private external fun nativeCapture(): Array<String>
    private external fun nativeReleaseControls()
    private external fun nativeBattery(): Int
    private external fun nativeSetting(name: String): Array<String>?
    private external fun nativeChangeSetting(name: String, value: String)
    private external fun nativeNextPhoto(): Array<String>?
    private external fun nativeListFiles(): IntArray
    private external fun nativeCountFiles(): Int
    private external fun nativeFileName(handle: Int): String
    private external fun nativeDownloadFile(handle: Int, target: String)
    private external fun nativeDownload(folder: String, name: String, target: String)
}
