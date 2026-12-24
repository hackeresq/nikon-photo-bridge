package com.hackeresq.photobridge

import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.fragment.app.commit
import androidx.fragment.app.commitNow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.hackeresq.photobridge.databinding.ActivityMainBinding
import com.hackeresq.photobridge.location.LocationFragment
import com.hackeresq.photobridge.location.LocationShareService
import com.hackeresq.photobridge.remote.RemoteFragment
import com.hackeresq.photobridge.remote.RemoteViewModel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** Holds the mode switch and shows the screen of the chosen mode. */
class MainActivity : AppCompatActivity() {
    private val remote: RemoteViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.root.padForSystemBars()

        binding.toolbar.setOnMenuItemClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
            true
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                combine(BridgeState.state, LocationShareService.state, CameraBattery.percent, CameraLinkStatus.Companion::of)
                    .distinctUntilChanged()
                    .collect { binding.connection.show(it) }
            }
        }

        if (savedInstanceState == null) {
            LocationShareService.forgetDeclined()
            val sharing = LocationShareService.state.value
            val first = if (LocationShareService.running && !sharing.automatic) LocationFragment() else TransferFragment()
            supportFragmentManager.commitNow { replace(R.id.screen, first) }
            startIfAsked(intent)
            if (Settings.load(this).needsSetup) startActivity(Intent(this, SetupActivity::class.java))
        }
        binding.modes.check(
            when (supportFragmentManager.findFragmentById(R.id.screen)) {
                is RemoteFragment -> R.id.modeRemote
                is LocationFragment -> R.id.modeLocation
                else -> R.id.modeTransfer
            },
        )
        binding.modes.addOnButtonCheckedListener { _, button, checked ->
            if (checked) showMode(button)
        }
    }

    override fun onStart() {
        super.onStart()
        if (intent.action != ACTION_START_BRIDGE) LocationShareService.startAutomatically(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        startIfAsked(intent)
    }

    private fun startIfAsked(intent: Intent) {
        if (intent.action != ACTION_START_BRIDGE) return
        // Other apps can send this too, so it does no more than the start button would.
        if (Settings.load(this).transferProblem() == null) BridgeService.start(this)
    }

    /** During remote control the volume buttons work as the shutter button. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val volume = event.keyCode == KeyEvent.KEYCODE_VOLUME_UP || event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN
        if (!volume || !remote.usesShutterButtons) return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) remote.takePhoto()
        return true
    }

    private fun showMode(button: Int) {
        val toRemote = button == R.id.modeRemote
        // The camera keeps one connection at a time. All but FTP use the Wi-Fi that can be turned on from here.
        // Sharing that started by itself goes on until the bridge or remote control needs the camera.
        if (button != R.id.modeLocation && !LocationShareService.state.value.automatic) {
            LocationShareService.stop(this, turnOnWifi = toRemote || !Settings.load(this).useFtp)
        }
        supportFragmentManager.commit {
            val screen = when (button) {
                R.id.modeRemote -> RemoteFragment()
                R.id.modeLocation -> LocationFragment()
                else -> TransferFragment()
            }
            replace(R.id.screen, screen)
        }
    }

    companion object {
        const val ACTION_START_BRIDGE = "com.hackeresq.photobridge.START_BRIDGE"
    }
}

/** Keeps content clear of the status bar, navigation bar, camera cutout and keyboard. */
fun View.padForSystemBars() {
    ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
        val bars = insets.getInsets(
            WindowInsetsCompat.Type.systemBars() or
                WindowInsetsCompat.Type.displayCutout() or
                WindowInsetsCompat.Type.ime(),
        )
        view.updatePadding(left = bars.left, top = bars.top, right = bars.right, bottom = bars.bottom)
        insets
    }
}
