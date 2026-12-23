package com.hackeresq.photobridge.ftp

import org.apache.ftpserver.ConnectionConfigFactory
import org.apache.ftpserver.FtpServer
import org.apache.ftpserver.FtpServerFactory
import org.apache.ftpserver.ftplet.Authentication
import org.apache.ftpserver.ftplet.AuthenticationFailedException
import org.apache.ftpserver.ftplet.DefaultFtplet
import org.apache.ftpserver.ftplet.FtpReply
import org.apache.ftpserver.ftplet.FtpRequest
import org.apache.ftpserver.ftplet.FtpSession
import org.apache.ftpserver.ftplet.Ftplet
import org.apache.ftpserver.ftplet.FtpletResult
import org.apache.ftpserver.ftplet.User
import org.apache.ftpserver.ftplet.UserManager
import org.apache.ftpserver.listener.ListenerFactory
import org.apache.ftpserver.usermanager.UsernamePasswordAuthentication
import org.apache.ftpserver.usermanager.impl.BaseUser
import org.apache.ftpserver.usermanager.impl.ConcurrentLoginPermission
import org.apache.ftpserver.usermanager.impl.TransferRatePermission
import org.apache.ftpserver.usermanager.impl.WritePermission
import java.io.File
import java.security.MessageDigest
import java.util.Collections
import java.util.UUID

/**
 * A single-user FTP server that receives files from the camera into [stagingDir].
 *
 * Plain JVM code with no Android dependencies, so it can be unit tested off-device.
 */
class FtpReceiver(
    private val port: Int,
    private val username: String,
    private val password: String,
    private val stagingDir: File,
    private val events: Events,
    private val mirror: UploadMirror = UploadMirror { _, _ -> null },
) {
    interface Events {
        fun onCameraConnected(address: String)
        fun onCameraDisconnected()
        /** [file] fills up on disk while the transfer runs. It may not exist yet. */
        fun onUploadStarted(file: File)
        fun onFileReceived(file: File)
        /** The transfer of [file] stopped early. The camera may send it again. */
        fun onUploadInterrupted(file: File)
        fun onCommand(line: String)
    }

    private var server: FtpServer? = null
    private val sessions = Collections.synchronizedSet(HashSet<UUID>())

    @Synchronized
    fun start() {
        if (server != null) return
        stagingDir.mkdirs()

        val listener = ListenerFactory().also {
            it.port = port
            // The camera keeps one control connection open between shots. Never time it out.
            it.idleTimeout = 0
        }
        val factory = FtpServerFactory().also {
            it.addListener("default", listener.createListener())
            it.userManager = SingleUserManager(username, password, stagingDir)
            it.fileSystem = MirroredFileSystem(mirror)
            it.ftplets = mutableMapOf<String, Ftplet>("bridge" to BridgeFtplet())
            it.connectionConfig = ConnectionConfigFactory().apply {
                isAnonymousLoginEnabled = false
                maxLogins = 10
                maxLoginFailures = 5
            }.createConnectionConfig()
        }
        server = factory.createServer().also { it.start() }
    }

    @Synchronized
    fun stop() {
        server?.stop()
        server = null
        sessions.clear()
    }

    private inner class BridgeFtplet : DefaultFtplet() {
        // The base class returns null for commands it has no hook for, hence the nullable type.
        override fun beforeCommand(session: FtpSession, request: FtpRequest): FtpletResult? {
            val command = request.command.uppercase()
            val shown = if (command == "PASS") "PASS ****" else request.requestLine
            events.onCommand(shown)
            return super.beforeCommand(session, request)
        }

        override fun afterCommand(session: FtpSession, request: FtpRequest, reply: FtpReply?): FtpletResult? {
            // The library calls onUploadEnd for failed uploads too. Only the reply tells them apart.
            if (request.command.equals("STOR", ignoreCase = true) && reply?.isPositive != true) {
                target(session, request.argument)?.let(events::onUploadInterrupted)
                return FtpletResult.DEFAULT
            }
            return super.afterCommand(session, request, reply)
        }

        override fun onLogin(session: FtpSession, request: FtpRequest): FtpletResult {
            if (session.isLoggedIn && sessions.add(session.sessionId)) {
                events.onCameraConnected(session.clientAddress?.address?.hostAddress ?: "?")
            }
            return FtpletResult.DEFAULT
        }

        override fun onDisconnect(session: FtpSession): FtpletResult {
            if (sessions.remove(session.sessionId) && sessions.isEmpty()) {
                events.onCameraDisconnected()
            }
            return FtpletResult.DEFAULT
        }

        override fun onUploadStart(session: FtpSession, request: FtpRequest): FtpletResult {
            target(session, request.argument)?.let(events::onUploadStarted)
            return FtpletResult.DEFAULT
        }

        override fun onUploadEnd(session: FtpSession, request: FtpRequest): FtpletResult {
            val file = resolve(session, request.argument)
            // Some clients upload under a temporary name and rename afterwards.
            // Only hand over files that already look like media; the rest wait for a rename.
            if (file != null && MediaTypes.isMedia(file.name)) events.onFileReceived(file)
            return FtpletResult.DEFAULT
        }

        override fun onRenameEnd(session: FtpSession, request: FtpRequest): FtpletResult {
            val file = resolve(session, request.argument)
            if (file != null && MediaTypes.isMedia(file.name)) events.onFileReceived(file)
            return FtpletResult.DEFAULT
        }

        private fun resolve(session: FtpSession, argument: String?): File? =
            target(session, argument)?.takeIf { it.isFile }

        private fun target(session: FtpSession, argument: String?): File? {
            if (argument.isNullOrBlank()) return null
            return runCatching {
                session.fileSystemView.getFile(argument)?.physicalFile as? File
            }.getOrNull()
        }
    }

    private class SingleUserManager(
        name: String,
        private val password: String,
        home: File,
    ) : UserManager {
        private val user = BaseUser().apply {
            this.name = name
            this.homeDirectory = home.absolutePath
            this.maxIdleTime = 0
            this.enabled = true
            this.authorities = listOf(
                WritePermission(),
                ConcurrentLoginPermission(10, 10),
                TransferRatePermission(0, 0),
            )
        }

        override fun getUserByName(username: String?): User? = user.takeIf { it.name == username }
        override fun getAllUserNames(): Array<String> = arrayOf(user.name)
        override fun delete(username: String?) = Unit
        override fun save(user: User?) = Unit
        override fun doesExist(username: String?): Boolean = user.name == username
        override fun getAdminName(): String = "admin"
        override fun isAdmin(username: String?): Boolean = false

        override fun authenticate(authentication: Authentication?): User {
            if (authentication is UsernamePasswordAuthentication &&
                authentication.username == user.name &&
                MessageDigest.isEqual(
                    (authentication.password ?: "").toByteArray(),
                    password.toByteArray(),
                )
            ) {
                return user
            }
            throw AuthenticationFailedException("Authentication failed")
        }
    }
}
