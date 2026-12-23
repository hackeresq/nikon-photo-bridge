package com.hackeresq.photobridge.ftp

import org.apache.commons.net.ftp.FTP
import org.apache.commons.net.ftp.FTPClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.ServerSocket
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class FtpReceiverTest {
    private lateinit var dir: File
    private lateinit var receiver: FtpReceiver
    private var port = 0

    private val received = CopyOnWriteArrayList<File>()
    private val started = CopyOnWriteArrayList<File>()
    private val connected = CountDownLatch(1)
    private val disconnected = CountDownLatch(1)

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("bridge-test").toFile()
        port = ServerSocket(0).use { it.localPort }
        receiver = FtpReceiver(port, "nikon", "secret", dir, object : FtpReceiver.Events {
            override fun onCameraConnected(address: String) = connected.countDown()
            override fun onCameraDisconnected() = disconnected.countDown()
            override fun onUploadStarted(file: File) { started += file }
            override fun onFileReceived(file: File) { received += file }
            override fun onCommand(line: String) = Unit
        })
        receiver.start()
    }

    @After
    fun tearDown() {
        receiver.stop()
        dir.deleteRecursively()
    }

    /** The server reports a finished file just after it replies to the client, so wait for it. */
    private fun awaitReceived(count: Int) {
        val deadline = System.currentTimeMillis() + 5_000
        while (received.size < count && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertEquals(count, received.size)
    }

    private fun client(password: String = "secret"): Pair<FTPClient, Boolean> {
        val ftp = FTPClient()
        ftp.connect("127.0.0.1", port)
        val ok = ftp.login("nikon", password)
        return ftp to ok
    }

    @Test
    fun rejectsWrongPasswordAndAnonymous() {
        val (ftp, ok) = client("wrong")
        assertFalse(ok)
        ftp.disconnect()

        val anon = FTPClient()
        anon.connect("127.0.0.1", port)
        assertFalse(anon.login("anonymous", "x@y.z"))
        anon.disconnect()
    }

    @Test
    fun receivesAnUploadInPassiveMode() {
        val (ftp, ok) = client()
        assertTrue(ok)
        assertTrue(connected.await(5, TimeUnit.SECONDS))
        ftp.enterLocalPassiveMode()
        ftp.setFileType(FTP.BINARY_FILE_TYPE)

        val payload = ByteArray(300_000) { (it % 251).toByte() }
        assertTrue(ftp.storeFile("DSC_0001.JPG", payload.inputStream()))

        awaitReceived(1)
        assertEquals("DSC_0001.JPG", received[0].name)
        assertArrayEquals(payload, received[0].readBytes())

        ftp.logout()
        ftp.disconnect()
        assertTrue(disconnected.await(5, TimeUnit.SECONDS))
    }

    @Test
    fun receivesIntoSubfolderAndActiveMode() {
        val (ftp, ok) = client()
        assertTrue(ok)
        ftp.enterLocalActiveMode()
        ftp.setFileType(FTP.BINARY_FILE_TYPE)
        assertTrue(ftp.makeDirectory("100NCZ_5"))
        assertTrue(ftp.changeWorkingDirectory("100NCZ_5"))
        assertTrue(ftp.storeFile("DSC_0002.NEF", ByteArray(10).inputStream()))
        awaitReceived(1)
        assertEquals(listOf("DSC_0002.NEF"), received.map { it.name })
        assertEquals("100NCZ_5", received[0].parentFile!!.name)
        ftp.disconnect()
    }

    @Test
    fun waitsForRenameWhenUploadedUnderATemporaryName() {
        val (ftp, ok) = client()
        assertTrue(ok)
        ftp.enterLocalPassiveMode()
        assertTrue(ftp.storeFile("upload.tmp", ByteArray(10).inputStream()))
        ftp.noop() // the server has finished handling the upload once it answers this
        assertTrue(received.isEmpty())
        assertTrue(ftp.rename("upload.tmp", "DSC_0003.JPG"))
        awaitReceived(1)
        assertEquals(listOf("DSC_0003.JPG"), received.map { it.name })
        ftp.disconnect()
    }

    @Test
    fun fileGrowsOnDiskWhileTheUploadIsStillRunning() {
        val (ftp, ok) = client()
        assertTrue(ok)
        ftp.enterLocalPassiveMode()
        ftp.setFileType(FTP.BINARY_FILE_TYPE)
        val out = ftp.storeFileStream("DSC_0004.JPG")
        out.write(ByteArray(500_000))
        out.flush()

        val deadline = System.currentTimeMillis() + 5_000
        while ((started.firstOrNull()?.length() ?: 0) < 400_000 && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
        }
        assertEquals("DSC_0004.JPG", started.single().name)
        assertTrue(started.single().length() >= 400_000)
        assertTrue(received.isEmpty())

        out.close()
        assertTrue(ftp.completePendingCommand())
        awaitReceived(1)
        assertEquals(started.single(), received.single())
        ftp.disconnect()
    }

    @Test
    fun cannotEscapeTheStagingFolder() {
        val (ftp, ok) = client()
        assertTrue(ok)
        ftp.enterLocalPassiveMode()
        ftp.storeFile("../escaped.jpg", ByteArray(10).inputStream())
        assertFalse(File(dir.parentFile, "escaped.jpg").exists())
        ftp.disconnect()
    }
}
