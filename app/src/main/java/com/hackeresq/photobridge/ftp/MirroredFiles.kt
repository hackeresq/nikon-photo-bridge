package com.hackeresq.photobridge.ftp

import org.apache.ftpserver.filesystem.nativefs.NativeFileSystemFactory
import org.apache.ftpserver.ftplet.FileSystemFactory
import org.apache.ftpserver.ftplet.FileSystemView
import org.apache.ftpserver.ftplet.FtpFile
import org.apache.ftpserver.ftplet.User
import java.io.File
import java.io.IOException
import java.io.OutputStream

/** Where uploads are written as they arrive, alongside the receiver's own working copy. */
fun interface UploadMirror {
    /**
     * Opens the second destination for [file], to be written from [offset] onwards.
     * Returns null to skip it. The stream must not throw: a failing mirror may not stop the upload.
     */
    fun open(file: File, offset: Long): OutputStream?
}

/** The normal file system, except that everything uploaded is also written to [mirror]. */
internal class MirroredFileSystem(private val mirror: UploadMirror) : FileSystemFactory {
    private val files = NativeFileSystemFactory()

    override fun createFileSystemView(user: User): FileSystemView = View(files.createFileSystemView(user), mirror)

    private class View(private val inner: FileSystemView, private val mirror: UploadMirror) : FileSystemView by inner {
        override fun getFile(file: String): FtpFile? = inner.getFile(file)?.let { MirroredFile(it, mirror) }
    }

    private class MirroredFile(private val inner: FtpFile, private val mirror: UploadMirror) : FtpFile by inner {
        // The library casts the destination to its own class.
        override fun move(destination: FtpFile): Boolean =
            inner.move((destination as? MirroredFile)?.inner ?: destination)

        override fun createOutputStream(offset: Long): OutputStream {
            val main = inner.createOutputStream(offset)
            val second = (inner.physicalFile as? File)?.let { mirror.open(it, offset) } ?: return main
            return TeeOutputStream(main, second)
        }
    }

    private class TeeOutputStream(private val main: OutputStream, private val second: OutputStream) : OutputStream() {
        private var closed = false

        override fun write(b: Int) {
            main.write(b)
            second.write(b)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            main.write(b, off, len)
            second.write(b, off, len)
        }

        override fun flush() {
            main.flush()
            second.flush()
        }

        @Throws(IOException::class)
        override fun close() {
            if (closed) return
            closed = true
            try {
                main.close()
            } finally {
                second.close()
            }
        }
    }
}
