package com.hackeresq.photobridge

import android.content.Context
import android.graphics.Matrix
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import com.google.android.material.imageview.ShapeableImageView

/**
 * Fills its frame with a photo and cuts off what does not fit. Of a portrait it shows a part near the
 * top, as that is where faces usually are. The frame is 3:2 unless the layout gives it a height.
 */
class FilledPhotoView(context: Context, attributes: AttributeSet?) : ShapeableImageView(context, attributes) {
    init {
        scaleType = ScaleType.MATRIX
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        } else {
            val height = (MeasureSpec.getSize(widthMeasureSpec) * 2 / 3).coerceAtMost(maxHeight)
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        fill()
    }

    override fun setImageDrawable(drawable: Drawable?) {
        super.setImageDrawable(drawable)
        fill()
    }

    private fun fill() {
        val photo = drawable ?: return
        if (width == 0 || height == 0 || photo.intrinsicWidth <= 0 || photo.intrinsicHeight <= 0) return
        imageMatrix = matrix(photo.intrinsicWidth, photo.intrinsicHeight, width, height)
    }

    companion object {
        private const val FROM_TOP = 0.1f

        internal fun matrix(photoWidth: Int, photoHeight: Int, width: Int, height: Int): Matrix {
            val scale = maxOf(width.toFloat() / photoWidth, height.toFloat() / photoHeight)
            return Matrix().apply {
                setScale(scale, scale)
                postTranslate((width - photoWidth * scale) / 2, (height - photoHeight * scale) * FROM_TOP)
            }
        }
    }
}
