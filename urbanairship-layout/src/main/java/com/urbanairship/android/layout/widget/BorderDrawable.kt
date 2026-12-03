/* Copyright Airship and Contributors */
package com.urbanairship.android.layout.widget

import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable

/**
 * Draws a border stroke and the fill inside it.
 *
 * The fill stops at the stroke's inner edge, so a translucent stroke is drawn over what is behind the view
 * rather than over the fill. Corners follow the shape [clipInsideStroke] and the view's outline use, where
 * `Path.addRoundRect` scales overrunning radii down together, as CSS does; `MaterialShapeDrawable` clamps
 * them differently, so its stroke corners get clipped by the outline.
 *
 * @param outerRadii the outline's corner radii in pixels, top-left first, each as an x then a y; null for
 * square corners.
 * @param strokePx the stroke width, in pixels.
 * @param fillColors the fill colors, by view state.
 * @param strokeColors the stroke colors, by view state, or null to draw no stroke.
 */
internal class BorderDrawable(
    private val outerRadii: FloatArray?,
    private val strokePx: Int,
    private val fillColors: ColorStateList,
    private val strokeColors: ColorStateList?
) : Drawable() {

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fillColors.defaultColor }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = strokeColors?.defaultColor ?: 0 }
    private val inner = Path()
    private val ring = Path()

    override fun draw(canvas: Canvas) {
        val stroke = strokePx.toFloat()
        val left = bounds.left.toFloat()
        val top = bounds.top.toFloat()
        val right = bounds.right.toFloat()
        val bottom = bounds.bottom.toFloat()

        inner.rewind()
        if (right - left > 2 * stroke && bottom - top > 2 * stroke) {
            addBox(inner, left + stroke, top + stroke, right - stroke, bottom - stroke, stroke)
            canvas.drawPath(inner, fillPaint)
        }

        if (strokeColors == null || strokePx <= 0) return
        ring.rewind()
        addBox(ring, left, top, right, bottom, 0f)
        ring.op(inner, Path.Op.DIFFERENCE)
        canvas.drawPath(ring, strokePaint)
    }

    private fun addBox(path: Path, left: Float, top: Float, right: Float, bottom: Float, inset: Float) {
        val radii = outerRadii
        if (radii == null) {
            path.addRect(left, top, right, bottom, Path.Direction.CW)
        } else {
            path.addRoundRect(left, top, right, bottom, FloatArray(8) { (radii[it] - inset).coerceAtLeast(0f) }, Path.Direction.CW)
        }
    }

    override fun isStateful(): Boolean = fillColors.isStateful || strokeColors?.isStateful == true

    override fun onStateChange(state: IntArray): Boolean {
        val fill = fillColors.getColorForState(state, fillColors.defaultColor)
        val stroke = strokeColors?.getColorForState(state, strokeColors.defaultColor) ?: 0
        if (fill == fillPaint.color && stroke == strokePaint.color) return false
        fillPaint.color = fill
        strokePaint.color = stroke
        return true
    }

    override fun setAlpha(alpha: Int) {
        fillPaint.alpha = alpha
        strokePaint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        fillPaint.colorFilter = colorFilter
        strokePaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
