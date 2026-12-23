package com.hackeresq.photobridge

import android.app.Dialog
import android.content.Intent
import android.os.Bundle
import androidx.annotation.ArrayRes
import androidx.core.os.bundleOf
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.hackeresq.photobridge.databinding.DialogInstructionsBinding

/** Explains what to do on the camera before connecting. Can be turned off by the user. */
class InstructionsDialog : DialogFragment() {
    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val binding = DialogInstructionsBinding.inflate(layoutInflater)
        val steps = resources.getStringArray(requireArguments().getInt(STEPS)).toList()
        binding.steps.text = Guide.format(steps, current = -1)

        fun rememberChoice() {
            if (binding.dontShowAgain.isChecked) {
                Settings.save(requireContext(), Settings.load(requireContext()).copy(skipInstructions = true))
            }
        }
        return MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.instructions_title)
            .setView(binding.root)
            .setPositiveButton(R.string.continue_action) { _, _ ->
                rememberChoice()
                parentFragmentManager.setFragmentResult(CONTINUE, Bundle.EMPTY)
            }
            .setNeutralButton(R.string.section_settings) { _, _ ->
                rememberChoice()
                startActivity(Intent(requireContext(), SettingsActivity::class.java))
            }
            .setNegativeButton(R.string.cancel, null)
            .create()
    }

    companion object {
        private const val STEPS = "steps"
        private const val CONTINUE = "continue"
        private const val TAG = "instructions"

        /** Call from onViewCreated. [action] runs once the user has read the instructions. */
        fun onContinue(fragment: Fragment, action: () -> Unit) {
            fragment.childFragmentManager.setFragmentResultListener(CONTINUE, fragment.viewLifecycleOwner) { _, _ ->
                action()
            }
        }

        /** Shows the instructions, or continues straight away if the user has turned them off. */
        fun showOrContinue(fragment: Fragment, @ArrayRes steps: Int) {
            val manager = fragment.childFragmentManager
            if (Settings.load(fragment.requireContext()).skipInstructions) {
                manager.setFragmentResult(CONTINUE, Bundle.EMPTY)
            } else if (manager.findFragmentByTag(TAG) == null) {
                InstructionsDialog().apply { arguments = bundleOf(STEPS to steps) }.show(manager, TAG)
            }
        }
    }
}

/** Says what is missing from the settings, with a shortcut to fix it. */
fun Fragment.showSettingsProblem(problem: String) {
    Snackbar.make(requireView(), problem, Snackbar.LENGTH_LONG)
        .setAction(R.string.section_settings) {
            startActivity(Intent(requireContext(), SettingsActivity::class.java))
        }
        .show()
}
