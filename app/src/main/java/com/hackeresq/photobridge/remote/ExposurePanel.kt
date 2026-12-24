package com.hackeresq.photobridge.remote

import android.view.View
import com.google.android.material.button.MaterialButton
import com.google.android.material.slider.Slider
import com.hackeresq.photobridge.R
import com.hackeresq.photobridge.databinding.FragmentRemoteBinding

/** The exposure settings under live view. Tapping one shows a slider for it, tapping it again hides that. */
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
    private var dragging = false

    private val chosen: Item? get() = items.firstOrNull { it.button.id == binding.exposure.checkedButtonId }

    init {
        binding.exposure.addOnButtonCheckedListener { _, _, _ -> showSlider() }
        binding.exposureLower.setOnClickListener { step(-1) }
        binding.exposureHigher.setOnClickListener { step(1) }
        binding.exposureSlider.setLabelFormatter { at ->
            chosen?.let { item -> values[item.setting]?.choices?.getOrNull(at.toInt())?.let(item.setting::format) }.orEmpty()
        }
        binding.exposureSlider.addOnChangeListener { _, at, fromUser ->
            // Screen readers and keyboards move the slider without dragging it.
            if (fromUser && !dragging) choose(at.toInt())
        }
        binding.exposureSlider.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {
                dragging = true
            }

            override fun onStopTrackingTouch(slider: Slider) {
                dragging = false
                choose(slider.value.toInt())
            }
        })
    }

    fun show(newValues: Map<ExposureSetting, ExposureValue>) {
        values = newValues
        binding.exposure.visibility = if (values.isEmpty()) View.GONE else View.VISIBLE
        for (item in items) {
            val value = values[item.setting]
            val label = binding.root.context.getString(item.label)
            item.button.text = "$label\n${value?.let { item.setting.format(it.current) } ?: "-"}"
            item.button.isEnabled = value != null && value.choices.size > 1
            if (!item.button.isEnabled && item.button.isChecked) binding.exposure.uncheck(item.button.id)
        }
        showSlider()
    }

    private fun showSlider() = with(binding) {
        val value = chosen?.let { values[it.setting] }
        val usable = value != null && value.choices.size > 1
        exposureAdjust.visibility = if (usable) View.VISIBLE else View.GONE
        if (!usable || value == null || dragging) return@with
        val last = (value.choices.size - 1).toFloat()
        // The slider must never hold a value outside its range, also not in between.
        exposureSlider.value = 0f
        exposureSlider.valueFrom = 0f
        exposureSlider.valueTo = last
        exposureSlider.stepSize = 1f
        exposureSlider.value = value.choices.indexOf(value.current).coerceAtLeast(0).toFloat()
        exposureSlider.contentDescription = chosen?.let { root.context.getString(it.label) }
    }

    private fun step(by: Int) {
        val value = chosen?.let { values[it.setting] } ?: return
        choose(value.choices.indexOf(value.current) + by)
    }

    private fun choose(index: Int) {
        val setting = chosen?.setting ?: return
        values[setting]?.choices?.getOrNull(index)?.let { onChange(setting, it) }
    }
}
