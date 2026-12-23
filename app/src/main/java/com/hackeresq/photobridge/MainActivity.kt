package com.hackeresq.photobridge

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.text.format.Formatter
import android.util.Size
import android.view.View
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.hackeresq.photobridge.databinding.ActivityMainBinding
import com.hackeresq.photobridge.remote.RemoteActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding
    private var shownUri: Uri? = null
    private var showingPartial = false

    private val askNotifications =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { startBridge() }

    private val remoteScreen =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            showWifiSettings(Settings.load(this))
        }

    private val wifiPicker = WifiPicker(this, ::useNetwork)
    private var pickedNetwork: NearbyNetwork? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or
                    WindowInsetsCompat.Type.displayCutout() or
                    WindowInsetsCompat.Type.ime(),
            )
            view.updatePadding(left = bars.left, top = bars.top, right = bars.right, bottom = bars.bottom)
            insets
        }

        showSettings(Settings.load(this))
        binding.manageWifi.setOnCheckedChangeListener { _, _ -> updateFieldAvailability() }

        binding.pickWifi.setOnClickListener { wifiPicker.choose() }
        binding.openRemote.setOnClickListener {
            // Both screens share the Wi-Fi settings, so carry over anything just typed here.
            Settings.save(this, Settings.load(this).withWifiOf(readSettings()))
            remoteScreen.launch(Intent(this, RemoteActivity::class.java))
        }
        binding.licenses.setOnClickListener { showLicenses() }

        binding.toggle.setOnClickListener {
            if (BridgeState.state.value.running) {
                BridgeService.stop(this)
            } else {
                onStartPressed()
            }
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { BridgeState.state.collect(::render) }
                launch { showIncomingPhoto() }
            }
        }
    }

    override fun onDestroy() {
        wifiPicker.close()
        super.onDestroy()
    }

    private fun useNetwork(network: NearbyNetwork) = with(binding) {
        pickedNetwork = network
        if (ssid.text.toString() != network.ssid) wifiKey.setText("")
        ssid.setText(network.ssid)
        wpa3.isChecked = network.wpa3Only
        if (wifiKey.text.isNullOrEmpty()) wifiKey.requestFocus()
    }

    private fun onStartPressed() {
        val settings = readSettings()
        val problem = settings.transferProblem()
        if (problem != null) {
            Toast.makeText(this, problem, Toast.LENGTH_LONG).show()
            return
        }
        Settings.save(this, settings)

        val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) startBridge() else askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun showLicenses() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.licenses)
            .setMessage(assets.open("licenses.txt").bufferedReader().use { it.readText() })
            .setPositiveButton(R.string.close, null)
            .show()
    }

    private fun startBridge() = BridgeService.start(this)

    private fun showWifiSettings(s: Settings) = with(binding) {
        manageWifi.isChecked = s.manageWifi
        ssid.setText(s.ssid)
        wifiKey.setText(s.wifiKey)
        wpa3.isChecked = s.wpa3
    }

    private fun showSettings(s: Settings) = with(binding) {
        showWifiSettings(s)
        ftpUser.setText(s.ftpUser)
        ftpPassword.setText(s.ftpPassword)
        ftpPort.setText(s.ftpPort.toString())
    }

    private fun readSettings(): Settings {
        val saved = Settings.load(this)
        val ssid = binding.ssid.text.toString().trim()
        return saved.copy(
            manageWifi = binding.manageWifi.isChecked,
            ssid = ssid,
            wifiKey = binding.wifiKey.text.toString(),
            wpa3 = binding.wpa3.isChecked,
            bssid = pickedNetwork?.takeIf { it.ssid == ssid }?.bssid
                ?: saved.bssid.takeIf { saved.ssid == ssid },
            frequency = pickedNetwork?.takeIf { it.ssid == ssid }?.frequency
                ?: if (saved.ssid == ssid) saved.frequency else 0,
            ftpUser = binding.ftpUser.text.toString().trim(),
            ftpPassword = binding.ftpPassword.text.toString(),
            ftpPort = binding.ftpPort.text.toString().toIntOrNull() ?: 0,
        )
    }

    private fun updateFieldAvailability() = with(binding) {
        val editable = !BridgeState.state.value.running
        val wifi = editable && manageWifi.isChecked
        manageWifi.isEnabled = editable
        pickWifi.isEnabled = wifi
        ssidLayout.isEnabled = wifi
        wifiKeyLayout.isEnabled = wifi
        wpa3.isEnabled = wifi
        ftpUserLayout.isEnabled = editable
        ftpPasswordLayout.isEnabled = editable
        ftpPortLayout.isEnabled = editable
    }

    private fun render(state: UiState) = with(binding) {
        toggle.setText(if (state.running) R.string.stop else R.string.start)
        updateFieldAvailability()

        statusWifi.text = "Wi-Fi: " + when (state.wifi) {
            WifiStatus.OFF -> "bridge is off"
            WifiStatus.MANUAL -> "not managed by the app"
            WifiStatus.SEARCHING -> "looking for the camera's network"
            WifiStatus.CONNECTED -> "joined the camera's network"
        }
        statusCamera.text = "Camera: " + when {
            state.serverError != null -> "receiver error (${state.serverError})"
            !state.running -> "-"
            state.uploading != null -> "sending ${state.uploading.name}"
            state.cameraConnected -> "connected"
            else -> "not connected"
        }
        statusCount.text = "Received this session: ${state.received}"

        val step = Guide.transferStep(state)
        guide.visibility = if (step == null) View.GONE else View.VISIBLE
        if (step != null) guide.text = Guide.format(resources.getStringArray(R.array.transfer_steps).toList(), step)

        cameraCard.visibility = if (state.running) View.VISIBLE else View.GONE
        cameraAddress.text = "Server address: ${state.phoneIp ?: "(shown once Wi-Fi is joined)"}"
        cameraPort.text = "Port: ${state.ftpPort}"
        cameraLogin.text = "Server type: FTP   Username: ${state.ftpUser}"

        lastCard.visibility = if (state.lastUri != null || state.uploading != null) View.VISIBLE else View.GONE
        lastTitle.setText(if (state.uploading != null) R.string.receiving else R.string.section_last)
        lastName.text = state.uploading
            ?.let { "${it.name}  ${Formatter.formatShortFileSize(this@MainActivity, state.uploadedBytes)}" }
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
        lifecycleScope.launch {
            val bitmap: Bitmap? = withContext(Dispatchers.IO) {
                runCatching { contentResolver.loadThumbnail(uri, Size(1024, 1024), null) }.getOrNull()
            }
            if (shownUri == uri) binding.lastImage.setImageBitmap(bitmap)
        }
    }
}
