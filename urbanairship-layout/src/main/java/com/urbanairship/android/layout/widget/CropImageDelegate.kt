package com.urbanairship.android.layout.widget

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.RectF
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ImageView
import android.widget.ImageView.ScaleType
import com.urbanairship.android.layout.property.HorizontalPosition
import com.urbanairship.android.layout.property.Position
import com.urbanairship.android.layout.property.VerticalPosition
import com.urbanairship.android.layout.view.ImageButtonView
import com.urbanairship.android.layout.view.MediaView
import java.lang.ref.WeakReference

/**
 * Delegate for shared `ImageView` cropping logic. Used by `CropImageButton` and `CropImageView`,
 * which are base classes that are used in [ImageButtonView] and [MediaView].
 */
internal class CropImageDelegate(view: ImageView) {

    private val weakView = WeakReference(view)

    private var offsetHorizontal = DEFAULT_OFFSET
    private var offsetVertical = DEFAULT_OFFSET

    private var parentWidthSpec: Int = 0
    private var parentHeightSpec: Int = 0

    /**
     * The fraction of the view's size the image is drawn at, centred. Media fit and crop position
     * apply as if the view were that size; the view's background and touch area keep its full size.
     */
    var contentScale: Float = 1f
        set(value) {
            if (field == value) return
            field = value
            weakView.get()?.invalidate()
        }

    /**
     * Runs [drawContent] scaled by [contentScale] about the view's centre and clipped to that scaled
     * box, so a cropping fit shows only what it would in a view of that size.
     *
     * @param canvas The canvas the view draws on.
     * @param drawContent The view's own image drawing.
     */
    fun drawScaled(canvas: Canvas, drawContent: () -> Unit) {
        val view = weakView.get()
        if (view == null || contentScale == 1f) {
            drawContent()
            return
        }
        val saveCount = canvas.save()
        canvas.scale(contentScale, contentScale, view.width / 2f, view.height / 2f)
        canvas.clipRect(0f, 0f, view.width.toFloat(), view.height.toFloat())
        drawContent()
        canvas.restoreToCount(saveCount)
    }

    init {
        view.scaleType = ScaleType.MATRIX
    }

    fun onSizeChanged() {
        applyCropOffset()
    }

    fun setImageDrawable() {
        applyCropOffset()
    }

    fun setParentLayoutParams(layoutParams: ViewGroup.LayoutParams?) {
        parentWidthSpec = layoutParams?.width ?: 0
        parentHeightSpec = layoutParams?.height ?: 0
        applyCropOffset()
    }

    fun setImagePosition(position: Position?) {
        val view = weakView.get() ?: return

        view.setScaleType(ScaleType.MATRIX)

        offsetHorizontal = position.offsetHorizontal()
        offsetVertical = position.offsetVertical()
        applyCropOffset()
    }

    private fun applyCropOffset() {
        val view = weakView.get() ?: return
        val drawable = view.getDrawable() ?: return

        // Bail if we're not using a matrix scale type.
        if (view.scaleType != ScaleType.MATRIX) return

        val drawableWidth = drawable.intrinsicWidth
        val drawableHeight = drawable.intrinsicHeight
        if (drawableWidth <= 0 || drawableHeight <= 0) return
        val viewWidth: Int = with(view) { width - paddingLeft - paddingRight }
        val viewHeight: Int = with(view) { height - paddingTop - paddingBottom }

        val scale = when {
            // 100% width, auto height -> scale to fit width
            parentWidthSpec == MATCH_PARENT && parentHeightSpec == WRAP_CONTENT ->
                viewWidth.toFloat() / drawableWidth.toFloat()

            // auto width, 100% height -> scale to fit height
            parentHeightSpec == MATCH_PARENT && parentWidthSpec == WRAP_CONTENT ->
                viewHeight.toFloat() / drawableHeight.toFloat()

            // Drawable is shorter than view. Scale it to fill the view height.
            drawableWidth * viewHeight > drawableHeight * viewWidth ->
                viewHeight.toFloat() / drawableHeight.toFloat()

            // Drawable is taller than view. Scale it to fill the view width.
            else -> viewWidth.toFloat() / drawableWidth.toFloat()
        }

        val widthRatio = viewWidth / scale
        val heightRatio = viewHeight / scale
        val xOffset = offsetHorizontal * (drawableWidth - widthRatio)
        val yOffset = offsetVertical * (drawableHeight - heightRatio)

        val src = RectF(xOffset, yOffset, xOffset + widthRatio, yOffset + heightRatio)
        val dest = RectF(0f, 0f, viewWidth.toFloat(), viewHeight.toFloat())

        val matrix: Matrix = view.getImageMatrix().apply {
            // Fit the cropped image into the view bounds.
            setRectToRect(src, dest, Matrix.ScaleToFit.FILL)
        }

        view.setImageMatrix(matrix)
    }

    private fun Position?.offsetHorizontal(): Float = when (this?.horizontal) {
        HorizontalPosition.START -> 0f
        HorizontalPosition.CENTER -> 0.5f
        HorizontalPosition.END -> 1f
        null -> DEFAULT_OFFSET
    }

    private fun Position?.offsetVertical(): Float = when (this?.vertical) {
        VerticalPosition.TOP -> 0f
        VerticalPosition.CENTER -> 0.5f
        VerticalPosition.BOTTOM -> 1f
        null -> DEFAULT_OFFSET
    }

    companion object {
        private const val DEFAULT_OFFSET = 0.5f
    }
}
