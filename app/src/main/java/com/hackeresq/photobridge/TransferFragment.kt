package com.hackeresq.photobridge

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.text.format.Formatter
import android.util.Size
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.hackeresq.photobridge.databinding.FragmentTransferBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Photo transfer: switches the bridge on and off and shows what it is doing. */
class TransferFragment : Fragment(R.layout.fragment_transfer) {
    private lateinit var binding: FragmentTransferBinding
    private var shownUri: Uri? = null
    private var showingPartial = false

    private val pairFirst = PairFirst(this, ::begin)
    private val askNotifications =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { startBridge() }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        binding = FragmentTransferBinding.bind(view)
        shownUri = null
        showingPartial = false

        pairFirst.attach()
        InstructionsDialog.onContinue(this, ::start)
        binding.startStop.setOnClickListener {
            if (BridgeState.state.value.running) {
                BridgeService.stop(requireContext())
            } else {
                val settings = Settings.load(requireContext())
                if (settings.useFtp || !settings.manageWifi) begin() else pairFirst.run(optional = true)
            }
        }

        binding.lastImage.setOnClickListener { withLastPhoto(PhotoActions::open) }
        binding.share.setOnClickListener { withLastPhoto(PhotoActions::share) }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { BridgeState.state.collect(::render) }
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

    private fun withLastPhoto(action: (Context, Uri) -> Boolean) {
        val state = BridgeState.state.value
        val uri = state.lastUri
        if (uri == null || state.uploading != null) return // the picture shown is still arriving
        if (!action(requireContext(), uri)) {
            Toast.makeText(requireContext(), R.string.no_photo_app, Toast.LENGTH_LONG).show()
        }
    }

    private fun begin() {
        val settings = Settings.load(requireContext())
        if (settings.awaitingFirstPhoto) {
            start() // the steps are already on this screen
        } else {
            InstructionsDialog.showOrContinue(this, if (settings.useFtp) R.array.transfer_steps else R.array.remote_steps)
        }
    }

    private fun start() {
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

    private fun render(state: UiState) = with(binding) {
        startStop.setText(if (state.running) R.string.stop else R.string.start)

        statusWifi.text = "Wi-Fi: " + when (state.wifi) {
            WifiStatus.OFF -> "bridge is off"
            WifiStatus.MANUAL -> "not managed by the app"
            WifiStatus.SEARCHING -> "looking for the camera's network"
            WifiStatus.RESTING -> "camera away, checking now and then"
            WifiStatus.CONNECTED -> "joined the camera's network"
        }
        statusCamera.text = "Camera: " + when {
            state.serverError != null -> "receiver error (${state.serverError})"
            !state.running -> "-"
            state.uploading != null -> "sending ${state.uploading.name}"
            state.cameraConnected -> "connected"
            state.cameraProblem != null -> "not connected. ${state.cameraProblem.removeSuffix(".")}. Trying again."
            else -> "not connected"
        }
        statusCount.text = "Received this session: ${state.received}"

        val settings = Settings.load(requireContext())
        val firstTime = settings.awaitingFirstPhoto
        val direct = if (state.running) state.direct else !settings.useFtp
        val steps = when {
            firstTime && direct -> R.array.first_photo_direct_steps
            firstTime -> R.array.first_photo_steps
            direct -> R.array.remote_steps
            else -> R.array.transfer_steps
        }
        val step = if (firstTime) Guide.firstPhotoStep(state) else Guide.transferStep(state)
        guide.visibility = if (step == null) View.GONE else View.VISIBLE
        if (step != null) guide.text = Guide.format(resources.getStringArray(steps).toList(), step)

        // Once photos arrive the camera is clearly set up, so its details are only in the way.
        val photosArriving = state.uploading != null || state.received > 0
        cameraCard.visibility = if (state.running && !direct && !photosArriving) View.VISIBLE else View.GONE
        cameraAddress.text = "Server address: ${state.phoneIp ?: "(shown once Wi-Fi is joined)"}"
        cameraPort.text = "Port: ${state.ftpPort}"
        cameraLogin.text = "Server type: FTP   Username: ${state.ftpUser}"
        cameraPassword.text = "Password: ${settings.ftpPassword}"
        cameraPassword.visibility = if (firstTime) View.VISIBLE else View.GONE

        lastCard.visibility = if (state.lastUri != null || state.uploading != null) View.VISIBLE else View.GONE
        share.visibility = if (state.lastUri != null && state.uploading == null) View.VISIBLE else View.GONE
        lastTitle.setText(if (state.uploading != null) R.string.receiving else R.string.section_last)
        lastName.text = state.uploading
            ?.let { "${it.name}  ${Formatter.formatShortFileSize(requireContext(), state.uploadedBytes)}" }
            ?: state.lastName
        if (state.lastUri != shownUri) {
            shownUri = state.lastUri
            state.lastUri?.let(::loadThumbnail)
        } else if (state.uploading == null && showingPartial) {
            // The transfer ended without a new photo, so go back to the last complete one.
            lastImage.setImageBitmap(null)
            state.lastUri?.let(::loadThumbnail)
        }
        if (state.uploading == null) showingPartial = false

        logTitle.visibility = if (state.log.isEmpty()) View.GONE else View.VISIBLE
        log.text = state.log.asReversed().joinToString("\n")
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
                    binding.lastImage.setImageBitmap(bitmap)
                }
            }
    }

    private fun loadThumbnail(uri: Uri) {
        val resolver = requireContext().contentResolver
        viewLifecycleOwner.lifecycleScope.launch {
            val bitmap: Bitmap? = withContext(Dispatchers.IO) {
                runCatching { resolver.loadThumbnail(uri, Size(1024, 1024), null) }.getOrNull()
            }
            if (shownUri == uri) binding.lastImage.setImageBitmap(bitmap)
        }
    }
}
