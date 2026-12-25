package com.hackeresq.photobridge

import android.os.Bundle
import android.text.format.DateUtils
import android.text.format.Formatter
import android.view.View
import android.view.inputmethod.EditorInfo
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.hackeresq.photobridge.databinding.FragmentPastBinding
import com.hackeresq.photobridge.remote.CameraControl
import com.hackeresq.photobridge.remote.PastPhotos
import com.hackeresq.photobridge.remote.PastRange
import com.hackeresq.photobridge.remote.PastState
import com.hackeresq.photobridge.remote.PastState.Step
import com.hackeresq.photobridge.remote.RemotePhase
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.time.ZonedDateTime

/** Copies photos the camera took before it was connected, from a time the user chooses. */
class PastFragment : Fragment(R.layout.fragment_past) {
    private lateinit var binding: FragmentPastBinding
    private lateinit var cards: PhotoCards
    private var rendering = false

    private val pairFirst = PairFirst(this, "past") { InstructionsDialog.showOrContinue(this, R.array.remote_steps) }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        binding = FragmentPastBinding.bind(view)
        cards = PhotoCards(this, binding.photos)

        pairFirst.attach()
        InstructionsDialog.onContinue(this, ::connect)
        setUpChoice()
        binding.stop.setOnClickListener { PastPhotos.stop() }
        binding.action.setOnClickListener { act() }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { combine(PastPhotos.state, BridgeState.state, ::Pair).collect { render() } }
                launch { cards.follow(::render) }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (!PastPhotos.screenOpen) PastPhotos.refresh()
        PastPhotos.screenOpen = true
    }

    override fun onStop() {
        super.onStop()
        if (requireActivity().isChangingConfigurations) return
        PastPhotos.screenOpen = false
        if (PastPhotos.state.value.step == Step.DONE) PastPhotos.stop()
        // As with remote control, someone who prefers FTP does not want this connection any longer than
        // needed. Android's own dialog about joining Wi-Fi can also be what is covering this screen.
        val phase = CameraControl.state.value.phase
        val joining = phase == RemotePhase.OFF || phase == RemotePhase.JOINING_WIFI
        if (!PastPhotos.copying && !joining && Settings.load(requireContext()).useFtp) BridgeService.stop(requireContext())
    }

    private fun setUpChoice() = with(binding) {
        less.setOnClickListener { choose(range().less()) }
        more.setOnClickListener { choose(range().more()) }
        amount.setText(range().amount.toString())
        amount.doAfterTextChanged { text ->
            val number = text?.toString()?.toIntOrNull() ?: return@doAfterTextChanged
            if (!rendering && number > 0) PastPhotos.choose(PastRange.of(number, range().unit))
        }
        amount.setOnFocusChangeListener { _, focused ->
            // It also loses the focus while this screen is being closed.
            val open = view != null && viewLifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            if (!focused && open) render()
        }
        amount.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_DONE) amount.clearFocus()
            false // so that the keyboard closes
        }
        UNITS.forEach { (id, unit) -> root.findViewById<View>(id).setOnClickListener { choose(range().with(unit)) } }
        shortcuts().forEach { (button, range) -> button.setOnClickListener { choose(range) } }
    }

    private fun shortcuts() = with(binding) {
        listOf(
            last30 to PastRange(30, PastRange.Unit.MINUTES),
            last2 to PastRange(2, PastRange.Unit.HOURS),
            today to PastRange.TODAY,
            last7 to PastRange(7, PastRange.Unit.DAYS),
        )
    }

    private fun range() = PastPhotos.state.value.range

    private fun choose(range: PastRange) {
        binding.amount.clearFocus()
        PastPhotos.choose(range)
        render() // a button that was already on has switched itself off
    }

    private fun act() {
        val state = PastPhotos.state.value
        val bridge = BridgeState.state.value
        when {
            state.step == Step.DONE -> requireActivity().onBackPressedDispatcher.onBackPressed()
            !bridge.running || !bridge.direct ->
                if (Settings.load(requireContext()).manageWifi) {
                    pairFirst.run(optional = true)
                } else {
                    InstructionsDialog.showOrContinue(this, R.array.remote_steps)
                }
            state.problem != null -> PastPhotos.refresh()
            else -> PastPhotos.start()
        }
    }

    private fun connect() {
        val problem = Settings.load(requireContext()).remoteProblem()
        if (problem != null) showSettingsProblem(problem) else BridgeService.start(requireContext(), direct = true)
    }

    private fun render() {
        val state = PastPhotos.state.value
        val bridge = BridgeState.state.value
        val settings = Settings.load(requireContext())
        val choosing = state.step == Step.CHOOSING

        binding.choice.isVisible = choosing
        if (choosing) showChoice(state.range)
        cards.show(bridge)
        binding.photos.root.isVisible = !choosing && !cards.isEmpty

        val text = PastText.of(state, bridge, settings.useFtp, settings.photoFolder) {
            Formatter.formatShortFileSize(requireContext(), it)
        }
        binding.title.text = text.title
        binding.detail.text = text.detail
        binding.progress.isVisible = state.step == Step.COPYING
        binding.progress.progress = if (state.total == 0) 0 else state.finished * 100 / state.total
        showButtons(state, bridge)
    }

    private fun showChoice(range: PastRange) = with(binding) {
        rendering = true
        val number = range.amount.toString()
        // Leaves a field that is being typed in alone, as it can be empty for a moment.
        if (!amount.hasFocus() && amount.text.toString() != number) amount.setText(number)
        amount.alpha = if (range.today) 0.4f else 1f // the number does not count then
        UNITS.forEach { (id, choice) ->
            if (!range.today && choice == range.unit) unit.check(id) else unit.uncheck(id)
        }
        shortcuts().forEach { (button, shortcut) -> button.isChecked = shortcut == range }
        rendering = false

        val now = ZonedDateTime.now()
        val start = range.start(now)
        val recent = start.toLocalDate() == now.toLocalDate()
        val day = if (recent) 0 else DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_SHOW_DATE
        val time = DateUtils.formatDateTime(requireContext(), start.toInstant().toEpochMilli(), DateUtils.FORMAT_SHOW_TIME or day)
        since.text = if (recent) "Since $time today" else "Since $time"
    }

    private fun showButtons(state: PastState, bridge: UiState) = with(binding) {
        val connected = bridge.running && bridge.direct
        val photos = state.found?.photos.orEmpty()
        stop.isVisible = state.step == Step.COPYING
        action.isVisible = !stop.isVisible
        val ready = bridge.cameraConnected && (photos.isNotEmpty() || state.problem != null)
        action.isEnabled = state.step == Step.DONE || !connected || ready
        when {
            state.step == Step.DONE || state.problem != null -> action.icon = null
            connected -> action.setIconResource(R.drawable.ic_receive)
            else -> action.setIconResource(R.drawable.ic_wifi)
        }
        action.text = when {
            state.step == Step.DONE -> getString(R.string.setup_done)
            !connected -> getString(R.string.past_connect)
            state.problem != null -> getString(R.string.past_try_again)
            photos.isEmpty() -> "Get photos"
            else -> "Get ${PastText.count(photos.size)}"
        }
    }

    private companion object {
        val UNITS = listOf(
            R.id.minutes to PastRange.Unit.MINUTES,
            R.id.hours to PastRange.Unit.HOURS,
            R.id.days to PastRange.Unit.DAYS,
        )
    }
}
