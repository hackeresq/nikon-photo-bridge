package com.hackeresq.photobridge.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.LocationRequest
import android.os.CancellationSignal
import android.os.SystemClock
import androidx.core.content.ContextCompat
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.math.abs

/** The phone's own location. Callers check [allowed] first. */
@SuppressLint("MissingPermission")
class PhoneLocation(private val context: Context) {
    private val manager = context.getSystemService(LocationManager::class.java)
    private val provider: String?
        get() = listOf(LocationManager.FUSED_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .firstOrNull { it in manager.allProviders }

    val switchedOn: Boolean get() = manager.isLocationEnabled

    fun allowed() = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
        PackageManager.PERMISSION_GRANTED

    fun last(): Fix? = provider?.let(manager::getLastKnownLocation)?.toFix()

    /** Where the phone was in the last two minutes, or else where it is now. Null if that is not known or allowed. */
    suspend fun recent(timeoutMs: Long): Fix? = try {
        lastRecent() ?: current(timeoutMs)
    } catch (e: SecurityException) {
        null
    }

    fun lastRecent(): Fix? = last()?.takeIf { System.currentTimeMillis() - it.time < RECENT_MS }

    /** An exact fix taken now, or null if there is none within [timeoutMs]. */
    suspend fun current(timeoutMs: Long): Fix? {
        val provider = provider ?: return null
        val precise = LocationRequest.Builder(1_000).setQuality(LocationRequest.QUALITY_HIGH_ACCURACY).build()
        return withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { waiting ->
                val cancel = CancellationSignal()
                waiting.invokeOnCancellation { cancel.cancel() }
                manager.getCurrentLocation(provider, precise, cancel, context.mainExecutor) {
                    if (waiting.isActive) waiting.resume(it?.toFix())
                }
            }
        }
    }

    fun follow(listener: LocationListener, intervalMs: Long, precise: Boolean) {
        val quality =
            if (precise) LocationRequest.QUALITY_HIGH_ACCURACY else LocationRequest.QUALITY_BALANCED_POWER_ACCURACY
        val request = LocationRequest.Builder(intervalMs).setQuality(quality).build()
        provider?.let { manager.requestLocationUpdates(it, request, context.mainExecutor, listener) }
    }

    fun unfollow(listener: LocationListener) = manager.removeUpdates(listener)

    private companion object {
        const val RECENT_MS = 2 * 60_000L
    }
}

fun Location.toFix() = Fix(latitude, longitude, if (hasAltitude()) altitude else null, accuracy, time)

/** Remembers where the phone has been, to look up where each photo was taken. */
class FixHistory {
    private val fixes = ArrayDeque<Fix>()

    @Synchronized
    fun add(fix: Fix) {
        fixes += fix
        while (fixes.size > MAX_FIXES) fixes.removeFirst()
    }

    /** The most accurate fix from around [time], or else the nearest one that is not too far off. */
    @Synchronized
    fun at(time: Long): Fix? =
        fixes.filter { abs(it.time - time) <= SAME_MOMENT_MS }.minByOrNull { it.accuracy }
            ?: fixes.minByOrNull { abs(it.time - time) }?.takeIf { abs(it.time - time) <= MAX_GAP_MS }

    private companion object {
        const val MAX_FIXES = 2_000
        const val SAME_MOMENT_MS = 90_000L
        const val MAX_GAP_MS = 10 * 60_000L
    }
}

/**
 * Follows the phone's location while the bridge is active: a rough fix every minute, which costs
 * little, and an exact one when photos arrive.
 */
class LocationTracker(private val context: Context) {
    private val phone = PhoneLocation(context)
    private val history = FixHistory()
    private val listener = LocationListener { history.add(it.toFix()) }
    private var following = false
    private var lastPrecise = Long.MIN_VALUE / 2

    /** Main thread only, like [pause]. */
    fun follow() {
        if (following || !phone.allowed()) return
        following = true
        phone.last()?.let(history::add)
        phone.follow(listener, FOLLOW_INTERVAL_MS, precise = false)
    }

    fun pause() {
        if (following) phone.unfollow(listener)
        following = false
    }

    /** Call when photos arrive. Asks for an exact fix at most once a minute. */
    suspend fun refine() {
        val now = SystemClock.elapsedRealtime()
        if (!following || now - lastPrecise < PRECISE_INTERVAL_MS) return
        lastPrecise = now
        phone.current(PRECISE_TIMEOUT_MS)?.let(history::add)
    }

    fun at(time: Long): Fix? = history.at(time)

    private companion object {
        const val FOLLOW_INTERVAL_MS = 60_000L
        const val PRECISE_INTERVAL_MS = 60_000L
        const val PRECISE_TIMEOUT_MS = 20_000L
    }
}
