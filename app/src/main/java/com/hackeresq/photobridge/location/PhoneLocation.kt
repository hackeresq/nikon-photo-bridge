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
import androidx.core.content.ContextCompat
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/** Where the phone was at one moment. [time] is in milliseconds since 1970. */
data class Fix(val latitude: Double, val longitude: Double, val altitude: Double?, val accuracy: Float, val time: Long)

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
