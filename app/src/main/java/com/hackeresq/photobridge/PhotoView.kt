package com.hackeresq.photobridge

import android.content.Context
import android.util.AttributeSet
import androidx.appcompat.widget.AppCompatImageView

/** Shows a whole photo in a frame shaped like the camera's sensor, so the screen does not jump between photos. */
class PhotoView(context: Context, attributes: AttributeSet?) : AppCompatImageView(context, attributes) {
    init {
        scaleType = ScaleType.FIT_CENTER
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(width, (width * 2 / 3).coerceAtMost(maxHeight))
    }
}
