package com.urbanairship.android.layout.widget

import android.content.Context
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.ViewGroup
import androidx.annotation.AttrRes
import com.urbanairship.android.layout.property.Position
import com.google.android.material.imageview.ShapeableImageView

/** Base `AppCompatImageView` with support for "fit_crop" and image positioning. */
internal class CropImageView(
    context: Context,
    attrs: AttributeSet? = null,
    @AttrRes defStyleAttr: Int = 0
) : ShapeableImageView(context, attrs, defStyleAttr) {

    private val delegate = CropImageDelegate(this)

    init {
        setScaleType(ScaleType.MATRIX)
    }

    /** See [CropImageDelegate.contentScale]. */
    var contentScale: Float
        get() = delegate.contentScale
        set(value) {
            delegate.contentScale = value
        }

    override fun onDraw(canvas: Canvas) {
        delegate.drawScaled(canvas) { super.onDraw(canvas) }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        delegate.onSizeChanged()
    }

    override fun setImageDrawable(drawable: Drawable?) {
        super.setImageDrawable(drawable)
        delegate.setImageDrawable()
    }

    fun setParentLayoutParams(layoutParams: ViewGroup.LayoutParams?) {
        delegate.setParentLayoutParams(layoutParams)
    }

    fun setImagePosition(position: Position?) {
        delegate.setImagePosition(position)
    }
}
