package com.hackeresq.photobridge.location

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.LocationListener
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.edit
import com.hackeresq.photobridge.BridgeService
import com.hackeresq.photobridge.BridgeState
import com.hackeresq.photobridge.CameraBattery
import com.hackeresq.photobridge.CameraNetwork
import com.hackeresq.photobridge.MainActivity
import com.hackeresq.photobridge.R
import com.hackeresq.photobridge.Settings
import com.hackeresq.photobridge.appIsOpen
import com.hackeresq.photobridge.UiState
import com.hackeresq.photobridge.remote.CameraControl
import com.hackeresq.photobridge.remote.RemotePhase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.time.LocalTime
import java.time.format.DateTimeFormatter

enum class SharePhase { OFF, LOOKING, CONNECTING, PAIRING, SHARING }

data class ShareState(
    val phase: SharePhase = SharePhase.OFF,
    /** Why sharing stopped, if it was not the user's doing. */
    val problem: String? = null,
    /** Milliseconds since 1970, or null if nothing was sent since sharing started. */
    val lastSent: Long? = null,
    val log: List<String> = emptyList(),
    /** Only pairing, without sharing a location afterwards. */
    val pairOnly: Boolean = false,
    /** Started by itself when the app opened, and ends with the Bluetooth connection. */
    val automatic: Boolean = false,
    /** The camera has answered over Bluetooth and the connection is open. */
    val connected: Boolean = false,
)

/** The phone's pairing with the camera's Bluetooth, separate from everything Wi-Fi. */
class PairingStore(context: Context) {
    private val prefs = context.getSharedPreferences("camera-bluetooth", Context.MODE_PRIVATE)

    /** How this phone introduces itself. Never changes, as the camera may keep looking for the first one. */
    val identity: PhoneIdentity
        get() {
            if (!prefs.contains("device")) {
                val new = PhoneIdentity.create()
                prefs.edit { putInt("device", new.device).putInt("nonce", new.nonce).putBoolean("paired", false) }
            }
            return PhoneIdentity(prefs.getInt("device", 0), prefs.getInt("nonce", 0))
        }

    /** Older versions only saved an identity once pairing was complete. */
    val paired: Boolean get() = prefs.getBoolean("paired", prefs.contains("device"))
    val cameraName: String? get() = prefs.getString("camera", null)

    fun pairedWith(name: String?) = prefs.edit { putBoolean("paired", true).putString("camera", name) }
}

/** Keeps sending the phone's location to the camera over Bluetooth until it is stopped. */
class LocationShareService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val phone by lazy { PhoneLocation(this) }
    private val pairings by lazy { PairingStore(this) }
    private val finder by lazy { CameraFinder(this, ::log) }
    private var sharing: Job? = null
    private var updates: Job? = null
    @Volatile private var wifiWanted = false
    /** Started by [CameraWatch], with the app closed. */
    private var inBackground = false
    private var reached = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            wifiWanted = intent.getBooleanExtra(EXTRA_TURN_ON_WIFI, false)
            if (intent.getBooleanExtra(EXTRA_BY_USER, false)) CameraWatch.pause(this)
            sharing?.cancel() ?: stopSelf()
        } else if (intent?.action == ACTION_PAIR) {
            sharing?.cancel()
            startSharing(pairOnly = true)
        } else if (sharing?.isActive != true) {
            inBackground = intent?.action == ACTION_BACKGROUND
            startSharing(automatic = inBackground || intent?.action == ACTION_AUTOMATIC)
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        update { it.copy(phase = SharePhase.OFF, connected = false) }
        val result = when {
            state.value.lastSent != null -> "Location sent, and the connection has ended"
            else -> state.value.run { problem ?: log.lastOrNull()?.substringAfter("  ") }.orEmpty()
        }
        CameraWatch.sharingEnded(this, reached.takeIf { inBackground }, result)
        super.onDestroy()
    }

    private fun startSharing(pairOnly: Boolean = false, automatic: Boolean = false) {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.channel_location), NotificationManager.IMPORTANCE_LOW),
        )
        try {
            ServiceCompat.startForeground(
                this, NOTIFICATION_ID, notification(SharePhase.LOOKING, pairOnly),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION,
            )
        } catch (e: RuntimeException) {
            update { ShareState(problem = "Android did not allow this to start: ${e.message}", pairOnly = pairOnly, log = it.log) }
            stopSelf()
            return
        }
        if (automatic && BridgeState.state.value.running) {
            // The bridge was started first, and the camera keeps one connection at a time.
            stopSelf()
            return
        }
        update { ShareState(phase = SharePhase.LOOKING, pairOnly = pairOnly, automatic = automatic, log = it.log) }
        CameraWatch.refresh(this) // the camera is not to be looked for twice
        updates?.cancel()
        updates = scope.launch {
            state.map { it.phase }.distinctUntilChanged().collect { phase ->
                if (phase != SharePhase.OFF) {
                    getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(phase, pairOnly))
                }
            }
        }
        wifiWanted = false
        val previous = sharing
        sharing = scope.launch {
            var problem: String? = null
            try {
                previous?.join() // it may still be waiting for the camera's Wi-Fi
                if (BridgeState.state.value.running) BridgeService.stop(this@LocationShareService)
                BridgeState.state.first { !it.running }
                CameraControl.state.first { it.phase == RemotePhase.OFF }
                when {
                    pairOnly -> pair()
                    automatic -> shareAutomatically()
                    else -> share()
                }
            } catch (e: CameraRefused) {
                problem = e.message
            } catch (e: IOException) {
                problem = e.message
            } catch (e: SecurityException) {
                problem = "Bluetooth or location access was taken away."
            }
            problem?.let(::log)
            update { it.copy(phase = SharePhase.OFF, problem = problem) }
        }.also { job ->
            // Sharing may already have been started again by the time this one has let go of the camera.
            job.invokeOnCompletion { if (sharing === job || sharing == null) stopSelf() }
        }
    }

    private suspend fun share() {
        var rejected = 0
        while (true) {
            try {
                val connection = connect()
                try {
                    sendUntilDisconnected(connection) { rejected = 0 }
                } finally {
                    leave(connection)
                }
            } catch (e: LocationRejected) {
                log(e.message.orEmpty())
                // The camera sometimes needs a fresh connection before it takes a location.
                if (++rejected == MAX_REJECTED) {
                    throw CameraRefused(
                        "The camera does not accept a location. Pair again in settings.",
                    )
                }
            } catch (e: IOException) {
                log(e.message.orEmpty())
            }
            update { it.copy(phase = SharePhase.LOOKING) }
            delay(RETRY_MS)
        }
    }

    /** With the app open this connects again after the camera was switched off and on. Otherwise it ends. */
    private suspend fun shareAutomatically() {
        var rejected = 0
        do {
            try {
                shareWhileConnected()
                rejected = 0
            } catch (e: LocationRejected) {
                if (++rejected == MAX_REJECTED) throw e
                log(e.message.orEmpty())
            } catch (e: IOException) {
                log(e.message.orEmpty())
            }
            update { it.copy(phase = SharePhase.LOOKING) }
            delay(RETRY_MS)
        } while (appIsOpen())
    }

    /** Sends the location now and then until the camera ends the connection, or gives up if it is not there. */
    private suspend fun shareWhileConnected() {
        val camera = withTimeoutOrNull(AUTOMATIC_SEARCH_MS) { finder.findPaired(pairings.identity, pairings.cameraName) }
        if (camera == null) {
            log("Camera not found")
            return
        }
        update { it.copy(phase = SharePhase.CONNECTING) }
        val connection = open(camera, pairings.identity)
        reached = true
        // A phone in a pocket sleeps, and its timers stand still then. A new location wakes it.
        val moments = Channel<Unit>(Channel.CONFLATED)
        val listener = LocationListener {
            CameraWatch.keepAwake(this)
            moments.trySend(Unit)
        }
        try {
            phone.follow(listener, AUTOMATIC_INTERVAL_MS, precise = true)
            while (true) {
                val fix = phone.lastRecent()
                    ?: phone.current(FIX_TIMEOUT_MS)
                if (fix != null) {
                    connection.send(fix.copy(time = System.currentTimeMillis()))
                    update { it.copy(phase = SharePhase.SHARING, lastSent = System.currentTimeMillis()) }
                }
                lookAfter(connection)
                if (connection.endsBefore(moments, if (fix != null) AUTOMATIC_INTERVAL_MS else SEND_INTERVAL_MS)) break
            }
            log("The camera ended the connection")
        } finally {
            phone.unfollow(listener)
            leave(connection)
        }
    }

    /** Waits for the next of [moments], but at most [timeoutMs]. Returns whether the connection dropped. */
    private suspend fun CameraConnection.endsBefore(moments: Channel<Unit>, timeoutMs: Long): Boolean = coroutineScope {
        val ended = async { endsWithin(Long.MAX_VALUE) }
        val dropped = withTimeoutOrNull(timeoutMs) {
            select {
                ended.onAwait { it }
                moments.onReceive { false }
            }
        }
        ended.cancel()
        dropped == true
    }

    private suspend fun connect(): CameraConnection {
        update { it.copy(phase = SharePhase.LOOKING) }
        val identity = pairings.identity
        if (pairings.paired) {
            val camera = finder.findPaired(identity, pairings.cameraName)
            update { it.copy(phase = SharePhase.CONNECTING) }
            return open(camera, identity)
        }
        val camera = pair()
        delay(1_000)
        return open(camera, identity)
    }

    private suspend fun pair(): FoundCamera {
        val identity = pairings.identity
        val camera = finder.findNew()
            ?: throw CameraRefused("No camera found that is ready to pair. Start pairing on the camera, then try again.")
        update { it.copy(phase = SharePhase.PAIRING) }
        val first = try {
            open(camera, identity)
        } catch (e: IOException) {
            throw CameraRefused("${e.message}. Start pairing on the camera again.")
        }
        // The camera only offers the second half of pairing once this connection is closed. It stays on
        // its pairing screen and does not remember this phone until that is done.
        first.close()
        update { it.copy(connected = false) }
        if (finder.isBonded(camera.name)) finder.forget(camera.name)
        delay(1_500)
        finder.bond(camera.name)
        pairings.pairedWith(camera.name)
        return camera
    }

    private suspend fun open(camera: FoundCamera, identity: PhoneIdentity): CameraConnection =
        CameraConnection.openAs(this, camera.device, identity, ::log).also {
            CameraBattery.percent.value = null
            update { it.copy(connected = true) }
        }

    private suspend fun lookAfter(connection: CameraConnection) {
        if (Settings.load(this).setClock) connection.setClock()
        connection.checkBattery(this)
    }

    private suspend fun sendUntilDisconnected(connection: CameraConnection, onSent: () -> Unit) {
        val fixes = Channel<Fix>(Channel.CONFLATED)
        val listener = LocationListener { fixes.trySend(it.toFix()) }
        phone.follow(listener, SEND_INTERVAL_MS, precise = true)
        try {
            var latest = phone.lastRecent()
            while (true) {
                val fix = latest
                if (fix != null) {
                    // Sending also shows whether the camera is still there, so repeat it when standing still.
                    connection.send(fix.copy(time = System.currentTimeMillis()))
                    onSent()
                    update { it.copy(phase = SharePhase.SHARING, lastSent = System.currentTimeMillis()) }
                }
                lookAfter(connection)
                latest = withTimeoutOrNull(SEND_INTERVAL_MS * 2) { fixes.receive() } ?: latest
            }
        } finally {
            phone.unfollow(listener)
        }
    }

    /** Runs when the user stops sharing as well, so nothing here may wait on the cancelled job. */
    private suspend fun leave(connection: CameraConnection) {
        update { it.copy(connected = false) }
        if (wifiWanted) {
            wifiWanted = false
            update { it.copy(phase = SharePhase.OFF) }
            withContext(NonCancellable) {
                runCatching {
                    connection.shareBeforeWifi(this@LocationShareService, phone.lastRecent())
                    connection.turnOnWifi {
                        Settings.rememberBluetoothNetwork(this@LocationShareService, it)
                        _cameraNetworks.tryEmit(it)
                    }
                }.onFailure {
                    log("Camera Wi-Fi not turned on: ${it.message}")
                    _cameraNetworks.tryEmit(null)
                }
            }
        }
        connection.close()
    }

    private fun notification(phase: SharePhase, pairOnly: Boolean): Notification {
        val open = PendingIntent.getActivity(
            this, 4, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 5, stopIntent(this, false).putExtra(EXTRA_BY_USER, true), PendingIntent.FLAG_IMMUTABLE,
        )
        val title = when {
            pairOnly -> R.string.pair_active
            phase == SharePhase.SHARING -> R.string.share_active
            else -> R.string.share_waiting
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_bridge)
            .setContentTitle(getString(title))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(0, getString(if (pairOnly) R.string.cancel else R.string.share_stop), stop)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "location"
        private const val NOTIFICATION_ID = 3
        private const val ACTION_STOP = "com.hackeresq.photobridge.STOP_SHARING"
        private const val ACTION_AUTOMATIC = "com.hackeresq.photobridge.SHARE_AUTOMATICALLY"
        private const val ACTION_PAIR = "com.hackeresq.photobridge.PAIR"
        private const val ACTION_BACKGROUND = "com.hackeresq.photobridge.SHARE_IN_BACKGROUND"
        private const val EXTRA_TURN_ON_WIFI = "turnOnWifi"
        private const val EXTRA_BY_USER = "byUser"
        private const val SEND_INTERVAL_MS = 30_000L
        private const val AUTOMATIC_INTERVAL_MS = 5 * 60_000L
        private const val AUTOMATIC_SEARCH_MS = 60_000L
        private const val FIX_TIMEOUT_MS = 20_000L
        private const val RETRY_MS = 2_000L
        private const val MAX_REJECTED = 3
        private const val MAX_LOG_LINES = 80
        private val clock = DateTimeFormatter.ofPattern("HH:mm:ss")

        private val _state = MutableStateFlow(ShareState())
        val state: StateFlow<ShareState> = _state

        /** Networks the camera turns on because sharing was stopped with that request, or null if that failed. */
        private val _cameraNetworks = MutableSharedFlow<CameraNetwork?>(extraBufferCapacity = 1)
        val cameraNetworks: SharedFlow<CameraNetwork?> = _cameraNetworks

        internal fun update(change: (ShareState) -> ShareState) = _state.update(change)

        // Leaves out the location itself, as this log is meant to be shared when something fails.
        internal fun log(message: String) = update {
            it.copy(log = (it.log + "${LocalTime.now().format(clock)}  $message").takeLast(MAX_LOG_LINES))
        }

        val running: Boolean get() = _state.value.phase != SharePhase.OFF

        /** Switched on by hand, so this keeps looking for the camera, unless [CameraWatch] does that. */
        fun start(context: Context) {
            val intent = Intent(context, LocationShareService::class.java)
            if (CameraWatch.switchedOn(context)) intent.action = ACTION_AUTOMATIC
            context.startForegroundService(intent)
        }

        /** Throws if Android does not allow it. Shares until the camera ends the connection. */
        internal fun startInBackground(context: Context) {
            context.startForegroundService(Intent(context, LocationShareService::class.java).setAction(ACTION_BACKGROUND))
        }

        /**
         * Call when the app comes to the front or the camera is free again. Connects to the camera if it is paired and nothing else
         * is using it, unless the user has turned that off.
         */
        fun startAutomatically(context: Context) {
            if (running || !shouldStartAutomatically(Settings.load(context), BridgeState.state.value)) return
            if (!WifiStarter(context).possible || !PhoneLocation(context).switchedOn) return
            context.startForegroundService(Intent(context, LocationShareService::class.java).setAction(ACTION_AUTOMATIC))
        }

        /** The camera may be busy with FTP, which connecting over Bluetooth would end. */
        internal fun shouldStartAutomatically(settings: Settings, bridge: UiState) =
            settings.shareLocation && !settings.useFtp && !bridge.running

        /** Pairs with a camera that is ready for it. An earlier pairing is kept until that has worked. */
        fun pair(context: Context) {
            context.startForegroundService(Intent(context, LocationShareService::class.java).setAction(ACTION_PAIR))
        }

        /** With [turnOnWifi], first asks the camera to turn on the Wi-Fi that remote control uses. */
        fun stop(context: Context, turnOnWifi: Boolean = false) {
            if (running) context.startService(stopIntent(context, turnOnWifi))
        }

        private fun stopIntent(context: Context, turnOnWifi: Boolean) =
            Intent(context, LocationShareService::class.java).setAction(ACTION_STOP).putExtra(EXTRA_TURN_ON_WIFI, turnOnWifi)
    }
}
