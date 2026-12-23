package com.hackeresq.photobridge.remote

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.hackeresq.photobridge.BridgeService
import com.hackeresq.photobridge.BridgeState
import com.hackeresq.photobridge.NearbyNetwork
import com.hackeresq.photobridge.R
import com.hackeresq.photobridge.Settings
import com.hackeresq.photobridge.WifiPicker
import com.hackeresq.photobridge.databinding.ActivityRemoteBinding
import kotlinx.coroutines.launch

class RemoteActivity : AppCompatActivity() {
    private lateinit var binding: ActivityRemoteBinding
    private val model: RemoteViewModel by viewModels()
    private val wifiPicker = WifiPicker(this, ::useNetwork)
    private var pickedNetwork: NearbyNetwork? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivityRemoteBinding.inflate(layoutInflater)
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
        binding.manageWifi.setOnCheckedChangeListener { _, _ -> render(model.state.value) }
        binding.pickWifi.setOnClickListener { wifiPicker.choose() }
        binding.autofocus.setOnCheckedChangeListener { _, checked -> model.focusFirst = checked }
        binding.shutter.setOnClickListener { model.takePhoto() }
        binding.copyLog.setOnClickListener { copyLog() }
        binding.connect.setOnClickListener {
            if (model.state.value.phase == RemotePhase.OFF) connect() else model.disconnect()
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { model.state.collect(::render) }
                launch { model.frame.collect(binding.liveView::setImageBitmap) }
            }
        }
    }

    override fun onPause() {
        super.onPause()
        // The main screen shares the Wi-Fi settings and reads them again when it returns.
        Settings.save(this, readSettings())
    }

    override fun onStop() {
        super.onStop()
        // Live view drains the camera, so do not leave it running unseen. While Wi-Fi is still
        // being joined, Android's own approval dialog may be what is covering this screen.
        if (!isChangingConfigurations && model.state.value.phase != RemotePhase.JOINING_WIFI) model.disconnect()
    }

    override fun onDestroy() {
        wifiPicker.close()
        super.onDestroy()
    }

    private fun connect() {
        val settings = readSettings()
        val problem = settings.remoteProblem()
        if (problem != null) {
            Toast.makeText(this, problem, Toast.LENGTH_LONG).show()
            return
        }
        Settings.save(this, settings)
        if (BridgeState.state.value.running) BridgeService.stop(this)
        model.connect(settings)
    }

    private fun useNetwork(network: NearbyNetwork) = with(binding) {
        pickedNetwork = network
        if (ssid.text.toString() != network.ssid) wifiKey.setText("")
        ssid.setText(network.ssid)
        wpa3.isChecked = network.wpa3Only
        if (wifiKey.text.isNullOrEmpty()) wifiKey.requestFocus()
    }

    private fun showSettings(s: Settings) = with(binding) {
        manageWifi.isChecked = s.manageWifi
        ssid.setText(s.ssid)
        wifiKey.setText(s.wifiKey)
        wpa3.isChecked = s.wpa3
        cameraAddress.setText(s.cameraAddress)
    }

    private fun readSettings(): Settings {
        val saved = Settings.load(this)
        val ssid = binding.ssid.text.toString().trim()
        val picked = pickedNetwork?.takeIf { it.ssid == ssid }
        val known = saved.takeIf { it.ssid == ssid }
        return saved.copy(
            manageWifi = binding.manageWifi.isChecked,
            ssid = ssid,
            wifiKey = binding.wifiKey.text.toString(),
            wpa3 = binding.wpa3.isChecked,
            bssid = picked?.bssid ?: known?.bssid,
            frequency = picked?.frequency ?: known?.frequency ?: 0,
            cameraAddress = binding.cameraAddress.text.toString().trim(),
        )
    }

    private fun copyLog() {
        val log = model.state.value.connectLog ?: return
        getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText(getString(R.string.copy_log), log))
        Toast.makeText(this, R.string.log_copied, Toast.LENGTH_SHORT).show()
    }

    private fun render(state: RemoteState) = with(binding) {
        val off = state.phase == RemotePhase.OFF
        val managed = manageWifi.isChecked

        status.text = when (state.phase) {
            RemotePhase.OFF -> state.message ?: "Not connected"
            RemotePhase.JOINING_WIFI -> "Looking for the camera's Wi-Fi"
            RemotePhase.CONNECTING -> "Connecting. Check the camera's screen in case it asks you to confirm."
            RemotePhase.LIVE -> state.message ?: "Connected"
            RemotePhase.TAKING_PHOTO -> "Taking the photo"
            RemotePhase.COPYING -> "Copying the photo to this phone"
            RemotePhase.DISCONNECTING -> "Disconnecting"
        }
        connect.setText(if (off) R.string.connect else R.string.disconnect)
        connect.isEnabled = state.phase != RemotePhase.DISCONNECTING
        shutter.isEnabled = state.phase == RemotePhase.LIVE
        copyLog.visibility = if (state.connectLog != null) View.VISIBLE else View.GONE

        manageWifi.isEnabled = off
        pickWifi.isEnabled = off && managed
        ssidLayout.isEnabled = off && managed
        wifiKeyLayout.isEnabled = off && managed
        wpa3.isEnabled = off && managed
        cameraAddressLayout.visibility = if (managed) View.GONE else View.VISIBLE
        cameraAddressLayout.isEnabled = off

        if (off) {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }
}
