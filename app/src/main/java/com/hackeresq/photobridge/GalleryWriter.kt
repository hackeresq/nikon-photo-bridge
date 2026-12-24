package com.hackeresq.photobridge

import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.provider.MediaStore
import com.hackeresq.photobridge.ftp.MediaTypes
import com.hackeresq.photobridge.ftp.UploadMirror
import com.hackeresq.photobridge.location.ExifLocation
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap

/**
 * Writes uploads straight into the gallery folder while they arrive.
 *
 * An interrupted upload leaves its partial photo there. If the camera sends that photo
 * again while the bridge is still on, the partial one is completed or overwritten.
 */
class GalleryWriter(private val context: Context) : UploadMirror {
    private class Entry(val uri: Uri) {
        @Volatile var written = 0L
        @Volatile var broken = false
    }

    private val resolver = context.contentResolver
    private val entries = ConcurrentHashMap<String, Entry>()

    override fun open(file: File, offset: Long): OutputStream? {
        // Files sent under a temporary name are saved once they have been renamed.
        if (!MediaTypes.isMedia(file.name)) return null
        return try {
            val previous = entries[file.path]
            when {
                offset > 0 -> {
                    // Resuming only works on top of exactly what is already there.
                    val entry = previous?.takeIf { !it.broken && it.written == offset } ?: return giveUp(previous)
                    GalleryStream(entry, openStream(entry.uri, "wa"))
                }
                else -> {
                    val reused = previous?.let { runCatching { it to openStream(it.uri, "rwt") }.getOrNull() }
                    val (entry, stream) = reused ?: create(file)
                    entry.written = 0
                    entry.broken = false
                    GalleryStream(entry, stream)
                }
            }
        } catch (e: Exception) {
            BridgeState.log("Could not write ${file.name} to the gallery directly: ${e.message}")
            null
        }
    }

    /**
     * Call once [file] has arrived completely. Returns its gallery entry. If writing directly
     * did not work out, the received copy is saved instead. [location] is added if given.
     */
    fun finish(file: File, location: ExifLocation.Patch? = null): Uri? {
        val entry = entries.remove(file.path)
        if (entry != null && !entry.broken && entry.written == file.length()) {
            if (location != null) addLocation(entry.uri, file, location)
            rescan(entry.uri)
            return entry.uri
        }
        entry?.let { runCatching { resolver.delete(it.uri, null, null) } }
        return MediaSaver.save(context, file, location)
    }

    /** Rewrites the finished photo from the received copy. If that fails, puts it back as it was. */
    private fun addLocation(uri: Uri, file: File, location: ExifLocation.Patch) {
        try {
            openStream(uri, "rwt").use { location.write(file, it) }
        } catch (e: IOException) {
            BridgeState.log("Could not add the location to ${file.name}: ${e.message}")
            openStream(uri, "rwt").use { out -> file.inputStream().use { it.copyTo(out, 256 * 1024) } }
        }
    }

    private fun giveUp(entry: Entry?): OutputStream? {
        entry?.broken = true
        return null
    }

    private fun create(file: File): Pair<Entry, OutputStream> {
        val uri = MediaSaver.createEntry(context, file.name, pending = false) ?: throw IOException("no gallery entry")
        val stream = try {
            openStream(uri, "w")
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
        return Entry(uri).also { entries[file.path] = it } to stream
    }

    private fun openStream(uri: Uri, mode: String): OutputStream =
        resolver.openOutputStream(uri, mode) ?: throw IOException("could not open $uri")

    /** Has Android read the finished file, so its date, size and thumbnail are right. */
    private fun rescan(uri: Uri) {
        @Suppress("DEPRECATION")
        val column = MediaStore.MediaColumns.DATA
        val path = runCatching {
            resolver.query(uri, arrayOf(column), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull() ?: return
        MediaScannerConnection.scanFile(context, arrayOf(path), null, null)
    }

    /** Never throws. After a failure it stops writing, and [finish] falls back to the received copy. */
    private class GalleryStream(private val entry: Entry, private val out: OutputStream) : OutputStream() {
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

        override fun write(b: ByteArray, off: Int, len: Int) = attempt {
            out.write(b, off, len)
            entry.written += len
        }

        override fun flush() = attempt { out.flush() }

        override fun close() {
            try {
                out.close()
            } catch (e: IOException) {
                entry.broken = true
            }
        }

        private inline fun attempt(action: () -> Unit) {
            if (entry.broken) return
            try {
                action()
            } catch (e: IOException) {
                entry.broken = true
            }
        }
    }
}
