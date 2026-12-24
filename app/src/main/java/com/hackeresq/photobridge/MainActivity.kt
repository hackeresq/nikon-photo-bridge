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
import com.hackeresq.photobridge.databinding.ActivityMainBinding
import com.hackeresq.photobridge.remote.RemoteFragment
import com.hackeresq.photobridge.remote.RemoteViewModel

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

        if (savedInstanceState == null) {
            supportFragmentManager.commit { replace(R.id.screen, TransferFragment()) }
            startIfAsked(intent)
            if (Settings.load(this).needsSetup) startActivity(Intent(this, SetupActivity::class.java))
        }
        val showsRemote = supportFragmentManager.findFragmentById(R.id.screen) is RemoteFragment
        binding.modes.check(if (showsRemote) R.id.modeRemote else R.id.modeTransfer)
        binding.modes.addOnButtonCheckedListener { _, button, checked ->
            if (checked) showMode(button)
        }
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
        if (!toRemote) remote.disconnect()
        supportFragmentManager.commit {
            replace(R.id.screen, if (toRemote) RemoteFragment() else TransferFragment())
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
