package com.hackeresq.photobridge.remote

import android.annotation.SuppressLint
import android.content.Context
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import androidx.appcompat.widget.AppCompatTextView
import androidx.core.content.ContextCompat
import androidx.core.widget.TextViewCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.LinearSnapHelper
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.R as MaterialR
import com.google.android.material.color.MaterialColors
import com.hackeresq.photobridge.R

/** A row of values with the current one in the middle. Swipe it, or tap a value, to choose another. */
class ValuePicker(context: Context, attributes: AttributeSet?) : RecyclerView(context, attributes) {
    var onChoose: (Int) -> Unit = {}

    private var values: List<String> = emptyList()
    private var current = -1
    private var swiped = false
    private val row = LinearLayoutManager(context, HORIZONTAL, false)
    private val snap = LinearSnapHelper()
    private val itemWidth = (ITEM_DP * resources.displayMetrics.density).toInt()

    init {
        layoutManager = row
        adapter = Values()
        clipToPadding = false
        itemAnimator = null
        overScrollMode = OVER_SCROLL_NEVER
        snap.attachToRecyclerView(this)
    }

    fun show(newValues: List<String>, index: Int) {
        if (newValues == values && index == current) return
        values = newValues
        current = index
        @SuppressLint("NotifyDataSetChanged") // the old and new value both change, wherever they are
        adapter?.notifyDataSetChanged()
        if (scrollState == SCROLL_STATE_IDLE) center()
    }

    private fun center() {
        if (current >= 0) row.scrollToPositionWithOffset(current, 0)
    }

    private fun style(attribute: Int) =
        TypedValue().also { context.theme.resolveAttribute(attribute, it, true) }.resourceId

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val side = ((w - itemWidth) / 2).coerceAtLeast(0)
        post {
            setPadding(side, 0, side, 0)
            center()
        }
    }

    override fun onScrollStateChanged(state: Int) {
        if (state == SCROLL_STATE_DRAGGING) swiped = true
        if (state != SCROLL_STATE_IDLE || !swiped) return
        swiped = false
        val index = snap.findSnapView(row)?.let(::getChildAdapterPosition) ?: return
        if (index != NO_POSITION && index != current) onChoose(index)
    }

    private inner class Values : Adapter<Value>() {
        override fun getItemCount() = values.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Value(AppCompatTextView(parent.context))

        override fun onBindViewHolder(holder: Value, position: Int) = holder.show(values[position], position == current)
    }

    private inner class Value(private val text: AppCompatTextView) : ViewHolder(text) {
        private val chosenColor = ContextCompat.getColor(text.context, R.color.accent)
        private val otherColor = MaterialColors.getColor(this@ValuePicker, MaterialR.attr.colorOnSurfaceVariant)

        init {
            text.layoutParams = LayoutParams(itemWidth, LayoutParams.MATCH_PARENT)
            text.gravity = Gravity.CENTER
            text.maxLines = 1
            text.setOnClickListener {
                val index = bindingAdapterPosition
                if (index != NO_POSITION && index != current) onChoose(index)
            }
        }

        fun show(value: String, chosen: Boolean) {
            val look = if (chosen) MaterialR.attr.textAppearanceTitleLarge else MaterialR.attr.textAppearanceBodyLarge
            TextViewCompat.setTextAppearance(text, style(look))
            text.setTextColor(if (chosen) chosenColor else otherColor)
            text.text = value
            text.isSelected = chosen
        }
    }

    private companion object {
        const val ITEM_DP = 72
    }
}
