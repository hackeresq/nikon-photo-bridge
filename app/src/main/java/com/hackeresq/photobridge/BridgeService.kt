package com.hackeresq.photobridge

import android.annotation.SuppressLint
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
import com.hackeresq.photobridge.location.CameraConnection
import com.hackeresq.photobridge.location.CameraWatch
import com.hackeresq.photobridge.location.ExifLocation
import com.hackeresq.photobridge.location.LocationShareService
import com.hackeresq.photobridge.location.LocationTracker
import com.hackeresq.photobridge.location.WifiStarter
import com.hackeresq.photobridge.remote.CameraControl
import com.hackeresq.photobridge.remote.CameraSession
import com.hackeresq.photobridge.remote.CatchUp
import com.hackeresq.photobridge.remote.GPhotoException
import com.hackeresq.photobridge.remote.NewPhotos
import com.hackeresq.photobridge.remote.PastPhotos
import com.hackeresq.photobridge.remote.PastState
import com.hackeresq.photobridge.remote.RemotePhase
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Keeps the camera's Wi-Fi joined while the bridge is switched on, and gets photos over it: either by
 * connecting to the camera, which remote control also uses, or by receiving what it sends over FTP.
 */
class BridgeService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val worker: ExecutorService = Executors.newSingleThreadExecutor()
    private val gallery by lazy { GalleryWriter(this) }
    private val problems by lazy { ProblemNotifier(this) }
    private var receiver: FtpReceiver? = null
    private var link: CameraLink? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var started = false
    private var tracker: LocationTracker? = null
    private var locationAllowed = false
    private var observers: Job? = null

    // Only for the direct connection.
    private var camera: Job? = null
    private var cameraNetwork: Network? = null
    private val newPhotos = NewPhotos()
    private val catchUp = CatchUp()

    private val stagingDir: File by lazy { File(getExternalFilesDir(null) ?: filesDir, "incoming") }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            shutDown()
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_WAKE && !started) {
            // It was just being switched off, which must not switch it on again.
            stopSelf(startId)
            return START_NOT_STICKY
        }
        val current = BridgeState.state.value.direct
        val direct = intent?.takeIf { it.hasExtra(EXTRA_DIRECT) }?.getBooleanExtra(EXTRA_DIRECT, true)
            ?: if (started) current else !Settings.load(this).useFtp
        val onlyPast = intent?.takeIf { it.hasExtra(EXTRA_ONLY_PAST) }?.getBooleanExtra(EXTRA_ONLY_PAST, false)
        if (started && direct != current) shutDown()
        if (started) {
            if (onlyPast == false && BridgeState.state.value.onlyPast) {
                BridgeState.update { it.copy(onlyPast = false) }
                BridgeState.log("Receiving switched on")
            }
            link?.wakeUp()
            // Started from the tile, Android only allows location once the app has been opened.
            if (tracker != null && !locationAllowed) {
                runCatching { goForeground() }
                followLocation(BridgeState.state.value.wifi)
            }
        } else {
            startUp(direct, onlyPast == true)
        }
        // Android may start it again later, which would be without the reason it was started for.
        return if (BridgeState.state.value.onlyPast) START_NOT_STICKY else START_STICKY
    }

    override fun onDestroy() {
        shutDown()
        scope.cancel()
        worker.shutdown()
        super.onDestroy()
    }

    /** Includes location if that is wanted and Android allows it at this moment. */
    private fun goForeground() {
        val notification = buildNotification(BridgeState.state.value)
        val connected = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        if (tracker != null) {
            try {
                ServiceCompat.startForeground(
                    this, NOTIFICATION_ID, notification, connected or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION,
                )
                locationAllowed = true
                return
            } catch (e: SecurityException) {
                BridgeState.log("Photos get no location until you open the app")
            }
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, connected)
    }

    private fun followLocation(wifi: WifiStatus) {
        if (!locationAllowed || !started || wifi == WifiStatus.RESTING) tracker?.pause() else tracker?.follow()
    }

    private fun startUp(direct: Boolean, onlyPast: Boolean) {
        val settings = Settings.load(this)
        // The camera keeps one connection at a time. If location was being shared, that connection is
        // used to ask for the camera's Wi-Fi.
        val wasSharing = LocationShareService.state.value.let { it.connected && !it.pairOnly }
        LocationShareService.stop(this, turnOnWifi = direct)
        locationAllowed = false
        tracker = if (settings.tagLocation) LocationTracker(this) else null
        createChannel()
        problems.clear()
        try {
            goForeground()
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
                direct = direct,
                onlyPast = onlyPast,
                wifi = if (settings.manageWifi) WifiStatus.SEARCHING else WifiStatus.MANUAL,
                phoneIp = if (settings.manageWifi || direct) null else currentWifiIp(),
                ftpPort = settings.ftpPort,
                ftpUser = settings.ftpUser,
                received = 0,
                log = it.log,
            )
        }
        CameraWatch.refresh(this)
        BridgeState.log(if (onlyPast) "Connecting for past photos" else "Receiving switched on")

        val watching = scope.launch { observe() }
        observers = watching
        if (!direct) startFtp(settings)
        scope.launch(watching) { joinCamera(settings, direct, wasSharing) }
    }

    private fun startFtp(settings: Settings) {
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
    }

    private suspend fun joinCamera(settings: Settings, direct: Boolean, wasSharing: Boolean): Unit = coroutineScope {
        // An earlier connection may still be letting go of the camera's Wi-Fi.
        CameraControl.state.first { it.phase != RemotePhase.DISCONNECTING }
        if (settings.manageWifi) {
            if (direct) CameraControl.begin(RemotePhase.JOINING_WIFI)
            val newLink = CameraLink(
                context = this@BridgeService,
                networks = { if (direct) it.directNetworks() else listOf(it.ftpNetwork()) },
                listener = linkListener,
                restAfterMs = REST_AFTER_MS,
            )
            link = newLink
            val obstacle = WifiStarter(this@BridgeService).obstacle
            if (direct && obstacle != null) BridgeState.log("Cannot turn on the camera's Wi-Fi: $obstacle")
            if (direct && obstacle == null) {
                val answered = CompletableDeferred<Unit>()
                launch {
                    var first = true
                    WifiStarter.keepAsking(BridgeState.state.map { it.wifi == WifiStatus.CONNECTED }, ::appIsOpen) { failed ->
                        turnOnCameraWifi(newLink, wasSharing && first, first, failed) { answered.complete(Unit) }.also {
                            first = false
                            answered.complete(Unit)
                        }
                    }
                }
                // Android asks the user about networks it does not know yet, so first find out which it will be.
                if (settings.directNetworks().any { it.bssid == null }) {
                    withTimeoutOrNull(ASK_FIRST_MS) { answered.await() }
                }
            }
            newLink.start()
        } else if (direct) {
            connectCamera(settings.cameraAddress, network = null)
        }
    }

    /** Returns whether the camera was asked. */
    private suspend fun turnOnCameraWifi(
        link: CameraLink, wasSharing: Boolean, first: Boolean, patient: Boolean, onAnswer: () -> Unit,
    ): Boolean {
        BridgeState.update { it.copy(bluetooth = if (wasSharing) BluetoothStep.CONNECTED else BluetoothStep.LOOKING) }
        try {
            return askForCameraWifi(link, wasSharing, first, patient, onAnswer)
        } finally {
            BridgeState.update { it.copy(bluetooth = null) }
        }
    }

    private suspend fun askForCameraWifi(
        link: CameraLink, wasSharing: Boolean, first: Boolean, patient: Boolean, onAnswer: () -> Unit,
    ): Boolean {
        val joined = { BridgeState.state.value.wifi == WifiStatus.CONNECTED }
        CameraControl.setPhase(RemotePhase.JOINING_WIFI) { getString(R.string.wifi_asking) }
        var asking: CameraNetwork? = null
        val expect = { network: CameraNetwork ->
            asking = network
            if (!joined()) link.expect(network.ssid)
            onAnswer()
        }
        // That connection may turn out to be gone, for example because the camera went to sleep.
        val handedOver = if (wasSharing) {
            withTimeoutOrNull(HAND_OVER_MS) { LocationShareService.cameraNetworks.first() }
        } else {
            null
        }
        handedOver?.let(expect)
        val asked = handedOver != null || WifiStarter(this).ask(patient, stillNeeded = { !joined() }, onNetwork = expect)
        if (asked) BridgeState.log("Asked the camera to turn on its Wi-Fi")
        // The network appears after Bluetooth has ended, so that is the time to look for it most often.
        if (handedOver != null) delay(CameraConnection.HANG_UP_MS)
        if (asked) asking?.let(expect)
        if (joined() || CameraControl.state.value.phase != RemotePhase.JOINING_WIFI) return asked
        val problem = if (asked) null else getString(R.string.wifi_not_asked)
        if (first) problem?.let(BridgeState::log)
        CameraControl.setPhase(RemotePhase.JOINING_WIFI) { problem }
        return asked
    }

    private suspend fun observe(): Unit = coroutineScope {
        launch {
            PastPhotos.state.map { it.step }.distinctUntilChanged().drop(1).collect { step ->
                if (step == PastState.Step.DONE) endIfUnused()
            }
        }
        launch { BridgeState.state.map { it.wifi }.distinctUntilChanged().collect(::followLocation) }
        launch {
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

    /** Ends a connection that was only for past photos, once they are copied and nobody is looking. */
    private fun endIfUnused() {
        val inUse = PastPhotos.copying || PastPhotos.screenOpen || CameraControl.screenOpen
        if (BridgeState.state.value.onlyPast && !inUse) stop(this)
    }

    /** Stays connected to the camera until [camera] is cancelled. Main thread only. */
    private fun connectCamera(address: String, network: Network?) {
        if (!started || (camera?.isActive == true && cameraNetwork == network)) return
        val previous = camera
        previous?.cancel()
        cameraNetwork = network
        camera = scope.launch {
            previous?.join()
            var wait = FIRST_RECONNECT_MS
            var failed = 0
            while (true) {
                CameraControl.begin(RemotePhase.CONNECTING)
                CameraControl.update { it.copy(message = BridgeState.state.value.cameraProblem) }
                try {
                    CameraSession(this@BridgeService, address, network, newPhotos, catchUp, cameraEvents).run()
                } catch (e: GPhotoException) {
                    if (BridgeState.state.value.cameraConnected) {
                        wait = FIRST_RECONNECT_MS
                        failed = 0
                    } else {
                        failed++
                    }
                    BridgeState.log(e.message ?: "The connection to the camera failed")
                    BridgeState.update { it.copy(cameraProblem = e.message) }
                    CameraControl.setPhase(RemotePhase.CONNECTING) { e.message }
                } finally {
                    releaseWakeLock()
                    BridgeState.update { it.copy(cameraConnected = false, uploading = null) }
                }
                val joined = link
                if (failed >= MAX_FAILED && joined != null && WifiStarter(this@BridgeService).possible) {
                    // Its Wi-Fi is still there but of no use, so ask for it again over Bluetooth.
                    BridgeState.log("Starting over with the camera's Wi-Fi")
                    joined.rejoin()
                    scope.launch { dropCamera(RemotePhase.JOINING_WIFI) }
                    return@launch
                }
                delay(wait)
                wait = (wait * 2).coerceAtMost(MAX_RECONNECT_MS)
            }
        }
    }

    /** The camera's Wi-Fi is gone, so there is nothing to reconnect to until it is back. */
    private fun dropCamera(phase: RemotePhase) {
        if (!started || !BridgeState.state.value.direct) return
        camera?.cancel()
        cameraNetwork = null
        CameraControl.setPhase(phase) { null }
    }

    private val cameraEvents = object : CameraSession.Host {
        @SuppressLint("WakelockTimeout") // Held while connected, because the app has to ask for new photos.
        override fun onConnected() {
            wakeLock?.acquire()
            BridgeState.log("Connected to the camera")
            BridgeState.update { it.copy(cameraConnected = true, cameraProblem = null) }
            // The user may have left while the phone was still joining the camera's Wi-Fi.
            scope.launch {
                delay(UNUSED_MS)
                endIfUnused()
            }
        }

        override fun onCopyStarted(file: File) {
            BridgeState.update { it.copy(uploading = file, uploadedBytes = 0) }
            scope.launch { followUpload(file) }
            scope.launch { tracker?.refine() }
        }

        override fun onCopied(file: File, past: Boolean) {
            if (!store(file, past)) throw IOException("this app cannot save this type of file")
        }

        override fun onCopyFailed(file: File, reason: String?) {
            BridgeState.log("Could not copy ${file.name}: $reason")
            problems.photoFailed(file.name)
            BridgeState.update { it.finished(file) }
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
    }

    private fun shutDown() {
        if (!started) return
        started = false
        if (PastPhotos.copying) PastPhotos.stop()
        observers?.cancel()
        tracker?.pause()
        val lastLink = link
        link = null
        val session = camera
        camera = null
        cameraNetwork = null
        if (BridgeState.state.value.direct) CameraControl.setPhase(RemotePhase.DISCONNECTING)
        // The session closes the camera on its way out, and only then may the Wi-Fi go.
        val letGo = {
            lastLink?.stop()
            CameraControl.closed()
        }
        if (session == null) letGo() else session.invokeOnCompletion { letGo() }
        session?.cancel()
        val ftp = receiver
        receiver = null
        worker.execute {
            runCatching { ftp?.stop() }
            stagingDir.listFiles()?.forEach { it.deleteRecursively() }
        }
        releaseWakeLock()
        wakeLock = null
        BridgeState.log(if (BridgeState.state.value.onlyPast) "Disconnected after past photos" else "Receiving switched off")
        BridgeState.update {
            it.copy(
                running = false,
                onlyPast = false,
                wifi = WifiStatus.OFF,
                phoneIp = null,
                cameraConnected = false,
                uploading = null,
                serverError = null,
                cameraProblem = null,
                bluetooth = null,
            )
        }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        CameraWatch.refresh(this)
    }

    private val linkListener = object : CameraLink.Listener {
        override fun onSearching() {
            BridgeState.update { it.copy(wifi = WifiStatus.SEARCHING, phoneIp = null) }
        }

        override fun onJoined(network: Network, properties: LinkProperties) {
            BridgeState.update { it.copy(wifi = WifiStatus.CONNECTED, phoneIp = properties.phoneIp) }
            val address = properties.hostIp ?: return // still waiting for an address
            if (BridgeState.state.value.direct) scope.launch { connectCamera(address, network) }
        }

        override fun onLeft() {
            BridgeState.update { it.copy(wifi = WifiStatus.SEARCHING, phoneIp = null) }
            scope.launch { dropCamera(RemotePhase.JOINING_WIFI) }
        }

        override fun onResting() {
            BridgeState.update { it.copy(wifi = WifiStatus.RESTING, phoneIp = null) }
            scope.launch { endIfUnused() }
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
            scope.launch { tracker?.refine() }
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

    private fun locationFor(file: File): ExifLocation.Patch? {
        val tracker = tracker ?: return null
        val photo = ExifLocation.read(file) ?: return null // RAW files and videos stay as they are
        val fix = photo.takenAt()?.let(tracker::at)
        if (fix == null) {
            BridgeState.log("No location for ${file.name}: the phone's location at that time is not known")
            return null
        }
        return photo.with(fix).also { if (it == null) BridgeState.log("${file.name} has no room for a location") }
    }

    /** Puts a complete photo in the gallery. Returns false for files the gallery does not hold. */
    private fun store(file: File, past: Boolean = false): Boolean {
        val uri = gallery.finish(file, locationFor(file)) ?: return false
        val settings = Settings.load(this)
        if (settings.awaitingFirstPhoto) Settings.save(this, settings.copy(awaitingFirstPhoto = false))
        problems.photoArrived(file.name)
        // There can be hundreds of past photos, so those share a line.
        if (!past) BridgeState.log("Saved ${file.name} (${file.length() / 1024} KB)")
        BridgeState.update {
            it.finished(file).copy(received = it.received + 1, lastName = file.name, lastUri = uri)
        }
        return true
    }

    private fun finishFile(file: File) {
        try {
            store(file)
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
            if (BridgeState.state.value.uploading == null) releaseWakeLock()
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
        private const val ACTION_WAKE = "com.hackeresq.photobridge.WAKE"
        private const val EXTRA_DIRECT = "direct"
        private const val EXTRA_ONLY_PAST = "onlyPast"
        private const val UNUSED_MS = 10_000L
        private const val ASK_FIRST_MS = 12_000L
        private const val HAND_OVER_MS = 10_000L
        private const val FIRST_RECONNECT_MS = 2_000L
        private const val MAX_FAILED = 3
        private const val MAX_RECONNECT_MS = 30_000L
        private const val REST_AFTER_MS = 15 * 60_000L
        private const val TRANSFER_WAKE_MS = 120_000L
        private const val PROGRESS_INTERVAL_MS = 150L
        private const val STAGING_KEEP_MS = 120_000L

        /** [direct] overrides the way of transferring photos that is chosen in settings. */
        fun start(context: Context, direct: Boolean? = null) {
            val intent = Intent(context, BridgeService::class.java)
            if (direct != null) intent.putExtra(EXTRA_DIRECT, direct)
            context.startForegroundService(intent)
        }

        /** Looks for the camera right away if it was resting. Does nothing if the service is off. */
        fun wake(context: Context) {
            context.startService(Intent(context, BridgeService::class.java).setAction(ACTION_WAKE))
        }

        /** Switches receiving on, also if there is already a connection that is only for past photos. */
        fun receive(context: Context) {
            val intent = Intent(context, BridgeService::class.java)
                .putExtra(EXTRA_DIRECT, !Settings.load(context).useFtp)
                .putExtra(EXTRA_ONLY_PAST, false)
            context.startForegroundService(intent)
        }

        /** Connects without switching receiving on. */
        fun startForPastPhotos(context: Context) {
            val intent = Intent(context, BridgeService::class.java)
                .putExtra(EXTRA_DIRECT, true)
                .putExtra(EXTRA_ONLY_PAST, true)
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            context.startService(Intent(context, BridgeService::class.java).setAction(ACTION_STOP))
        }
    }
}
