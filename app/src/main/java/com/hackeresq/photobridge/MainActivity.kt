package com.hackeresq.photobridge

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.commit
import androidx.fragment.app.commitNow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.hackeresq.photobridge.databinding.ActivityMainBinding
import com.hackeresq.photobridge.location.CameraWatch
import com.hackeresq.photobridge.location.LocationShareService
import com.hackeresq.photobridge.remote.RemoteFragment
import com.hackeresq.photobridge.remote.RemoteViewModel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Holds the bar at the top, and shows the home screen, remote control or past photos under it. */
class MainActivity : AppCompatActivity() {
    private val remote: RemoteViewModel by viewModels()
    private lateinit var binding: ActivityMainBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        showEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.root.padForSystemBars()

        binding.settings.setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        binding.toolbar.setNavigationOnClickListener { onBackPressedDispatcher.onBackPressed() }
        supportFragmentManager.addOnBackStackChangedListener(titleUpdates)

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    combine(BridgeState.state, LocationShareService.state, CameraBattery.percent, CameraLinkStatus.Companion::of)
                        .distinctUntilChanged()
                        .collect { binding.connection.show(it) }
                }
                launch {
                    // The camera keeps one connection at a time, so its location waits until receiving stops.
                    BridgeState.state.map { it.running }.distinctUntilChanged().drop(1).collect { running ->
                        if (!running) LocationShareService.startAutomatically(this@MainActivity)
                    }
                }
            }
        }

        if (savedInstanceState == null) {
            supportFragmentManager.commitNow { replace(R.id.screen, HomeFragment()) }
            startIfAsked(intent)
            if (Settings.load(this).needsSetup) startActivity(Intent(this, SetupActivity::class.java))
        }
        showTitle()
    }

    fun openRemote() = open(RemoteFragment(), REMOTE)

    fun openPastPhotos() = open(PastFragment(), PAST_PHOTOS)

    private fun open(screen: Fragment, name: String) {
        if (supportFragmentManager.backStackEntryCount > 0 || supportFragmentManager.isStateSaved) return
        supportFragmentManager.commit {
            setReorderingAllowed(true)
            replace(R.id.screen, screen)
            addToBackStack(name)
        }
    }

    private val titleUpdates = object : FragmentManager.OnBackStackChangedListener {
        override fun onBackStackChanged() = showTitle()

        /**
         * With the phone's own back button, [onBackStackChanged] comes when the gesture starts. Only this
         * comes when it is finished, just before the screen is off the back stack.
         */
        override fun onBackStackChangeCommitted(fragment: Fragment, pop: Boolean) {
            binding.root.post(::showTitle)
        }
    }

    private fun showTitle() = with(binding) {
        val opened = supportFragmentManager.backStackEntryCount
        val home = opened == 0
        toolbar.setTitle(
            when {
                home -> R.string.app_name
                supportFragmentManager.getBackStackEntryAt(opened - 1).name == PAST_PHOTOS -> R.string.past_photos
                else -> R.string.remote
            },
        )
        if (home) toolbar.navigationIcon = null else toolbar.setNavigationIcon(R.drawable.ic_back)
        toolbar.setNavigationIconTint(ContextCompat.getColor(this@MainActivity, R.color.text))
        toolbar.navigationContentDescription = if (home) null else getString(R.string.back)
        settings.isVisible = home
    }

    override fun onStart() {
        super.onStart()
        CameraWatch.appOpened(this)
        if (intent.action != ACTION_START_BRIDGE) LocationShareService.startAutomatically(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        startIfAsked(intent)
    }

    private fun startIfAsked(intent: Intent) {
        if (intent.action != ACTION_START_BRIDGE) return
        // Other apps can send this too, so it does no more than the start button would.
        if (Settings.load(this).transferProblem() == null) BridgeService.receive(this)
    }

    /** During remote control the volume buttons work as the shutter button. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val volume = event.keyCode == KeyEvent.KEYCODE_VOLUME_UP || event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN
        if (!volume || !remote.usesShutterButtons) return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) remote.takePhoto()
        return true
    }

    companion object {
        private const val REMOTE = "remote"
        private const val PAST_PHOTOS = "past"
        const val ACTION_START_BRIDGE = "com.hackeresq.photobridge.START_BRIDGE"
    }
}

/** The app is always dark, so the system's icons on top of it are always light. */
fun ComponentActivity.showEdgeToEdge() =
    enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))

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
