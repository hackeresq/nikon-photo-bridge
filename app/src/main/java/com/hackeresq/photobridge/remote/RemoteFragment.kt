package com.hackeresq.photobridge.remote

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.hackeresq.photobridge.BridgeService
import com.hackeresq.photobridge.BridgeState
import com.hackeresq.photobridge.Guide
import com.hackeresq.photobridge.InstructionsDialog
import com.hackeresq.photobridge.PairFirst
import com.hackeresq.photobridge.PhotoActions
import com.hackeresq.photobridge.R
import com.hackeresq.photobridge.RecentPhotos
import com.hackeresq.photobridge.Settings
import com.hackeresq.photobridge.databinding.FragmentRemoteBinding
import com.hackeresq.photobridge.showSettingsProblem
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Remote control: live view, tap to focus and the shutter button. */
class RemoteFragment : Fragment(R.layout.fragment_remote) {
    private lateinit var binding: FragmentRemoteBinding
    private val model: RemoteViewModel by activityViewModels()
    private val pairFirst = PairFirst(this, "remote") { InstructionsDialog.showOrContinue(this, R.array.remote_steps) }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        binding = FragmentRemoteBinding.bind(view)

        pairFirst.attach()
        InstructionsDialog.onContinue(this, ::connect)
        binding.autofocus.isChecked = CameraControl.focusFirst
        binding.autofocus.addOnCheckedChangeListener { _, checked -> CameraControl.focusFirst = checked }
        binding.liveViewOn.isChecked = CameraControl.liveViewChosen
        binding.liveViewOn.addOnCheckedChangeListener { _, checked -> CameraControl.liveViewChosen = checked }
        binding.shutter.setOnClickListener { model.takePhoto() }
        binding.timer.setOnClickListener {
            model.timerSeconds = TIMERS[(TIMERS.indexOf(model.timerSeconds) + 1) % TIMERS.size]
            showTimer()
        }
        showTimer()
        binding.lastImage.setOnClickListener {
            val photo = BridgeState.state.value.lastUri ?: return@setOnClickListener
            if (!PhotoActions.open(requireContext(), photo)) {
                Toast.makeText(requireContext(), R.string.no_photo_app, Toast.LENGTH_LONG).show()
            }
        }
        binding.copyLog.setOnClickListener { copyLog() }
        setUpTapToFocus()
        val exposure = ExposurePanel(binding, model::changeExposure)
        binding.disconnect.setOnClickListener { BridgeService.stop(requireContext()) }
        binding.connect.setOnClickListener {
            when {
                model.state.value.phase != RemotePhase.OFF -> BridgeService.stop(requireContext())
                Settings.load(requireContext()).manageWifi -> pairFirst.run(optional = true)
                else -> InstructionsDialog.showOrContinue(this, R.array.remote_steps)
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { model.state.collect(::render) }
                launch { BridgeState.state.map { it.lastUri }.distinctUntilChanged().collect(::showLastPhoto) }
                launch { CameraControl.frame.collect(binding.liveView::setImageBitmap) }
                launch { CameraControl.focus.collect(::showFocusMarker) }
                launch { CameraControl.exposure.collect(exposure::show) }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        CameraControl.screenOpen = true
    }

    override fun onStop() {
        super.onStop()
        if (requireActivity().isChangingConfigurations) return
        // Live view drains the camera and disables its buttons, so it stops when nobody is looking.
        CameraControl.screenOpen = false
        model.stopTimer()
        // Photos keep coming in, unless the user prefers FTP for that. While Wi-Fi is still being
        // joined, Android's own approval dialog may be what is covering this screen.
        val phase = model.state.value.phase
        if (PastPhotos.copying) return
        val temporary = Settings.load(requireContext()).useFtp || BridgeState.state.value.onlyPast
        if (temporary && phase != RemotePhase.OFF && phase != RemotePhase.JOINING_WIFI) {
            BridgeService.stop(requireContext())
        }
    }

    private fun connect() {
        val settings = Settings.load(requireContext())
        val problem = settings.remoteProblem()
        if (problem != null) {
            showSettingsProblem(problem)
            return
        }
        BridgeService.start(requireContext(), direct = true)
    }

    @SuppressLint("ClickableViewAccessibility") // Picking a spot in a picture has no click equivalent.
    private fun setUpTapToFocus() {
        val gestures = GestureDetector(
            requireContext(),
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent) = true

                override fun onSingleTapUp(e: MotionEvent): Boolean {
                    val picture = binding.liveView.drawable ?: return false
                    val toPicture = Matrix()
                    if (!binding.liveView.imageMatrix.invert(toPicture)) return false
                    val spot = floatArrayOf(e.x, e.y).also(toPicture::mapPoints)
                    val x = spot[0] / picture.intrinsicWidth
                    val y = spot[1] / picture.intrinsicHeight
                    // Taps on the black bars beside the picture are outside this range.
                    if (x in 0f..1f && y in 0f..1f) model.focusAt(x, y)
                    return true
                }
            },
        )
        binding.liveView.setOnTouchListener { _, event -> gestures.onTouchEvent(event) }
    }

    private fun showFocusMarker(tap: FocusTap?) = with(binding) {
        val picture = liveView.drawable
        if (tap == null || picture == null) {
            focusMarker.visibility = View.GONE
            return
        }
        val spot = floatArrayOf(tap.x * picture.intrinsicWidth, tap.y * picture.intrinsicHeight)
        liveView.imageMatrix.mapPoints(spot)
        val size = focusMarker.layoutParams.width
        focusMarker.translationX = spot[0] - size / 2f
        focusMarker.translationY = spot[1] - size / 2f
        val color = when (tap.result) {
            FocusTap.Result.WORKING -> Color.WHITE
            FocusTap.Result.FOCUSED -> Color.GREEN
            FocusTap.Result.FAILED -> Color.RED
        }
        // Only the outline: tinting would fill the square and hide what is being focused on.
        val strokeWidth = (2 * resources.displayMetrics.density).roundToInt()
        (focusMarker.background.mutate() as GradientDrawable).setStroke(strokeWidth, color)
        focusMarker.visibility = View.VISIBLE
    }

    private fun showLastPhoto(photo: Uri?) {
        binding.lastImage.isVisible = photo != null
        photo?.let { RecentPhotos.show(binding.lastImage, it, RecentPhotos.SMALL, viewLifecycleOwner.lifecycleScope) }
    }

    private fun showTimer() = with(binding.timer) {
        val seconds = model.timerSeconds
        isChecked = seconds > 0
        text = if (seconds > 0) getString(R.string.timer_seconds, seconds) else getString(R.string.self_timer)
    }

    private fun copyLog() {
        val log = model.state.value.connectLog ?: return
        requireContext().getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText(getString(R.string.copy_log), log))
        Toast.makeText(requireContext(), R.string.log_copied, Toast.LENGTH_SHORT).show()
    }

    private fun render(state: RemoteState) = with(binding) {
        val connected = state.phase in CONNECTED
        val live = connected && state.liveView
        picture.isVisible = live
        guideCard.isVisible = !live
        controls.isVisible = connected
        filler.isVisible = !connected
        connect.isVisible = !connected

        guideTitle.setText(
            when {
                connected -> R.string.live_view_is_off
                state.phase == RemotePhase.OFF -> R.string.not_connected
                state.phase == RemotePhase.DISCONNECTING -> R.string.disconnecting
                else -> R.string.connecting_title
            },
        )
        val step = when (state.phase) {
            RemotePhase.JOINING_WIFI -> 3
            RemotePhase.CONNECTING -> 4
            else -> null
        }
        guide.text = when {
            step != null -> Guide.connecting(requireContext(), step)
            connected -> getString(R.string.live_view_off_help)
            else -> getString(R.string.remote_help)
        }

        status.text = when (state.phase) {
            RemotePhase.OFF -> state.message
            RemotePhase.JOINING_WIFI -> state.message ?: "Looking for the camera's Wi-Fi"
            RemotePhase.CONNECTING -> state.message?.let { "${it.removeSuffix(".")}. Trying again." }
                ?: "Connecting. Check the camera's screen in case it asks you to confirm."
            RemotePhase.LIVE -> state.countdown?.let { "Taking the photo in $it. Tap the button to cancel." } ?: state.message
                ?: if (state.liveView) "Tap the picture to focus there. The camera's own buttons are off." else null
            RemotePhase.TAKING_PHOTO -> "Taking the photo"
            RemotePhase.COPYING -> "Copying the photo to this phone"
            RemotePhase.DISCONNECTING -> null
        }
        copyLog.isVisible = state.connectLog != null

        connect.setText(if (state.phase == RemotePhase.OFF) R.string.connect else R.string.cancel)
        connect.isEnabled = state.phase != RemotePhase.DISCONNECTING
        shutter.isEnabled = state.phase == RemotePhase.LIVE
        shutter.text = state.countdown?.toString()
        shutter.contentDescription = getString(if (state.countdown != null) R.string.cancel_timer else R.string.shutter)

        root.keepScreenOn = state.phase != RemotePhase.OFF
    }

    private companion object {
        val CONNECTED = setOf(RemotePhase.LIVE, RemotePhase.TAKING_PHOTO, RemotePhase.COPYING)
        val TIMERS = listOf(0, 2, 5, 10)
    }
}
