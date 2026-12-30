package com.hackeresq.photobridge.location

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.PendingIntent
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanSettings
import android.companion.CompanionDeviceManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import com.hackeresq.photobridge.BridgeState
import com.hackeresq.photobridge.Settings
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Has Android listen for the camera while the app is closed, and shares the location once it shows up.
 * The phone's Bluetooth chip does the listening, so the app itself does not run until then. What has to
 * survive the end of the app's process is kept in preferences.
 */
@SuppressLint("MissingPermission") // [ready] checks them
object CameraWatch {
    private const val MINUTE_MS = 60_000L
    private const val PAUSE_AFTER_SHARING_MS = MINUTE_MS
    private const val MAX_WAIT_MS = 15 * MINUTE_MS
    private const val MAX_LOG_LINES = 30
    private const val AWAKE_MS = 30_000L
    private val clock = DateTimeFormatter.ofPattern("MMM d HH:mm:ss")

    /** Whether Android allows everything this needs. */
    fun ready(context: Context) = PairingStore(context).paired && hasAccess(context) && isLinked(context)

    fun hasAccess(context: Context) =
        (BluetoothAccess.NEEDED + Manifest.permission.ACCESS_BACKGROUND_LOCATION).all {
            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
        }

    /** Android only lets an app start in the background for a device the user has linked to it. */
    fun isLinked(context: Context): Boolean = runCatching {
        @Suppress("DEPRECATION")
        context.getSystemService(CompanionDeviceManager::class.java).associations.isNotEmpty()
    }.getOrDefault(false)

    fun switchedOn(context: Context) = isWanted(Settings.load(context)) && ready(context)

    /** The camera may be busy with FTP, which connecting over Bluetooth would end. */
    internal fun isWanted(settings: Settings) = settings.backgroundSharing && settings.shareLocation && !settings.useFtp

    /** A camera that is off or asleep can still be seen but does not answer, so ask less and less often. */
    internal fun waitAfter(failures: Int): Long = when {
        failures <= 1 -> 1
        failures == 2 -> 2
        failures <= 10 -> 5
        else -> 15
    } * MINUTE_MS

    /** Listens if that is wanted and nothing is using the camera, and stops listening otherwise. */
    fun refresh(context: Context, renew: Boolean = false) {
        val app = context.applicationContext
        val prefs = prefs(app)
        if (!switchedOn(app) || prefs.getBoolean(PAUSED, false)) {
            if (!prefs.getBoolean(ACTIVE, false)) return
            prefs.edit { putBoolean(ACTIVE, false) }
            stopListening(app)
            alarms(app).run {
                cancel(alarm(app, ACTION_RENEW))
                cancel(alarm(app, ACTION_RETRY))
            }
            return
        }
        if (!prefs.getBoolean(ACTIVE, false) || renew) {
            prefs.edit { putBoolean(ACTIVE, true) }
            // Listening ends when Bluetooth is switched off, and Android cuts back on it after a while.
            // This does not wake the phone.
            alarms(app).setInexactRepeating(
                AlarmManager.ELAPSED_REALTIME, SystemClock.elapsedRealtime() + AlarmManager.INTERVAL_FIFTEEN_MINUTES,
                AlarmManager.INTERVAL_FIFTEEN_MINUTES, alarm(app, ACTION_RENEW),
            )
        }
        val busy = BridgeState.state.value.running || LocationShareService.running
        val wait = prefs.getLong(WAIT_UNTIL, 0) - System.currentTimeMillis()
        if (busy || wait in 1..MAX_WAIT_MS) {
            stopListening(app)
        } else {
            if (renew) stopListening(app)
            listen(app)
        }
    }

    /** The user is looking at the app, so start afresh. */
    fun appOpened(context: Context) {
        prefs(context).edit { remove(PAUSED).remove(FAILURES).remove(WAIT_UNTIL) }
        refresh(context)
    }

    /** The user stopped sharing from the notification, so leave the camera alone until the app is opened. */
    fun pause(context: Context) {
        if (!switchedOn(context)) return
        prefs(context).edit { putBoolean(PAUSED, true) }
        log(context, "Stopped from the notification, until you open the app")
        refresh(context)
    }

    /** Call when sharing has ended. [reached] is null if it was not this that had started it. */
    fun sharingEnded(context: Context, reached: Boolean?, result: String) {
        if (switchedOn(context) && reached != null) {
            log(context, result)
            val failures = if (reached) 0 else prefs(context).getInt(FAILURES, 0) + 1
            waitFor(context, if (reached) PAUSE_AFTER_SHARING_MS else waitAfter(failures), failures)
        }
        refresh(context)
    }

    private fun waitFor(context: Context, time: Long, failures: Int) {
        prefs(context).edit { putInt(FAILURES, failures).putLong(WAIT_UNTIL, System.currentTimeMillis() + time) }
        alarms(context).setAndAllowWhileIdle(
            AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + time, alarm(context, ACTION_RETRY),
        )
    }

    private fun listen(context: Context) {
        // The camera broadcasts the ID of this phone, so other cameras do not wake the app.
        val filter = ScanFilter.Builder().setManufacturerData(NIKON, PairingStore(context).identity.broadcast).build()
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_POWER).build()
        try {
            val scanner = scanner(context) ?: return // Bluetooth is off, so try again at the next renewal
            val result = scanner.startScan(listOf(filter), settings, scanResults(context))
            if (result != 0 && result != ScanCallback.SCAN_FAILED_ALREADY_STARTED) log(context, "Could not listen ($result)")
        } catch (e: RuntimeException) {
            log(context, "Could not listen: ${e.message}")
        }
    }

    private fun stopListening(context: Context) {
        runCatching { scanner(context)?.stopScan(scanResults(context)) }
    }

    internal fun received(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_FOUND -> {
                val error = intent.getIntExtra(BluetoothLeScanner.EXTRA_ERROR_CODE, 0)
                if (error > 0) log(context, "Listening failed ($error)") else found(context)
            }
            ACTION_RETRY -> {
                prefs(context).edit { remove(WAIT_UNTIL) } // Android may be a little early
                refresh(context)
            }
            else -> refresh(context, renew = true)
        }
    }

    private fun found(context: Context) {
        stopListening(context) // or Android reports it again and again
        if (!switchedOn(context) || prefs(context).getBoolean(PAUSED, false)) return
        if (BridgeState.state.value.running || LocationShareService.running) return
        if (!PhoneLocation(context).switchedOn) {
            sharingEnded(context, reached = false, "Camera seen, but Location is off in Android")
            return
        }
        log(context, "Camera seen")
        keepAwake(context)
        try {
            LocationShareService.startInBackground(context)
        } catch (e: RuntimeException) {
            sharingEnded(context, reached = false, "Android did not allow sharing to start: ${e.message}")
        }
    }

    /** Keeps the phone from going back to sleep before the camera has answered. */
    fun keepAwake(context: Context) {
        context.getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "photobridge:location").acquire(AWAKE_MS)
    }

    /** Unlike the other logs this is saved, as the app is usually closed when something happens here. */
    fun loadLog(context: Context): List<String> = prefs(context).getString(LOG, "").orEmpty().lines().filter { it.isNotEmpty() }

    private fun log(context: Context, message: String) {
        val line = "${LocalDateTime.now().format(clock)}  ${message.replace('\n', ' ')}"
        prefs(context).edit { putString(LOG, (loadLog(context) + line).takeLast(MAX_LOG_LINES).joinToString("\n")) }
    }

    private fun prefs(context: Context) = context.getSharedPreferences("camera-watch", Context.MODE_PRIVATE)
    private fun alarms(context: Context) = context.getSystemService(AlarmManager::class.java)
    private fun scanner(context: Context) =
        context.getSystemService(BluetoothManager::class.java)?.adapter?.takeIf { it.isEnabled }?.bluetoothLeScanner

    // Android adds what it found to this one, so it has to be mutable.
    private fun scanResults(context: Context) = broadcast(context, ACTION_FOUND, PendingIntent.FLAG_MUTABLE)
    private fun alarm(context: Context, action: String) = broadcast(context, action, PendingIntent.FLAG_IMMUTABLE)

    private fun broadcast(context: Context, action: String, flag: Int) = PendingIntent.getBroadcast(
        context, 0, Intent(context, CameraWatchReceiver::class.java).setAction(action), flag or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private const val ACTIVE = "active"
    private const val PAUSED = "paused"
    private const val FAILURES = "failures"
    private const val WAIT_UNTIL = "waitUntil"
    private const val LOG = "log"
    private const val ACTION_FOUND = "com.hackeresq.photobridge.CAMERA_FOUND"
    private const val ACTION_RENEW = "com.hackeresq.photobridge.RENEW_WATCH"
    private const val ACTION_RETRY = "com.hackeresq.photobridge.RETRY_WATCH"
}

/** Also called when the phone has started and after an update, which both end the listening. */
class CameraWatchReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = CameraWatch.received(context.applicationContext, intent)
}
