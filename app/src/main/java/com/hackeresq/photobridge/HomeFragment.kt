package com.hackeresq.photobridge

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.text.format.DateFormat
import android.text.format.Formatter
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.hackeresq.photobridge.databinding.FragmentHomeBinding
import com.hackeresq.photobridge.location.BluetoothAccess
import com.hackeresq.photobridge.location.LocationShareService
import com.hackeresq.photobridge.location.PairingStore
import com.hackeresq.photobridge.location.PhoneLocation
import com.hackeresq.photobridge.location.SharePhase
import com.hackeresq.photobridge.location.ShareState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Date

/** The photos that came in, and a switch each for receiving photos and sharing the location. */
class HomeFragment : Fragment(R.layout.fragment_home) {
    private lateinit var binding: FragmentHomeBinding
    private var saved: List<ReceivedPhoto> = emptyList()
    private var shown: List<ReceivedPhoto> = emptyList()
    private var showingPartial = false

    private val pairToReceive = PairFirst(this, "receive", ::beginReceiving)
    private val pairToShare = PairFirst(this, "share") { askAccess.launch(BluetoothAccess.ASKED) }
    private val askNotifications =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { startBridge() }
    private val askAccess = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (BluetoothAccess.NEEDED.all { granted[it] == true }) startSharing() else toast(R.string.share_needs_access)
    }
    private val askBluetooth = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (bluetoothOn()) startSharing()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        binding = FragmentHomeBinding.bind(view)
        showingPartial = false

        pairToReceive.attach()
        pairToShare.attach()
        InstructionsDialog.onContinue(this, ::checkAndStart)
        binding.receiveRow.setOnClickListener { binding.receive.performClick() }
        binding.locationRow.setOnClickListener { if (binding.location.isEnabled) binding.location.performClick() }
        binding.receive.setOnClickListener { switchReceiving() }
        binding.location.setOnClickListener { switchSharing(binding.location.isChecked) }
        binding.remote.setOnClickListener { (requireActivity() as MainActivity).openRemote() }

        binding.lastImage.setOnClickListener { withPhoto(0, PhotoActions::open) }
        binding.share.setOnClickListener { withPhoto(0, PhotoActions::share) }
        recentViews().forEachIndexed { index, image ->
            image.setOnClickListener { withPhoto(index + 1, PhotoActions::open) }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { combine(BridgeState.state, LocationShareService.state, ::Pair).collect { render() } }
                launch {
                    BridgeState.state.map { it.lastUri }.distinctUntilChanged().conflate().collect {
                        saved = RecentPhotos.load(requireContext(), PHOTOS)
                        render()
                    }
                }
                launch { showIncomingPhoto() }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // Someone looking at the app is probably about to use the camera, so stop resting. This is also
        // when Android allows a bridge that was started from the tile to use the location.
        if (BridgeState.state.value.running) BridgeService.start(requireContext())
    }

    private fun recentViews() = with(binding) { listOf(recent1, recent2, recent3, recent4) }

    private fun withPhoto(index: Int, action: (Context, Uri) -> Boolean) {
        if (index == 0 && BridgeState.state.value.uploading != null) return // the picture shown is still arriving
        val photo = shown.getOrNull(if (BridgeState.state.value.uploading != null) index - 1 else index) ?: return
        if (!action(requireContext(), photo.uri)) toast(R.string.no_photo_app)
    }

    /** The switch only moves once receiving has really started or stopped. */
    private fun switchReceiving() {
        val running = BridgeState.state.value.running
        binding.receive.isChecked = running
        if (running) {
            BridgeService.stop(requireContext())
        } else {
            val settings = Settings.load(requireContext())
            if (settings.useFtp || !settings.manageWifi) beginReceiving() else pairToReceive.run(optional = true)
        }
    }

    private fun beginReceiving() {
        val settings = Settings.load(requireContext())
        if (settings.awaitingFirstPhoto) {
            checkAndStart() // the steps are already on this screen
        } else {
            InstructionsDialog.showOrContinue(this, if (settings.useFtp) R.array.transfer_steps else R.array.remote_steps)
        }
    }

    private fun checkAndStart() {
        val problem = Settings.load(requireContext()).transferProblem()
        if (problem != null) {
            showSettingsProblem(problem)
            return
        }
        val granted = ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) startBridge() else askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun startBridge() {
        context?.let { BridgeService.start(it) }
    }

    private fun switchSharing(on: Boolean) {
        val context = requireContext()
        if (!on) {
            saveSharing(false)
            LocationShareService.stop(context)
        } else if (BridgeState.state.value.running && PairingStore(context).paired) {
            saveSharing(true) // starts once the camera is free
        } else {
            pairToShare.run(optional = false)
        }
        render()
    }

    private fun startSharing() {
        when {
            !PhoneLocation(requireContext()).switchedOn -> toast(R.string.share_location_off)
            !bluetoothOn() -> askBluetooth.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
            else -> {
                saveSharing(true)
                if (!BridgeState.state.value.running) LocationShareService.start(requireContext())
                render()
            }
        }
    }

    private fun saveSharing(on: Boolean) =
        Settings.save(requireContext(), Settings.load(requireContext()).copy(shareLocation = on))

    private fun bluetoothOn() =
        requireContext().getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true

    private fun render() {
        val settings = Settings.load(requireContext())
        val state = BridgeState.state.value
        showSwitches(settings, state, LocationShareService.state.value)
        showPhotos(state)
        showGuide(settings, state)
    }

    private fun showSwitches(settings: Settings, state: UiState, share: ShareState) = with(binding) {
        receive.isChecked = state.running
        receiveStatus.text = HomeText.receiving(state)

        val paired = PairingStore(requireContext()).paired
        val ftp = if (state.running) !state.direct else settings.useFtp
        val sharing = share.phase != SharePhase.OFF && !share.pairOnly
        // With FTP it never starts by itself, as that would end the camera's FTP connection.
        val on = if (ftp) sharing else settings.shareLocation && paired
        location.isChecked = on
        location.isEnabled = !(ftp && state.running)
        val sentAt = share.lastSent?.let { DateFormat.getTimeFormat(requireContext()).format(Date(it)) }
        locationStatus.text = HomeText.location(on, paired, ftp, state, share, sentAt)
    }

    private fun showPhotos(state: UiState) = with(binding) {
        val latest = state.lastUri?.let { uri ->
            saved.firstOrNull { it.uri == uri } ?: ReceivedPhoto(uri, state.lastName.orEmpty(), System.currentTimeMillis())
        }
        // An upload is written straight into the gallery, so it can be listed before it is complete.
        shown = (listOfNotNull(latest) + saved).distinctBy { it.uri }.filter { it.name != state.uploading?.name }
        val incoming = state.uploading

        lastName.text = incoming?.name ?: shown.firstOrNull()?.name
        lastDetail.text = if (incoming != null) {
            Formatter.formatShortFileSize(requireContext(), state.uploadedBytes)
        } else {
            shown.firstOrNull()?.time(requireContext())
        }
        share.isVisible = incoming == null
        if (incoming == null) {
            // The transfer may have ended without a new photo, so go back to the last complete one.
            if (showingPartial) lastImage.tag = null
            showingPartial = false
            shown.firstOrNull()?.let { RecentPhotos.show(lastImage, it.uri, LARGE, viewLifecycleOwner.lifecycleScope) }
        }

        val earlier = if (incoming != null) shown else shown.drop(1)
        recent.isVisible = earlier.isNotEmpty()
        recentViews().forEachIndexed { index, image ->
            val photo = earlier.getOrNull(index)
            // Keeps its place, so that a few photos are not stretched across the row.
            image.visibility = if (photo == null) View.INVISIBLE else View.VISIBLE
            photo?.let { RecentPhotos.show(image, it.uri, RecentPhotos.SMALL, viewLifecycleOwner.lifecycleScope) }
        }
    }

    private fun showGuide(settings: Settings, state: UiState) = with(binding) {
        val firstTime = settings.awaitingFirstPhoto
        val direct = if (state.running) state.direct else !settings.useFtp
        val firstSteps = if (direct) R.array.first_photo_direct_steps else R.array.first_photo_steps
        val waitingForUploads = !direct && state.wifi == WifiStatus.CONNECTED
        val step = when {
            firstTime -> Guide.firstPhotoStep(state)
            waitingForUploads -> null // the camera only logs in once it has a photo to send
            else -> Guide.transferStep(state)
        }
        val havePhotos = shown.isNotEmpty() || state.uploading != null
        val guiding = (firstTime && step != null) || !havePhotos
        photos.isVisible = !guiding
        guideCard.isVisible = guiding
        guideTitle.setText(if (step == null) R.string.no_photos_title else R.string.connecting_title)
        guide.text = when {
            step != null && firstTime -> Guide.format(resources.getStringArray(firstSteps).toList(), step)
            step != null -> if (direct) Guide.connecting(requireContext(), step) else HomeText.receiving(state)
            state.running -> getString(R.string.no_photos_ready)
            else -> getString(R.string.no_photos_text)
        }

        // Only for setting up the camera. After that its profile has them.
        val photosArriving = state.uploading != null || state.received > 0
        cameraCard.isVisible = firstTime && state.running && !direct && !photosArriving
        cameraAddress.text = "Server address: ${state.phoneIp ?: "(shown once Wi-Fi is joined)"}"
        cameraPort.text = "Port: ${state.ftpPort}"
        cameraLogin.text = "Server type: FTP   Username: ${state.ftpUser}"
        cameraPassword.text = "Password: ${settings.ftpPassword}"
    }

    /** Redraws the photo being received as more of it arrives. */
    private suspend fun showIncomingPhoto() {
        BridgeState.state
            .map { it.uploading to it.uploadedBytes }
            .distinctUntilChanged()
            .conflate()
            .collect { (file, bytes) ->
                if (file == null || bytes == 0L) return@collect
                val bitmap = if (PartialImage.isSupported(file)) {
                    withContext(Dispatchers.IO) { PartialImage.decode(file) } ?: return@collect
                } else {
                    null
                }
                if (BridgeState.state.value.uploading == file) {
                    showingPartial = true
                    binding.lastImage.tag = file // a thumbnail that is still loading no longer belongs here
                    binding.lastImage.setImageBitmap(bitmap)
                }
            }
    }

    private fun toast(text: Int) = Toast.makeText(requireContext(), text, Toast.LENGTH_LONG).show()

    private companion object {
        const val PHOTOS = 6 // one large, four small, and one that may still be arriving
        const val LARGE = 1200
    }
}
