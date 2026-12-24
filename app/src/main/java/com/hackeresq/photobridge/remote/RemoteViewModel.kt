package com.hackeresq.photobridge.remote

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.hackeresq.photobridge.BridgeState
import com.hackeresq.photobridge.CameraLink
import com.hackeresq.photobridge.MediaSaver
import com.hackeresq.photobridge.Settings
import com.hackeresq.photobridge.hostIp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

enum class RemotePhase { OFF, JOINING_WIFI, CONNECTING, LIVE, TAKING_PHOTO, COPYING, DISCONNECTING }

data class RemoteState(
    val phase: RemotePhase = RemotePhase.OFF,
    val message: String? = null,
    val connectLog: String? = null,
    /** Seconds left on the self-timer, or null when it is not running. */
    val countdown: Int? = null,
    /** Off means the camera's own buttons work and the app copies whatever they take. */
    val liveView: Boolean = true,
)

/** A spot the user tapped. [x] and [y] run from 0 to 1 across the live view picture. */
data class FocusTap(val x: Float, val y: Float, val result: Result = Result.WORKING) {
    enum class Result { WORKING, FOCUSED, FAILED }
}

/** Runs remote control: joins the camera's Wi-Fi, streams live view and takes photos. */
class RemoteViewModel(private val app: Application) : AndroidViewModel(app) {
    private val _state = MutableStateFlow(RemoteState())
    val state: StateFlow<RemoteState> = _state

    private val _frame = MutableStateFlow<Bitmap?>(null)
    val frame: StateFlow<Bitmap?> = _frame

    private val _focus = MutableStateFlow<FocusTap?>(null)
    val focus: StateFlow<FocusTap?> = _focus

    @Volatile
    var focusFirst = true

    /** Whether the phone shows live view. The camera's own buttons only work without it. */
    @Volatile
    var wantsLiveView = true

    /** Self-timer in seconds, 0 for none. */
    var timerSeconds = 0

    /** Whether the phone's volume buttons should take photos right now. */
    val usesShutterButtons: Boolean
        get() = _state.value.phase in setOf(RemotePhase.LIVE, RemotePhase.TAKING_PHOTO, RemotePhase.COPYING)

    private val connectivity = app.getSystemService(ConnectivityManager::class.java)
    private val shutterPressed = AtomicBoolean(false)
    private val pendingFocus = AtomicReference<FocusTap?>(null)
    private var starting: Job? = null
    private var link: CameraLink? = null
    private var session: Job? = null
    private var timer: Job? = null

    init {
        // The bridge can be started from outside the app. It needs the camera's Wi-Fi to itself.
        viewModelScope.launch {
            BridgeState.state.map { it.running }.distinctUntilChanged().collect { if (it) disconnect() }
        }
    }

    fun connect(settings: Settings) {
        if (_state.value.phase != RemotePhase.OFF) return
        _state.value = RemoteState(if (settings.manageWifi) RemotePhase.JOINING_WIFI else RemotePhase.CONNECTING)
        starting = viewModelScope.launch {
            // The camera's Wi-Fi can serve only one of the two modes, so let the bridge finish first.
            BridgeState.state.first { !it.running }
            if (settings.manageWifi) {
                link = CameraLink(
                    app, settings.ssid, settings.wifiKey, settings.wpa3, linkListener,
                ).also { it.start() }
            } else {
                startSession(settings.cameraAddress, network = null)
            }
        }
    }

    /** Takes a photo, after the self-timer if one is set. Pressing again meanwhile cancels it. */
    fun takePhoto() {
        val now = _state.value
        when {
            now.phase != RemotePhase.LIVE -> return
            now.countdown != null -> stopTimer()
            timerSeconds == 0 -> shutterPressed.set(true)
            else -> timer = viewModelScope.launch {
                for (left in timerSeconds downTo 1) {
                    _state.update { it.copy(countdown = left) }
                    delay(1_000)
                }
                _state.update { it.copy(countdown = null) }
                shutterPressed.set(true)
            }
        }
    }

    private fun stopTimer() {
        timer?.cancel()
        timer = null
        _state.update { it.copy(countdown = null) }
    }

    fun focusAt(x: Float, y: Float) {
        if (_state.value.phase != RemotePhase.LIVE || !_state.value.liveView) return
        val tap = FocusTap(x, y)
        _focus.value = tap
        pendingFocus.set(tap)
    }

    fun disconnect() {
        if (_state.value.phase == RemotePhase.OFF) return
        starting?.cancel()
        stopTimer()
        val running = session
        if (running == null) {
            finish(message = null)
        } else {
            _state.update { it.copy(phase = RemotePhase.DISCONNECTING) }
            running.cancel()
        }
    }

    override fun onCleared() {
        // viewModelScope is already cancelled here. The session closes the camera on its way out,
        // and only then may the Wi-Fi link go.
        val lastLink = link
        session?.invokeOnCompletion { lastLink?.stop() } ?: lastLink?.stop()
    }

    private val linkListener = object : CameraLink.Listener {
        override fun onSearching() = Unit
        override fun onLeft() = Unit // a running session notices by itself

        override fun onJoined(network: Network, properties: LinkProperties) {
            val address = properties.hostIp ?: return // still waiting for an address
            viewModelScope.launch {
                if (_state.value.phase == RemotePhase.JOINING_WIFI) startSession(address, network)
            }
        }
    }

    /** Main thread only. */
    private fun startSession(address: String, network: Network?) {
        _state.update { it.copy(phase = RemotePhase.CONNECTING) }
        shutterPressed.set(false)
        pendingFocus.set(null)
        var failure: String? = null
        var log: String? = null
        val job = viewModelScope.launch(cameraThread) {
            // libgphoto2 opens its own sockets, which would otherwise use mobile data or home Wi-Fi.
            if (network != null) connectivity.bindProcessToNetwork(network)
            try {
                try {
                    openCamera(address)
                } catch (e: GPhotoException) {
                    log = GPhoto.connectLog()
                    if (!e.isNetworkError) throw e
                    val check = PortCheck.run(address)
                    log += "\nPort ${PortCheck.PTP_IP_PORT} on $address: ${check.detail}"
                    throw if (check.advice != null) GPhotoException(check.advice, e.code) else e
                }
                runSession()
            } catch (e: GPhotoException) {
                failure = e.message
            } finally {
                GPhoto.disconnect()
                if (network != null) connectivity.bindProcessToNetwork(null)
            }
        }
        session = job
        viewModelScope.launch {
            job.join()
            finish(failure, log)
        }
    }

    /** Main thread only. */
    private fun finish(message: String?, log: String? = null) {
        stopTimer()
        session = null
        link?.stop()
        link = null
        _frame.value = null
        _focus.value = null
        _state.value = RemoteState(message = message, connectLog = log)
    }

    private suspend fun openCamera(address: String) {
        var attempt = 1
        while (true) {
            try {
                return GPhoto.connect(address, app.filesDir)
            } catch (e: GPhotoException) {
                // Just after its Wi-Fi comes up the camera may not be listening yet.
                if (!e.isNetworkError || attempt++ == CONNECT_ATTEMPTS) throw e
                delay(1_000)
            }
        }
    }

    private suspend fun CoroutineScope.runSession() {
        val newPhotos = NewPhotos()
        while (isActive) {
            val live = wantsLiveView
            _state.update { it.copy(phase = nextPhase(it, RemotePhase.LIVE), message = null, liveView = live) }
            if (live) runLiveView(newPhotos) else watchForPhotos(newPhotos)
        }
    }

    /** Leaves the camera to its own buttons and copies each photo they take. */
    private suspend fun CoroutineScope.watchForPhotos(newPhotos: NewPhotos) {
        _frame.value = null
        _focus.value = null
        pendingFocus.set(null)
        GPhoto.releaseControls()
        var failures = 0
        while (isActive && !wantsLiveView) {
            if (shutterPressed.getAndSet(false)) {
                shoot(newPhotos)
                GPhoto.releaseControls() // taking a photo from the phone takes control again
            }
            try {
                val added = GPhoto.waitForPhoto(EVENT_WAIT_MS)
                failures = 0
                val now = SystemClock.elapsedRealtime()
                val photos = listOfNotNull(added?.let { newPhotos.added(it, now) }) + newPhotos.rawsToCopy(now)
                photos.forEach { copyNew(it, newPhotos) }
            } catch (e: GPhotoException) {
                if (++failures >= if (e.isNetworkError) MAX_NETWORK_FAILURES else MAX_FAILED_FRAMES) throw e
                delay(100)
            }
        }
    }

    private fun copyNew(photo: CameraPhoto, newPhotos: NewPhotos) {
        setPhase(RemotePhase.COPYING)
        val message = try {
            copyToGallery(photo)
            newPhotos.copied(photo)
            "Saved ${photo.name}"
        } catch (e: Exception) {
            "${photo.name} was not copied: ${e.message ?: e.javaClass.simpleName}"
        }
        _state.update { it.copy(phase = nextPhase(it, RemotePhase.LIVE), message = message) }
    }

    private suspend fun CoroutineScope.runLiveView(newPhotos: NewPhotos) {
        var failures = 0
        while (isActive && wantsLiveView) {
            pendingFocus.getAndSet(null)?.let(::focusAt)
            if (shutterPressed.getAndSet(false)) shoot(newPhotos)
            try {
                val jpeg = GPhoto.preview()
                failures = 0
                BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)?.let { _frame.value = it }
            } catch (e: GPhotoException) {
                // A network failure has already waited a few seconds; other errors return at once.
                if (++failures >= if (e.isNetworkError) MAX_NETWORK_FAILURES else MAX_FAILED_FRAMES) throw e
                delay(100)
            }
        }
    }

    private fun focusAt(tap: FocusTap) {
        val problem = try {
            GPhoto.focusAt(tap.x.toDouble(), tap.y.toDouble())
            null
        } catch (e: GPhotoException) {
            e.message
        }
        val result = if (problem == null) FocusTap.Result.FOCUSED else FocusTap.Result.FAILED
        // Leave the marker alone if the user has tapped somewhere else in the meantime.
        _focus.compareAndSet(tap, tap.copy(result = result))
        _state.update { it.copy(message = problem ?: "Focused", connectLog = problem) }
    }

    private fun shoot(newPhotos: NewPhotos) {
        setPhase(RemotePhase.TAKING_PHOTO)
        val message = try {
            val focusProblem = if (focusFirst) focusBeforePhoto() else null
            val shot = GPhoto.capture()
            val photos = CameraPhoto.toCopy(shot)
            setPhase(RemotePhase.COPYING)
            photos.forEach(::copyToGallery)
            shot.forEach(newPhotos::copied)
            listOfNotNull("Saved " + photos.joinToString { it.name }, focusProblem).joinToString(". ")
        } catch (e: Exception) {
            e.message ?: e.javaClass.simpleName
        }
        _state.update { it.copy(phase = nextPhase(it, RemotePhase.LIVE), message = message) }
    }

    /** Returns a note for the user if the camera could not focus. The photo is taken anyway. */
    private fun focusBeforePhoto(): String? = try {
        GPhoto.autofocus()
        null
    } catch (e: GPhotoException) {
        e.message
    }

    private fun copyToGallery(photo: CameraPhoto) {
        val file = File(app.cacheDir, File(photo.name).name)
        try {
            GPhoto.download(photo, file)
            MediaSaver.save(app, file) ?: error("${photo.name} is not a photo this app can save")
        } finally {
            file.delete()
        }
    }

    private fun setPhase(phase: RemotePhase) = _state.update { it.copy(phase = nextPhase(it, phase)) }

    /** Once the user has asked to disconnect, progress from the session no longer changes that. */
    private fun nextPhase(current: RemoteState, phase: RemotePhase) =
        if (current.phase == RemotePhase.DISCONNECTING) current.phase else phase

    private companion object {
        const val CONNECT_ATTEMPTS = 3
        const val MAX_FAILED_FRAMES = 10
        const val MAX_NETWORK_FAILURES = 2
        const val EVENT_WAIT_MS = 300

        // Shared by every instance, so a new session waits for the previous one to close the camera.
        val cameraThread = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    }
}
