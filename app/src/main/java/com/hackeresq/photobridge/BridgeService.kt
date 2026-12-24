package com.hackeresq.photobridge

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.hackeresq.photobridge.ftp.FtpReceiver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** Runs the FTP receiver and the camera Wi-Fi link while the bridge is switched on. */
class BridgeService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val worker: ExecutorService = Executors.newSingleThreadExecutor()
    private val gallery by lazy { GalleryWriter(this) }
    private val problems by lazy { ProblemNotifier(this) }
    private var receiver: FtpReceiver? = null
    private var link: CameraLink? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var started = false

    private val stagingDir: File by lazy { File(getExternalFilesDir(null) ?: filesDir, "incoming") }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            shutDown()
            stopSelf()
            return START_NOT_STICKY
        }
        if (started) link?.wakeUp() else startUp()
        return START_STICKY
    }

    override fun onDestroy() {
        shutDown()
        scope.cancel()
        worker.shutdown()
        super.onDestroy()
    }

    private fun startUp() {
        val settings = Settings.load(this)
        createChannel()
        problems.clear()
        try {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                buildNotification(BridgeState.state.value),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
            )
        } catch (e: RuntimeException) {
            // Android refuses this when the system restarts the service in the background.
            BridgeState.log("Could not start in the background: ${e.message}")
            stopSelf()
            return
        }
        started = true

        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "photobridge:transfer")
            .apply { setReferenceCounted(false) }

        BridgeState.update {
            UiState(
                running = true,
                wifi = if (settings.manageWifi) WifiStatus.SEARCHING else WifiStatus.MANUAL,
                phoneIp = if (settings.manageWifi) null else currentWifiIp(),
                ftpPort = settings.ftpPort,
                ftpUser = settings.ftpUser,
                received = 0,
                log = it.log,
            )
        }
        BridgeState.log("Bridge started")

        val ftp = FtpReceiver(
            port = settings.ftpPort,
            username = settings.ftpUser,
            password = settings.ftpPassword,
            stagingDir = stagingDir,
            events = ftpEvents,
            mirror = gallery,
        )
        receiver = ftp
        worker.execute {
            stagingDir.listFiles()?.forEach { it.deleteRecursively() }
            try {
                ftp.start()
                BridgeState.log("FTP receiver listening on port ${settings.ftpPort}")
            } catch (e: Exception) {
                BridgeState.log("FTP receiver failed to start: ${e.message}")
                BridgeState.update { it.copy(serverError = e.message ?: e.javaClass.simpleName) }
                problems.show(getString(R.string.problem_receiver))
            }
        }

        if (settings.manageWifi) {
            link = CameraLink(
                context = this,
                ssid = settings.ssid,
                passphrase = settings.wifiKey,
                wpa3 = settings.wpa3,
                listener = linkListener,
                restAfterMs = REST_AFTER_MS,
            ).also { it.start() }
        }

        scope.launch {
            BridgeState.state
                .map { Triple(it.wifi, it.cameraConnected, it.received) }
                .distinctUntilChanged()
                .collect {
                    if (started) {
                        getSystemService(NotificationManager::class.java)
                            .notify(NOTIFICATION_ID, buildNotification(BridgeState.state.value))
                    }
                }
        }
    }

    private fun shutDown() {
        if (!started) return
        started = false
        link?.stop()
        link = null
        val ftp = receiver
        receiver = null
        worker.execute {
            runCatching { ftp?.stop() }
            stagingDir.listFiles()?.forEach { it.deleteRecursively() }
        }
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        BridgeState.log("Bridge stopped")
        BridgeState.update {
            it.copy(
                running = false,
                wifi = WifiStatus.OFF,
                phoneIp = null,
                cameraConnected = false,
                uploading = null,
                serverError = null,
            )
        }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    }

    private val linkListener = object : CameraLink.Listener {
        override fun onSearching() {
            BridgeState.update { it.copy(wifi = WifiStatus.SEARCHING, phoneIp = null) }
        }

        override fun onJoined(network: Network, properties: LinkProperties) {
            BridgeState.update { it.copy(wifi = WifiStatus.CONNECTED, phoneIp = properties.phoneIp) }
        }

        override fun onLeft() {
            BridgeState.update { it.copy(wifi = WifiStatus.SEARCHING, phoneIp = null) }
        }

        override fun onResting() {
            BridgeState.update { it.copy(wifi = WifiStatus.RESTING, phoneIp = null) }
        }
    }

    private val ftpEvents = object : FtpReceiver.Events {
        override fun onCameraConnected(address: String) {
            BridgeState.log("Camera logged in from $address")
            BridgeState.update {
                it.copy(cameraConnected = true, phoneIp = it.phoneIp ?: currentWifiIp())
            }
        }

        override fun onCameraDisconnected() {
            BridgeState.log("Camera disconnected")
            BridgeState.update { it.copy(cameraConnected = false, uploading = null) }
        }

        override fun onUploadStarted(file: File) {
            // Keep the CPU awake for the length of one transfer, not for the whole session.
            wakeLock?.acquire(TRANSFER_WAKE_MS)
            BridgeState.update { it.copy(uploading = file, uploadedBytes = 0) }
            scope.launch { followUpload(file) }
        }

        override fun onFileReceived(file: File) {
            worker.execute { finishFile(file) }
        }

        override fun onUploadInterrupted(file: File) {
            BridgeState.log("${file.name} was cut off, the photo may be incomplete")
            problems.photoFailed(file.name)
            BridgeState.update { it.finished(file) }
        }

        override fun onCommand(line: String) {
            BridgeState.log("> $line")
        }
    }

    /** Publishes how much of [file] has arrived until the upload ends or another one starts. */
    private suspend fun followUpload(file: File) {
        while (BridgeState.state.value.uploading == file) {
            val size = withContext(Dispatchers.IO) { file.length() }
            BridgeState.update { if (it.uploading == file) it.copy(uploadedBytes = size) else it }
            delay(PROGRESS_INTERVAL_MS)
        }
    }

    /** Clears the upload in progress, unless the camera has already moved on to the next file. */
    private fun UiState.finished(file: File) =
        if (uploading == file) copy(uploading = null, uploadedBytes = 0) else this

    private fun finishFile(file: File) {
        try {
            val uri = gallery.finish(file)
            if (uri != null) {
                val settings = Settings.load(this)
                if (settings.awaitingFirstPhoto) Settings.save(this, settings.copy(awaitingFirstPhoto = false))
                problems.photoArrived(file.name)
                BridgeState.log("Saved ${file.name} (${file.length() / 1024} KB)")
                BridgeState.update {
                    it.finished(file).copy(received = it.received + 1, lastName = file.name, lastUri = uri)
                }
            }
        } catch (e: Exception) {
            BridgeState.log("Could not save ${file.name}: ${e.message}")
            problems.photoFailed(file.name)
            BridgeState.update { it.finished(file) }
        } finally {
            // Leave the received copy in place briefly in case the camera checks it, then clear it.
            val cutoff = System.currentTimeMillis() - STAGING_KEEP_MS
            stagingDir.walkBottomUp()
                .filter { it.isFile && it != file && it.lastModified() < cutoff }
                .forEach { it.delete() }
            if (BridgeState.state.value.uploading == null) wakeLock?.let { if (it.isHeld) it.release() }
        }
    }

    /** The phone's address on whichever Wi-Fi network it is currently using. */
    private fun currentWifiIp(): String? {
        val connectivity = getSystemService(ConnectivityManager::class.java)
        @Suppress("DEPRECATION")
        return connectivity.allNetworks.firstNotNullOfOrNull { network ->
            val caps = connectivity.getNetworkCapabilities(network)
            if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true) return@firstNotNullOfOrNull null
            connectivity.getLinkProperties(network)?.phoneIp
        }
    }

    private fun createChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.channel_name),
            NotificationManager.IMPORTANCE_LOW,
        )
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun buildNotification(state: UiState): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, BridgeService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val status = when {
            state.cameraConnected -> "Camera connected"
            state.wifi == WifiStatus.SEARCHING -> "Looking for camera Wi-Fi"
            state.wifi == WifiStatus.RESTING -> "Camera away, checking now and then"
            else -> "Waiting for camera"
        }
        val count = if (state.received == 1) "1 photo" else "${state.received} photos"
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_bridge)
            .setContentTitle(status)
            .setContentText("$count received")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(0, getString(R.string.stop), stop)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "bridge"
        private const val NOTIFICATION_ID = 1
        private const val ACTION_STOP = "com.hackeresq.photobridge.STOP"
        private const val REST_AFTER_MS = 15 * 60_000L
        private const val TRANSFER_WAKE_MS = 120_000L
        private const val PROGRESS_INTERVAL_MS = 150L
        private const val STAGING_KEEP_MS = 120_000L

        fun start(context: Context) {
            context.startForegroundService(Intent(context, BridgeService::class.java))
        }

        fun stop(context: Context) {
            context.startService(Intent(context, BridgeService::class.java).setAction(ACTION_STOP))
        }
    }
}
