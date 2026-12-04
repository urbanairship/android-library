/* Copyright Airship and Contributors */
package com.urbanairship.android.layout.widget

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Build
import android.view.View
import android.view.ViewTreeObserver
import androidx.annotation.ColorInt
import androidx.annotation.MainThread
import com.urbanairship.android.layout.R
import com.urbanairship.android.layout.property.Border
import com.urbanairship.android.layout.property.Shadow
import java.lang.reflect.Method
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * A view that holds one item at its own bounds, so the container holding this view also draws
 * that item's shadow, as though the item were its own child.
 */
internal interface ShadowPassThrough {
    /** The item whose shadow the container draws, or `null` when there is none. */
    val shadowContent: View?
}

/**
 * Draws a view's `box_shadow` from the container that holds it.
 *
 * The view can't draw the shadow itself: it lies outside the view's bounds, and a rounded view
 * clips everything it draws to its outline. Each container calls [drawBehind] from `drawChild`, so
 * a shadow sits directly under its own view and over every earlier sibling.
 */
internal object BoxShadowPainter {

    /**
     * Resolves [shadow] against [view]'s context and stores it on the view for its container.
     *
     * @param view The view the shadow belongs to.
     * @param shadow The shadow, or `null` to remove one.
     * @param border The view's border, whose corners the shadow follows.
     */
    @MainThread
    fun apply(view: View, shadow: Shadow.BoxShadow?, border: Border?) {
        val context = view.context
        val density = context.resources.displayMetrics.density
        val spec = shadow?.let {
            val px = { dp: Float -> dp * density }
            BoxShadowSpec(
                color = it.color.resolve(context),
                spread = px(it.radius),
                blur = px(it.blurRadius),
                offsetX = px(it.offsetX),
                offsetY = px(it.offsetY),
                cornerRadii = border?.radii { dp -> dp * density }
            )
        }

        val hadShadow = view.getTag(R.id.ua_box_shadow) != null
        view.setTag(R.id.ua_box_shadow, spec)
        if (spec != null && !hadShadow) {
            view.addOnLayoutChangeListener(invalidateOnLayout)
        } else if (spec == null && hadShadow) {
            view.removeOnLayoutChangeListener(invalidateOnLayout)
        }
        invalidateHost(view)
    }

    /**
     * Redraws the container that draws [view]'s shadow, if it has one.
     *
     * Moving or hiding a view only updates its own render node, so the shadow recorded in the
     * container's drawing stays where it was until the container is invalidated.
     */
    fun invalidateHost(view: View) {
        if (view.getTag(R.id.ua_box_shadow) == null) return
        var parent = view.parent
        while (parent is ShadowPassThrough) parent = parent.parent
        (parent as? View)?.invalidate()
    }

    /**
     * Draws the shadow of [child], then the shadows of the items inside it through each
     * [ShadowPassThrough], outermost first.
     *
     * @param canvas The container's canvas, as passed to `drawChild`.
     * @param child The child about to be drawn.
     */
    fun drawBehind(canvas: Canvas, child: View) {
        var target = child
        var x = 0f
        var y = 0f
        var alpha = 1f
        while (true) {
            if (target.visibility != View.VISIBLE) return
            x += target.left + target.translationX
            y += target.top + target.translationY
            alpha *= target.fadedAlpha

            (target.getTag(R.id.ua_box_shadow) as? BoxShadowSpec)
                ?.draw(canvas, x, y, target.width, target.height, alpha)
            target = (target as? ShadowPassThrough)?.shadowContent ?: return
        }
    }

    /**
     * Redraws [view]'s shadow each frame an animation moves or fades the view, as a transition
     * does; [apply] only follows layout, and a translation or alpha change alone doesn't redraw
     * the container.
     *
     * @param view The view whose container draws its shadow.
     */
    @MainThread
    fun followAnimations(view: View) {
        var drawnX = view.translationX
        var drawnY = view.translationY
        var drawnAlpha = view.fadedAlpha
        val onPreDraw = ViewTreeObserver.OnPreDrawListener {
            if (view.translationX != drawnX || view.translationY != drawnY || view.fadedAlpha != drawnAlpha) {
                drawnX = view.translationX
                drawnY = view.translationY
                drawnAlpha = view.fadedAlpha
                invalidateHost(view)
            }
            true
        }
        // Registered only while attached, so a frame that's replaced stops being watched.
        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = v.viewTreeObserver.addOnPreDrawListener(onPreDraw)
            override fun onViewDetachedFromWindow(v: View) = v.viewTreeObserver.removeOnPreDrawListener(onPreDraw)
        })
        if (view.isAttachedToWindow) view.viewTreeObserver.addOnPreDrawListener(onPreDraw)
    }

    /** The view's alpha times the `transitionAlpha` a framework `Fade` animates, which `alpha` leaves out. */
    private val View.fadedAlpha: Float
        get() = alpha * if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) transitionAlpha else hiddenTransitionAlpha(this)

    /** Below API 29 the getter is hidden but present, as androidx.transition relied on. */
    private val transitionAlphaGetter: Method? by lazy {
        runCatching { View::class.java.getMethod("getTransitionAlpha") }.getOrNull()
    }

    private fun hiddenTransitionAlpha(view: View): Float =
        transitionAlphaGetter?.let { runCatching { it.invoke(view) as Float }.getOrNull() } ?: 1f

    private val invalidateOnLayout =
        View.OnLayoutChangeListener { v, l, t, r, b, oldL, oldT, oldR, oldB ->
            if (l != oldL || t != oldT || r != oldR || b != oldB) invalidateHost(v)
        }
}

/** A `box_shadow` resolved to pixels and a color, with the blurred mask it last drew. */
private class BoxShadowSpec(
    @ColorInt val color: Int,
    val spread: Float,
    val blur: Float,
    val offsetX: Float,
    val offsetY: Float,
    val cornerRadii: FloatArray?
) {
    /** How far the mask reaches past the view on each side; a blur fades out within ~3 sigma. */
    private val pad = (ceil(spread + blur * 1.8f) + 2f).coerceAtLeast(0f)

    private var mask: Bitmap? = null
    private var maskWidth = -1
    private var maskHeight = -1

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val shape = Path()
    private val rect = RectF()

    fun draw(canvas: Canvas, x: Float, y: Float, width: Int, height: Int, alpha: Float) {
        if (width <= 0 || height <= 0 || alpha <= 0f) return
        // A negative spread can shrink the shape to nothing, which CSS draws as no shadow.
        if (width + spread * 2 <= 0f || height + spread * 2 <= 0f) return
        val mask = mask(width, height)

        canvas.save()
        canvas.translate(x, y)
        // Only the part outside the view shows, as with CSS: a translucent view doesn't reveal it.
        rect.set(0f, 0f, width.toFloat(), height.toFloat())
        shape.reset()
        cornerRadii?.let { shape.addRoundRect(rect, it, Path.Direction.CW) }
            ?: shape.addRect(rect, Path.Direction.CW)
        canvas.clipOutPath(shape)

        paint.color = color
        paint.alpha = (Color.alpha(color) * alpha).roundToInt()
        rect.set(-pad + offsetX, -pad + offsetY, width + pad + offsetX, height + pad + offsetY)
        canvas.drawBitmap(mask, null, rect, paint)
        canvas.restore()
    }

    /**
     * Returns the `BlurMaskFilter` radius that blurs as a CSS blur radius of [cssBlur] does.
     *
     * CSS blurs with a standard deviation of half the radius; Skia uses `0.57735 * radius + 0.5`.
     *
     * @param cssBlur The CSS blur radius, in px.
     * @return The equivalent `BlurMaskFilter` radius, in px.
     */
    private fun skiaBlurRadius(cssBlur: Float): Float =
        ((cssBlur / 2f - 0.5f) / 0.57735f).coerceAtLeast(0.01f)

    /** The view's shape grown by [spread] and blurred, as alpha only so [color] tints it. */
    private fun mask(width: Int, height: Int): Bitmap {
        mask?.let { if (width == maskWidth && height == maskHeight) return it }

        val bitmap = Bitmap.createBitmap(
            (width + pad * 2).toInt(),
            (height + pad * 2).toInt(),
            Bitmap.Config.ALPHA_8
        )
        // A software canvas, because a hardware one only blurs from API 28.
        val canvas = Canvas(bitmap)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        if (blur > 0f) fill.maskFilter = BlurMaskFilter(skiaBlurRadius(blur), BlurMaskFilter.Blur.NORMAL)

        val grown = RectF(pad - spread, pad - spread, pad + width + spread, pad + height + spread)
        val radii = cornerRadii
        if (radii == null) {
            canvas.drawRect(grown, fill)
        } else {
            // CSS grows each rounded corner by the spread, down to square, and leaves square ones square.
            val grownRadii = FloatArray(8) {
                if (radii[it] > 0f) (radii[it] + spread).coerceAtLeast(0f) else 0f
            }
            canvas.drawPath(Path().apply { addRoundRect(grown, grownRadii, Path.Direction.CW) }, fill)
        }

        this.mask = bitmap
        maskWidth = width
        maskHeight = height
        return bitmap
    }
}
