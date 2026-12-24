package com.hackeresq.photobridge.location

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.text.format.DateFormat
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.hackeresq.photobridge.Guide
import com.hackeresq.photobridge.R
import com.hackeresq.photobridge.databinding.FragmentLocationBinding
import kotlinx.coroutines.launch
import java.util.Date

/** Location mode: keeps the camera supplied with the phone's location. */
class LocationFragment : Fragment(R.layout.fragment_location) {
    private lateinit var binding: FragmentLocationBinding
    private val pairings by lazy { PairingStore(requireContext()) }

    private val askAccess = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (NEEDED.all { granted[it] == true }) start() else toast(R.string.share_needs_access)
    }
    private val askBluetooth = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (bluetoothOn()) start()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        binding = FragmentLocationBinding.bind(view)
        binding.share.setOnClickListener {
            if (LocationShareService.running) LocationShareService.stop(requireContext()) else askAccess.launch(ASKED)
        }
        binding.pairAgain.setOnClickListener {
            pairings.identity = null
            render(LocationShareService.state.value)
        }
        binding.copyLog.setOnClickListener { copyLog() }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                LocationShareService.state.collect(::render)
            }
        }
    }

    private fun bluetoothOn() =
        requireContext().getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true

    private fun start() {
        when {
            !PhoneLocation(requireContext()).switchedOn -> toast(R.string.share_location_off)
            !bluetoothOn() -> askBluetooth.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
            else -> LocationShareService.start(requireContext())
        }
    }

    private fun render(state: ShareState) = with(binding) {
        val paired = pairings.identity != null
        val off = state.phase == SharePhase.OFF
        share.setText(
            when {
                !off -> R.string.share_stop
                paired -> R.string.share_start
                else -> R.string.share_pair
            },
        )
        status.text = when (state.phase) {
            SharePhase.OFF -> state.problem ?: getString(if (paired) R.string.share_off else R.string.share_not_paired)
            SharePhase.LOOKING -> getString(R.string.share_looking)
            SharePhase.CONNECTING -> getString(R.string.share_connecting)
            SharePhase.PAIRING -> getString(R.string.share_pairing)
            SharePhase.SHARING -> getString(R.string.share_active)
        }
        lastSent.visibility = if (state.lastSent != null) View.VISIBLE else View.GONE
        state.lastSent?.let {
            lastSent.text = getString(R.string.share_last_sent, DateFormat.getTimeFormat(requireContext()).format(Date(it)))
        }
        guide.visibility = if (state.phase == SharePhase.SHARING) View.GONE else View.VISIBLE
        val steps = resources.getStringArray(if (paired) R.array.share_steps else R.array.pair_steps)
        guide.text = Guide.format(steps.toList(), current = -1)
        pairAgain.visibility = if (off && paired) View.VISIBLE else View.GONE
        copyLog.visibility = if (state.log.isNotEmpty() && state.phase != SharePhase.SHARING) View.VISIBLE else View.GONE
    }

    private fun copyLog() {
        requireContext().getSystemService(ClipboardManager::class.java).setPrimaryClip(
            ClipData.newPlainText(getString(R.string.copy_log), LocationShareService.state.value.log.joinToString("\n")),
        )
        toast(R.string.log_copied)
    }

    private fun toast(text: Int) = Toast.makeText(requireContext(), text, Toast.LENGTH_LONG).show()

    private companion object {
        val NEEDED = arrayOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_CONNECT,
        )
        val ASKED = NEEDED + Manifest.permission.ACCESS_COARSE_LOCATION +
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                arrayOf(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                emptyArray()
            }
    }
}
