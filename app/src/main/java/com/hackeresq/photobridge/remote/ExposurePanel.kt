package com.hackeresq.photobridge.remote

import androidx.core.view.isVisible
import com.google.android.material.button.MaterialButton
import com.hackeresq.photobridge.R
import com.hackeresq.photobridge.databinding.FragmentRemoteBinding

/** The exposure settings under live view, and a row of values for the one that is chosen. */
class ExposurePanel(
    private val binding: FragmentRemoteBinding,
    private val onChange: (ExposureSetting, String) -> Unit,
) {
    private class Item(val setting: ExposureSetting, val label: Int, val button: MaterialButton)

    private val items = listOf(
        Item(ExposureSetting.SHUTTER, R.string.exposure_shutter, binding.shutterSpeed),
        Item(ExposureSetting.APERTURE, R.string.exposure_aperture, binding.aperture),
        Item(ExposureSetting.ISO, R.string.exposure_iso, binding.iso),
        Item(ExposureSetting.COMPENSATION, R.string.exposure_compensation, binding.compensation),
    )
    private var values: Map<ExposureSetting, ExposureValue> = emptyMap()

    private val chosen: Item? get() = items.firstOrNull { it.button.id == binding.exposure.checkedButtonId }

    init {
        // The group limits its buttons to one line when they are added.
        items.forEach {
            it.button.maxLines = 2
            it.button.ellipsize = null
        }
        binding.exposure.addOnButtonCheckedListener { _, _, checked -> if (checked) showValues() }
        binding.exposureValues.onChoose = { index ->
            val setting = chosen?.setting
            values[setting]?.choices?.getOrNull(index)?.let { onChange(setting!!, it) }
        }
    }

    fun show(newValues: Map<ExposureSetting, ExposureValue>) {
        values = newValues
        binding.exposure.isVisible = values.isNotEmpty()
        for (item in items) {
            val value = values[item.setting]
            val label = binding.root.context.getString(item.label)
            item.button.text = "$label\n${value?.let { item.setting.format(it.current) } ?: "-"}"
            item.button.isEnabled = value != null && value.choices.size > 1
        }
        if (chosen?.button?.isEnabled != true) {
            val first = items.firstOrNull { it.button.isEnabled }
            if (first != null) binding.exposure.check(first.button.id) else binding.exposure.clearChecked()
        }
        showValues()
    }

    private fun showValues() {
        val item = chosen
        val value = values[item?.setting]?.takeIf { it.choices.size > 1 }
        binding.exposureValues.isVisible = value != null
        if (item == null || value == null) return
        binding.exposureValues.contentDescription = binding.root.context.getString(item.label)
        binding.exposureValues.show(value.choices.map(item.setting::format), value.choices.indexOf(value.current))
    }
}
