package com.hackeresq.photobridge

import android.app.Dialog
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.os.bundleOf
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.hackeresq.photobridge.location.PairingStore

/**
 * Takes the user through pairing before something that uses the camera's Bluetooth, and then runs
 * [onReady]. Has to be created together with [fragment]. [key] tells several on one screen apart.
 */
class PairFirst(private val fragment: Fragment, private val key: String, private val onReady: () -> Unit) {
    private val settings = fragment.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (PairingStore(fragment.requireContext()).paired) onReady()
    }

    /** Call from onViewCreated. */
    fun attach() = fragment.childFragmentManager.setFragmentResultListener(key, fragment.viewLifecycleOwner) { _, result ->
        if (result.getBoolean(SKIP)) onReady() else settings.launch(SettingsActivity.pairing(fragment.requireContext()))
    }

    /** With [optional], the user can also go on without pairing and is not asked again. */
    fun run(optional: Boolean) {
        val context = fragment.requireContext()
        val manager = fragment.childFragmentManager
        if (PairingStore(context).paired || (optional && Settings.load(context).skipPairing)) {
            onReady()
        } else if (manager.findFragmentByTag(TAG) == null) {
            PairDialog().apply { arguments = bundleOf(OPTIONAL to optional, KEY to key) }.show(manager, TAG)
        }
    }

    class PairDialog : DialogFragment() {
        override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
            val optional = requireArguments().getBoolean(OPTIONAL)
            fun answer(skip: Boolean) = parentFragmentManager.setFragmentResult(requireArguments().getString(KEY)!!, bundleOf(SKIP to skip))
            val builder = MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.pair_first_title)
                .setMessage(if (optional) R.string.pair_first_wifi else R.string.pair_first_location)
                .setPositiveButton(R.string.pair_first_action) { _, _ -> answer(skip = false) }
                .setNegativeButton(R.string.cancel, null)
            if (optional) {
                builder.setNeutralButton(R.string.pair_first_skip) { _, _ ->
                    Settings.save(requireContext(), Settings.load(requireContext()).copy(skipPairing = true))
                    answer(skip = true)
                }
            }
            return builder.create()
        }
    }

    private companion object {
        const val TAG = "pair"
        const val KEY = "key"
        const val SKIP = "skip"
        const val OPTIONAL = "optional"
    }
}
