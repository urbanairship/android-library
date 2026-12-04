/* Copyright Airship and Contributors */
package com.urbanairship.android.layout.widget

import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.os.Build

/**
 * Draws a border stroke and the fill inside it.
 *
 * The fill stops at the stroke's inner edge, so a translucent stroke is drawn over what is behind the view
 * rather than over the fill. Under an opaque stroke the fill runs to the outer edge instead, so the page
 * can't show through where the fill's and the stroke's antialiased edges meet.
 *
 * Corners follow the shape [clipInsideStroke] and the view's outline use, where `Path.addRoundRect` scales
 * overrunning radii down together, as CSS does; `MaterialShapeDrawable` clamps them differently, so its
 * stroke corners get clipped by the outline.
 *
 * @param outerRadii the outline's corner radii in pixels, top-left first, each as an x then a y; null for
 * square corners.
 * @param strokePx the stroke width, in pixels.
 * @param fillColors the fill colors, by view state, or null to draw no fill.
 * @param strokeColors the stroke colors, by view state, or null to draw no stroke.
 */
internal class BorderDrawable(
    private val outerRadii: FloatArray?,
    private val strokePx: Int,
    private val fillColors: ColorStateList?,
    private val strokeColors: ColorStateList?
) : Drawable() {

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var fillColor = fillColors?.defaultColor ?: Color.TRANSPARENT
    private var strokeColor = strokeColors?.defaultColor ?: Color.TRANSPARENT
    private var drawableAlpha = 255
    private val inner = Path()
    private val outer = Path()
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
        }
        outer.rewind()
        addBox(outer, left, top, right, bottom, 0f)

        val hasStroke = strokeColors != null && strokePx > 0
        if (fillColors != null) {
            val strokeIsOpaque = hasStroke && Color.alpha(strokeColor) == 255 && drawableAlpha == 255
            canvas.drawPath(if (strokeIsOpaque) outer else inner, fillPaint.withColor(fillColor))
        }

        if (!hasStroke) return
        ring.set(outer)
        ring.op(inner, Path.Op.DIFFERENCE)
        canvas.drawPath(ring, strokePaint.withColor(strokeColor))
    }

    /** Reports the outer box, which the view clips to, casts its shadow from and rings focus around. */
    override fun getOutline(outline: Outline) {
        val radii = outerRadii
        when {
            radii == null -> outline.setRect(bounds)
            radii.all { it == radii[0] } -> outline.setRoundRect(bounds, radii[0])
            else -> {
                val path = Path()
                addBox(path, bounds.left.toFloat(), bounds.top.toFloat(), bounds.right.toFloat(), bounds.bottom.toFloat(), 0f)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) outline.setPath(path) else @Suppress("DEPRECATION") outline.setConvexPath(path)
            }
        }
        outline.alpha = drawableAlpha / 255f
    }

    private fun Paint.withColor(color: Int): Paint = apply {
        this.color = color
        alpha = Color.alpha(color) * drawableAlpha / 255
    }

    private fun addBox(path: Path, left: Float, top: Float, right: Float, bottom: Float, inset: Float) {
        val radii = outerRadii
        if (radii == null) {
            path.addRect(left, top, right, bottom, Path.Direction.CW)
        } else {
            path.addRoundRect(left, top, right, bottom, FloatArray(8) { (radii[it] - inset).coerceAtLeast(0f) }, Path.Direction.CW)
        }
    }

    override fun isStateful(): Boolean = fillColors?.isStateful == true || strokeColors?.isStateful == true

    override fun onStateChange(state: IntArray): Boolean {
        val fill = fillColors?.getColorForState(state, fillColors.defaultColor) ?: Color.TRANSPARENT
        val stroke = strokeColors?.getColorForState(state, strokeColors.defaultColor) ?: Color.TRANSPARENT
        if (fill == fillColor && stroke == strokeColor) return false
        fillColor = fill
        strokeColor = stroke
        return true
    }

    override fun getAlpha(): Int = drawableAlpha

    override fun setAlpha(alpha: Int) {
        drawableAlpha = alpha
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
