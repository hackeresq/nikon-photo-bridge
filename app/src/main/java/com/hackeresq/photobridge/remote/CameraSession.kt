package com.hackeresq.photobridge.remote

import android.content.Context
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.Network
import android.os.SystemClock
import com.hackeresq.photobridge.BridgeState
import com.hackeresq.photobridge.CameraBattery
import com.hackeresq.photobridge.SavedPhotos
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File
import java.time.ZonedDateTime
import java.util.concurrent.Executors

/**
 * One connection to the camera. Copies every photo it takes, and shows live view while
 * [CameraControl] asks for it. [newPhotos] and [catchUp] outlive it, so that the next
 * connection continues where this one ended.
 */
class CameraSession(
    private val context: Context,
    private val address: String,
    private val network: Network?,
    private val newPhotos: NewPhotos,
    private val catchUp: CatchUp,
    private val host: Host,
) {
    /** Called on the camera thread. */
    interface Host {
        fun onConnected()
        fun onCopyStarted(file: File)
        /** Saves [file] to the gallery, or throws. */
        fun onCopied(file: File, past: Boolean)
        fun onCopyFailed(file: File, reason: String?)
    }

    private val control = CameraControl
    /** Whether the phone has taken over the camera, which disables the camera's own buttons. */
    private var inControl = false
    private var batteryChecked: Long? = null
    private val silence = SilenceCheck()
    private var filesCounted = 0L
    private val past = PastFinder(GPhoto::listFilesByCard, GPhoto::photo)
    private var exposureRead = 0L
    private var nextExposure = 0

    /** Runs until it is cancelled or the connection fails, then throws a [GPhotoException]. */
    suspend fun run() = withContext(cameraThread) {
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        // libgphoto2 opens its own sockets, which would otherwise use mobile data or home Wi-Fi.
        if (network != null) connectivity.bindProcessToNetwork(network)
        try {
            connect()
            host.onConnected()
            checkBattery()
            copyMissedPhotos()
            while (isActive) {
                val live = control.wantsLiveView
                control.update { it.copy(liveView = live, connectLog = null) }
                control.setPhase(RemotePhase.LIVE) { null }
                if (live) runLiveView() else watchForPhotos()
            }
        } finally {
            GPhoto.disconnect()
            control.clearPicture()
            if (network != null) connectivity.bindProcessToNetwork(null)
        }
    }

    private suspend fun connect() {
        try {
            openCamera()
        } catch (e: GPhotoException) {
            var log = GPhoto.connectLog()
            var problem = e
            if (e.isNetworkError) {
                val check = PortCheck.run(address)
                log += "\nPort ${PortCheck.PTP_IP_PORT} on $address: ${check.detail}"
                if (check.advice != null) problem = GPhotoException(check.advice, e.code)
            }
            control.update { it.copy(connectLog = log) }
            throw problem
        }
    }

    private suspend fun openCamera() {
        var attempt = 1
        while (true) {
            try {
                return GPhoto.connect(address, context.filesDir)
            } catch (e: GPhotoException) {
                // Just after its Wi-Fi comes up the camera may not be listening yet.
                if (!e.isNetworkError || attempt++ == CONNECT_ATTEMPTS) throw e
                delay(1_000)
            }
        }
    }

    /** Fetches what was taken while the phone was away. */
    private fun CoroutineScope.copyMissedPhotos() {
        val files = GPhoto.listFiles()
        val missed = if (BridgeState.state.value.receiving) catchUp.missed(files) else emptyList()
        for (handle in missed) {
            if (!isActive) return
            val photo = GPhoto.photo(handle) ?: continue
            newPhotos.added(photo, SystemClock.elapsedRealtime())?.let { copy(it) }
        }
        catchUp.settle(files)
    }

    /** Leaves the camera to its own buttons and copies each photo they take. */
    private suspend fun CoroutineScope.watchForPhotos() {
        control.clearPicture()
        var failures = 0
        while (isActive && !control.wantsLiveView) {
            if (inControl) {
                GPhoto.releaseControls()
                inControl = false
            }
            if (control.shutterPressed.getAndSet(false)) {
                shoot()
                continue
            }
            checkBattery()
            try {
                val more = copyNewPhotos()
                failures = 0
                if (silence.answered(newPhoto = more)) throw stale("The camera was off for a moment")
                checkForMissedPhotos()
                // New photos go first.
                if (!more && !continuePastPhotos()) pauseWatching()
            } catch (e: StaleConnection) {
                throw e.reason
            } catch (e: GPhotoException) {
                if (e.code == GPhotoException.REFUSED) silence.refused()
                if (++failures >= allowedFailures(e)) throw e
                delay(100)
            }
        }
    }

    /** Looks for past photos or copies one of them. Returns whether there was something to do. */
    private fun CoroutineScope.continuePastPhotos(): Boolean {
        when {
            PastPhotos.copying -> {
                val photo = PastPhotos.state.value.queue.firstOrNull() ?: return false
                val before = PastPhotos.state.value
                val saved = copy(photo, past = true)
                PastPhotos.finished(photo, saved)
                val count = "${before.saved + if (saved) 1 else 0} of ${before.total}"
                BridgeState.log("Past photos saved: $count, the last one ${photo.name}", replacing = "Past photos saved")
            }
            PastPhotos.searching -> findPastPhotos()
            else -> return false
        }
        return true
    }

    private fun CoroutineScope.findPastPhotos() {
        val range = PastPhotos.state.value.range
        try {
            val since = range.start(ZonedDateTime.now()).toInstant().toEpochMilli()
            val files = past.find(since) { checked ->
                if (checked % 10 == 0) PastPhotos.checked(range, checked)
                isActive && PastPhotos.searching && PastPhotos.state.value.range == range
            } ?: return
            val photos = PastFinder.toCopy(files)
            val saved = SavedPhotos.load(context)
            val missing = photos.filterNot(saved::contains)
            PastPhotos.found(range, FoundPhotos(missing, photos.size - missing.size, past.unreadable))
            BridgeState.log(past.report(since, missing, photos - missing.toSet()))
        } catch (e: GPhotoException) {
            if (e.isNetworkError) throw e
            PastPhotos.searchFailed(range, e.message)
        }
    }

    private fun checkForMissedPhotos() {
        val now = SystemClock.elapsedRealtime()
        if (now - filesCounted < COUNT_INTERVAL_MS) return
        filesCounted = now
        val count = GPhoto.countFiles() ?: return
        if (silence.missedSome(count)) throw stale("The camera did not report a new photo")
    }

    /** Ends this session. The next one copies the photos that were missed. */
    private class StaleConnection(val reason: GPhotoException) : Exception(reason)

    private fun stale(why: String) = StaleConnection(GPhotoException("$why, connecting again", GPhotoException.REFUSED))

    private fun checkBattery() {
        val now = SystemClock.elapsedRealtime()
        if (batteryChecked?.let { now - it < BATTERY_INTERVAL_MS } == true) return
        batteryChecked = now
        CameraBattery.report(context, GPhoto.battery())
    }

    /** Every check costs both batteries, so there is only one a second. Buttons on the screen end the wait. */
    private suspend fun pauseWatching() {
        val end = SystemClock.elapsedRealtime() + CHECK_INTERVAL_MS
        while (
            SystemClock.elapsedRealtime() < end && !control.shutterPressed.get() && !control.wantsLiveView && !PastPhotos.waiting
        ) {
            delay(if (control.screenOpen || PastPhotos.screenOpen) BUTTON_INTERVAL_MS else CHECK_INTERVAL_MS)
        }
    }

    /** Returns whether there was a photo, in which case more may be waiting. */
    private fun copyNewPhotos(): Boolean {
        val added = GPhoto.nextPhoto()
        if (!BridgeState.state.value.receiving) return added != null
        val now = SystemClock.elapsedRealtime()
        added?.let { newPhotos.added(it, now) }?.let { copy(it) }
        newPhotos.rawsToCopy(now).forEach { copy(it) }
        return added != null
    }

    private suspend fun CoroutineScope.runLiveView() {
        inControl = true
        var failures = 0
        ExposureSetting.entries.forEach(::readExposure)
        while (isActive && control.wantsLiveView) {
            control.pendingFocus.getAndSet(null)?.let(::focusAt)
            control.pendingExposure.getAndSet(null)?.let { (setting, choice) -> changeExposure(setting, choice) }
            refreshExposure()
            if (control.shutterPressed.getAndSet(false)) shoot()
            checkBattery()
            try {
                val jpeg = GPhoto.preview()
                failures = 0
                BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)?.let { control.frame.value = it }
            } catch (e: GPhotoException) {
                if (++failures >= allowedFailures(e)) throw e
                delay(100)
            }
        }
    }

    // A network failure has already waited a few seconds; other errors return at once.
    private fun allowedFailures(e: GPhotoException) = if (e.isNetworkError) MAX_NETWORK_FAILURES else MAX_FAILURES

    private fun focusAt(tap: FocusTap) {
        val problem = try {
            GPhoto.focusAt(tap.x.toDouble(), tap.y.toDouble())
            null
        } catch (e: GPhotoException) {
            e.message
        }
        val result = if (problem == null) FocusTap.Result.FOCUSED else FocusTap.Result.FAILED
        // Leave the marker alone if the user has tapped somewhere else in the meantime.
        control.focus.compareAndSet(tap, tap.copy(result = result))
        control.update { it.copy(message = problem ?: "Focused", connectLog = problem) }
    }

    private fun changeExposure(setting: ExposureSetting, choice: String) {
        val value = control.exposure.value[setting] ?: return
        try {
            GPhoto.change(value, choice)
        } catch (e: GPhotoException) {
            control.update { it.copy(message = e.message, connectLog = e.message) }
        }
        readExposure(setting)
    }

    /** The camera can change these too, for example the aperture in S. One at a time, to keep live view smooth. */
    private fun refreshExposure() {
        val now = SystemClock.elapsedRealtime()
        if (now - exposureRead < EXPOSURE_INTERVAL_MS) return
        readExposure(ExposureSetting.entries[nextExposure++ % ExposureSetting.entries.size])
    }

    private fun readExposure(setting: ExposureSetting) {
        exposureRead = SystemClock.elapsedRealtime()
        val value = GPhoto.exposure(setting)
        // A choice made in the meantime is about to be sent, so what the camera says is already out of date.
        if (control.pendingExposure.get()?.first == setting) return
        control.exposure.update { if (value == null) it - setting else it + (setting to value) }
    }

    private fun shoot() {
        control.setPhase(RemotePhase.TAKING_PHOTO)
        inControl = true
        val focusProblem = if (control.focusFirst) focusBeforePhoto() else null
        try {
            val shot = GPhoto.capture()
            silence.tookPhoto()
            val copied = CameraPhoto.toCopy(shot).filter { copy(it) }
            if (copied.isNotEmpty()) {
                shot.forEach(newPhotos::copied)
                val saved = "Saved " + copied.joinToString { it.name }
                control.setPhase(RemotePhase.LIVE) { listOfNotNull(saved, focusProblem).joinToString(". ") }
            }
        } catch (e: GPhotoException) {
            control.setPhase(RemotePhase.LIVE) { e.message }
        }
    }

    /** Returns a note for the user if the camera could not focus. The photo is taken anyway. */
    private fun focusBeforePhoto(): String? = try {
        GPhoto.autofocus()
        null
    } catch (e: GPhotoException) {
        e.message
    }

    /** Returns whether it worked. A lost connection is thrown, as the photo can be fetched after it is back. */
    private fun copy(photo: CameraPhoto, past: Boolean = false): Boolean {
        control.setPhase(RemotePhase.COPYING)
        val file = File(context.cacheDir, File(photo.name).name)
        host.onCopyStarted(file)
        try {
            GPhoto.download(photo, file)
            host.onCopied(file, past)
            newPhotos.copied(photo)
            control.setPhase(RemotePhase.LIVE) { "Saved ${photo.name}" }
            return true
        } catch (e: Exception) {
            host.onCopyFailed(file, e.message)
            control.setPhase(RemotePhase.LIVE) { "${photo.name} was not copied: ${e.message}" }
            if (e is GPhotoException && e.isNetworkError) throw e
            return false
        } finally {
            file.delete()
        }
    }

    private companion object {
        const val CONNECT_ATTEMPTS = 3
        const val MAX_FAILURES = 10
        const val MAX_NETWORK_FAILURES = 2
        const val CHECK_INTERVAL_MS = 1_000L
        const val COUNT_INTERVAL_MS = 10_000L
        const val EXPOSURE_INTERVAL_MS = 700L
        const val BUTTON_INTERVAL_MS = 50L
        const val BATTERY_INTERVAL_MS = 2 * 60_000L

        // Shared by every session, as libgphoto2 is only ever used from one thread.
        val cameraThread = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    }
}
