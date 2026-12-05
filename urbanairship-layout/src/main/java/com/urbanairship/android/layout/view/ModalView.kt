/* Copyright Airship and Contributors */
package com.urbanairship.android.layout.view

import com.urbanairship.android.layout.model.Background
import com.urbanairship.android.layout.property.EnvironmentConditionsContext
import com.urbanairship.android.layout.property.NamedColorsContext
import com.urbanairship.android.layout.ui.EnvironmentConditionsWatcher
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Rect
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.constraintlayout.widget.ConstraintLayout.LayoutParams.MATCH_CONSTRAINT
import androidx.constraintlayout.widget.ConstraintLayout.LayoutParams.MATCH_PARENT
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import com.urbanairship.android.layout.environment.EnvironmentFrameTracker
import com.urbanairship.android.layout.ModalPresentation
import com.urbanairship.android.layout.environment.ViewEnvironment
import com.urbanairship.android.layout.model.AnyModel
import com.urbanairship.android.layout.property.ModalPlacement
import com.urbanairship.android.layout.property.PlacementSafeArea
import com.urbanairship.android.layout.property.safeAreaInsets
import com.urbanairship.android.layout.property.withSafeArea
import com.urbanairship.android.layout.property.toPhysicalPx
import com.urbanairship.android.layout.util.ConstraintSetBuilder
import com.urbanairship.android.layout.util.LayoutUtils
import com.urbanairship.android.layout.util.ResourceUtils
import com.urbanairship.android.layout.util.WindowPixels
import com.urbanairship.android.layout.widget.BoxShadowPainter
import com.urbanairship.android.layout.widget.ClippableFrameLayout
import com.urbanairship.android.layout.widget.ConstrainedFrameLayout
import com.urbanairship.android.layout.widget.FocusRing

internal class ModalView(
    context: Context,
    private val model: AnyModel,
    private val presentation: ModalPresentation,
    viewEnvironment: ViewEnvironment
) : ConstraintLayout(context) {

    private val windowTouchSlop by lazy {
        ViewConfiguration.get(context).scaledWindowTouchSlop
    }

    private val modalFrame: ViewGroup

    /** The modal frame. Exposed so the activity can scope the window transition to it. */
    internal val frameView: View get() = modalFrame

    /**
     * Full-bleed scrim drawn behind the modal frame. Exposed so the window transition can
     * fade it independently of the modal frame's slide/explode.
     */
    internal val shadeView: View

    /** What the placement's colors resolve against, so they see the layout's environment conditions and named colors. */
    private val conditionsContext = NamedColorsContext.wrap(
        EnvironmentConditionsContext.wrap(context) { model.environmentConditionValues },
        model.namedColors
    )

    private val placement: ModalPlacement

    /**
     * Called once the layout's environment conditions select a different placement; this view stops
     * applying and reporting [placement] from then on, and the activity recreates.
     */
    var onPlacementSuperseded: (() -> Unit)? = null

    /**
     * Set once a configuration change or the layout's environment conditions resolve a different
     * placement. `ModalActivity` recreates for that, but asynchronously, so until then this view
     * stops applying and reporting the old one.
     */
    private var isPlacementSuperseded = false

    /** The window [applyConstraints] last sized the frame against. */
    private var constrainedWindow: WindowPixels? = null

    /** The modal frame's min height as declared by the layout (e.g. `min_height: 100%`). */
    private var initialModalFrameMinHeight: Int = 0

    private var lastAppliedImeBottom: Int = 0

    private var clickOutsideListener: OnClickListener? = null

    /** Reports this view's bounds as `$environment.frame`: the space the host gives the scene. */
    private val environmentFrame = EnvironmentFrameTracker { frame, isFirst ->
        model.publishEnvironment(this, frame, immediate = isFirst)
    }

    init {
        model.seedEnvironment(this)
        placement = resolvePlacement()
        clipToPadding = false

        val size = placement.size
        val margin = placement.margin
        modalFrame = ConstrainedFrameLayout(conditionsContext, size).apply {
            id = generateViewId()
            layoutParams = LayoutParams(MATCH_CONSTRAINT, MATCH_CONSTRAINT).apply {
                margin?.let {
                    setMargins(
                        ResourceUtils.dpToPx(context, it.start).toInt(),
                        ResourceUtils.dpToPx(context, it.top).toInt(),
                        ResourceUtils.dpToPx(context, it.end).toInt(),
                        ResourceUtils.dpToPx(context, it.bottom).toInt()
                    )
                }
            }
            clipChildren = false
            clipToPadding = false
            outlineProvider = ViewOutlineProvider.BOUNDS

            LayoutUtils.applyBorderAndBackground(this,null, placement.border, placement.backgroundColor)
        }

        val containerView = ClippableFrameLayout(context).apply {
            layoutParams = FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)

            placement.border
                ?.innerRadii { ResourceUtils.dpToPx(context, it) }
                ?.let {
                    setClipPathBorderRadius(it)
                }
        }

        containerView.addView(model.createView(context, viewEnvironment, null))

        modalFrame.addView(containerView)
        addView(modalFrame)

        shadeView = View(conditionsContext).apply {
            layoutParams = LayoutParams(MATCH_PARENT, MATCH_PARENT)
        }

        addView(shadeView, 0)
        BoxShadowPainter.followAnimations(modalFrame)
        applyShadeAndShadow()

        applyConstraints()
        EnvironmentConditionsWatcher(this, model) { onEnvironmentConditionsChanged() }
        FocusRing.install(this)

        if (viewEnvironment.isIgnoringSafeAreas) {
            setOnApplyWindowInsetsListener(modalFrame) { _: View, insets: WindowInsetsCompat ->
                ViewCompat.dispatchApplyWindowInsets(containerView, insets)
            }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        super.dispatchKeyEvent(event) || dispatchScenePagerKey(event)

    /** Sizes and positions the modal frame against the current window. */
    private fun applyConstraints() {
        val size = placement.size
        val margin = placement.margin
        val viewId = modalFrame.id
        val relativeToWindow = placement.safeArea.isWindow

        // Percent base: the region `size_relative_to` names, which applySafeArea pads this view to.
        val window = ResourceUtils.getWindowPixels(context, this)
        constrainedWindow = window
        val windowWidthPx = window.width(relativeToWindow)
        val windowHeightPx = window.height(relativeToWindow)

        // Overflow bound / fitted-size target: window minus the frame's outer margins.
        val horizontalMargin = (margin?.start ?: 0) + (margin?.end ?: 0)
        val verticalMargin = (margin?.top ?: 0) + (margin?.bottom ?: 0)
        val horizontalMarginPx = ResourceUtils.dpToPx(context, horizontalMargin).toInt()
        val verticalMarginPx = ResourceUtils.dpToPx(context, verticalMargin).toInt()

        val availableWidthPx = (windowWidthPx - horizontalMarginPx).coerceAtLeast(0)
        val availableHeightPx = (windowHeightPx - verticalMarginPx).coerceAtLeast(0)

        val constraints = ConstraintSetBuilder.newBuilder(context, this)
            .constrainWithinParent(viewId)
            .width(size, relativeToWindow, viewId, margin = margin)
            .height(size, relativeToWindow, viewId, margin = margin)
            .aspectRatioWithinBounds(
                size = size,
                viewId = viewId,
                windowWidthPx = windowWidthPx,
                windowHeightPx = windowHeightPx,
                availableWidthPx = availableWidthPx,
                availableHeightPx = availableHeightPx,
                ignoreSafeArea = relativeToWindow
            )
            .position(placement.position, viewId)
            // applyTo overwrites the frame's layout-param margins with the set's, so they go in the set too.
            .margin(margin, viewId)
            .build()

        constraints.applyTo(this)
        initialModalFrameMinHeight =
            constraints.getConstraint(modalFrame.id).layout.heightMin.coerceAtLeast(0)
    }

    /** The inset on each edge the placement respects; the frame is moved in off any it reaches into. */
    private var respectedInsets: Insets = Insets.NONE
        set(value) {
            if (field == value) return
            field = value
            requestLayout()
        }

    /**
     * Pads this view to the placement's region, keeps the frame out of the respected edges, and
     * returns the insets the scene is handed; see [modalSafeArea].
     *
     * @param windowInsets the insets this view received.
     * @param fitsDecor whether the decor already keeps the window inside the system bars, below API 28.
     * @return the insets to dispatch to the scene.
     */
    internal fun applySafeArea(windowInsets: WindowInsetsCompat, fitsDecor: Boolean): WindowInsetsCompat {
        receivedInsets = windowInsets
        val isRtl = layoutDirection == LAYOUT_DIRECTION_RTL
        val safeArea = modalSafeArea(
            windowInsets = windowInsets,
            safeArea = placement.safeArea,
            marginPx = placement.margin.toPhysicalPx(context, isRtl),
            isRtl = isRtl,
            fitsDecor = fitsDecor,
            frameDistance = frameDistance
        )
        updatePadding(
            left = safeArea.padding.left,
            top = safeArea.padding.top,
            right = safeArea.padding.right,
            bottom = safeArea.padding.bottom
        )
        respectedInsets = safeArea.respected
        if (safeArea.tracksKeyboard) {
            applyKeyboardInset(windowInsets.getInsets(WindowInsetsCompat.Type.ime()).bottom)
        }
        return safeArea.handed
    }

    /** The insets [applySafeArea] last received, or null before any. */
    private var receivedInsets: WindowInsetsCompat? = null

    /** The frame's distance from each edge of this view, which spans the window, at its last layout; null before one. */
    private var frameDistance: Insets? = null

    /** The specs this view was last measured with, to measure it again mid-layout. */
    private var measureSpecs = Pair(0, 0)

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        layoutFrame(changed, left, top, right, bottom)
        // Re-handed insets can resize an `auto` frame's content, and the relayout they request stops here unrun.
        var passes = 0
        while (trackFrameDistance(right - left, bottom - top) && modalFrame.isLayoutRequested && passes++ < 2) {
            forceLayout()
            measure(measureSpecs.first, measureSpecs.second)
            layoutFrame(changed, left, top, right, bottom)
        }
        // Lay the shade out over the full view, ignoring the system-bar padding, so it dims
        // edge-to-edge. ConstraintLayout still insets the modal frame within the padding.
        shadeView.layout(0, 0, right - left, bottom - top)
        if (!isPlacementSuperseded) environmentFrame.onLayout(right - left, bottom - top)
    }

    private fun layoutFrame(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        keepFrameOutOfRespectedInsets(right - left, bottom - top)
    }

    /**
     * Moves each side of the frame that reaches into a respected inset in to the inset's edge,
     * shrinking the frame; an `auto` height is capped there and its content scrolls.
     *
     * @param width this view's width.
     * @param height this view's height.
     */
    private fun keepFrameOutOfRespectedInsets(width: Int, height: Int) {
        val insets = respectedInsets
        if (insets == Insets.NONE) return
        val left = maxOf(modalFrame.left, insets.left)
        val top = maxOf(modalFrame.top, insets.top)
        val right = minOf(modalFrame.right, width - insets.right).coerceAtLeast(left)
        val bottom = minOf(modalFrame.bottom, height - insets.bottom).coerceAtLeast(top)
        if (left == modalFrame.left && top == modalFrame.top && right == modalFrame.right && bottom == modalFrame.bottom) return
        modalFrame.measure(
            MeasureSpec.makeMeasureSpec(right - left, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(bottom - top, MeasureSpec.EXACTLY)
        )
        modalFrame.layout(left, top, right, bottom)
    }

    /**
     * Records where the frame landed and, under `auto`, re-applies the insets when that moves, since
     * what the scene is handed is how far the frame reaches into each inset.
     *
     * @param width this view's width.
     * @param height this view's height.
     * @return whether the insets were re-applied.
     */
    private fun trackFrameDistance(width: Int, height: Int): Boolean {
        if (!placement.safeArea.isAuto) return false
        val distance = Insets.of(modalFrame.left, modalFrame.top, width - modalFrame.right, height - modalFrame.bottom)
        if (distance == frameDistance) return false
        frameDistance = distance
        val insets = receivedInsets ?: return false
        ViewCompat.dispatchApplyWindowInsets(this, insets)
        return true
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        measureSpecs = Pair(widthMeasureSpec, heightMeasureSpec)
        environmentFrame.onMeasure(widthMeasureSpec, heightMeasureSpec)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun isOpaque(): Boolean = false

    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean {
        if (child === modalFrame) BoxShadowPainter.drawBehind(canvas, child)
        return super.drawChild(canvas, child, drawingTime)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.action) {
            MotionEvent.ACTION_DOWN ->
                return true
            MotionEvent.ACTION_UP ->
                if (isTouchOutside(event) && clickOutsideListener != null) {
                    clickOutsideListener?.onClick(this)
                    return true
                }
        }
        return super.onTouchEvent(event)
    }

    fun setOnClickOutsideListener(listener: OnClickListener?) {
        clickOutsideListener = listener
    }

    /**
     * Re-clamps the modal frame's minimum height when the IME's bottom inset changes.
     *
     * [applySafeArea] already adds the IME to the bottom padding; this keeps a declared
     * `min_height` from pushing the frame past the area that padding leaves. The clamp is set on
     * the frame's `LayoutParams` so it lands in the current measure pass, not through a
     * `ConstraintSet`, whose `applyTo` doesn't carry the override.
     *
     * @param imeBottom the IME's bottom inset, in pixels.
     */
    internal fun applyKeyboardInset(imeBottom: Int) {
        if (lastAppliedImeBottom == imeBottom) return
        lastAppliedImeBottom = imeBottom

        clampModalFrameMinHeight()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)

        // On API < 28 without ignoreSafeArea, adjustResize shrinks this view when the IME
        // shows, but onApplyWindowInsets is not re-dispatched. Re-clamp here so the modal
        // frame's min height tracks the resized window.
        post {
            if (isPlacementSuperseded) return@post
            // Below API 30 the window is only readable once laid out, after init's constraints.
            if (ResourceUtils.getWindowPixels(context, this) != constrainedWindow) applyConstraints()
            clampModalFrameMinHeight()
        }
    }

    private fun clampModalFrameMinHeight() {
        val lp = modalFrame.layoutParams as? LayoutParams ?: return
        if (height <= 0) return

        // The space available to the modal frame inside the ModalView (after padding
        // and the frame's own margins). When the IME is up, ModalView.paddingBottom
        // already includes the IME height, so this naturally shrinks.
        val availableHeight =
            height - paddingTop - paddingBottom - lp.topMargin - lp.bottomMargin

        val newMinHeight = when {
            availableHeight <= 0 -> initialModalFrameMinHeight
            availableHeight < initialModalFrameMinHeight -> availableHeight
            else -> initialModalFrameMinHeight
        }

        if (lp.matchConstraintMinHeight != newMinHeight) {
            lp.matchConstraintMinHeight = newMinHeight
            modalFrame.layoutParams = lp
        }
    }

    private fun isTouchOutside(event: MotionEvent): Boolean {
        // Get the bounds of the modal
        val r = Rect()
        modalFrame.getHitRect(r)
        // Expand the bounds by the amount of slop needed to be considered an outside touch
        r.inset(-windowTouchSlop, -windowTouchSlop)
        return !r.contains(event.x.toInt(), event.y.toInt())
    }

    override fun onConfigurationChanged(newConfig: Configuration?) {
        super.onConfigurationChanged(newConfig)
        if (isPlacementSuperseded) return
        if (resolvePlacement() !== placement) {
            isPlacementSuperseded = true
            return
        }
        applyConstraints()
        clampModalFrameMinHeight()
        environmentFrame.onConfigurationChanged()
        requestLayout()
    }

    private fun resolvePlacement(): ModalPlacement =
        presentation.getResolvedPlacement(context, model.environmentConditionValues)

    /** Resolves the shade and the frame's shadow colors, against the layout's environment conditions now. */
    private fun applyShadeAndShadow() {
        placement.shadeColor?.let { shadeView.setBackgroundColor(it.resolve(conditionsContext)) }
        BoxShadowPainter.apply(modalFrame, placement.shadow?.boxShadow, placement.border)
    }

    /**
     * Hands the activity a placement the new values select, or resolves the placement's colors
     * again; the scene's own views refresh themselves.
     */
    private fun onEnvironmentConditionsChanged() {
        if (isPlacementSuperseded) return
        if (resolvePlacement() !== placement) {
            isPlacementSuperseded = true
            onPlacementSuperseded?.invoke()
            return
        }
        if (!model.selectsOnEnvironmentConditions) return
        val background = Background(placement.backgroundColor, placement.border)
        LayoutUtils.updateBackground(modalFrame, background, background)
        applyShadeAndShadow()
    }
}

/**
 * The modal view's padding, the edges its frame is kept out of, and the insets it hands its scene.
 *
 * @property padding the view's padding: the region's offset from the window, and the IME at the bottom.
 * @property respected the inset on each respected edge, which the frame never extends into.
 * @property handed the insets dispatched to the scene.
 * @property tracksKeyboard whether the view pads for the IME itself, so its frame's min height must follow it.
 */
internal data class ModalSafeArea(
    val padding: Insets,
    val respected: Insets,
    val handed: WindowInsetsCompat,
    val tracksKeyboard: Boolean
)

/**
 * Returns how a modal pads itself, clamps its frame and what it hands its scene for [windowInsets].
 *
 * The padding is the region `size_relative_to` names, so percentages resolve inside it. Each
 * respected edge keeps the frame out of its inset, and each edge hands down what its mode passes
 * on, less the IME at the bottom so a respecting child doesn't clear the navigation bar inside
 * the keyboard.
 *
 * @param windowInsets the insets the modal view received.
 * @param safeArea the placement's region and modes.
 * @param marginPx the placement's margin on each physical edge, in pixels.
 * @param isRtl whether the modal view lays out right-to-left, which decides the side of start and end.
 * @param fitsDecor whether the decor already keeps the window inside the system bars, below API 28.
 * @param frameDistance the frame's distance from each window edge at its last layout, or null before one.
 * @return the padding, the respected insets, the handed insets, and whether the view tracks the keyboard.
 */
internal fun modalSafeArea(
    windowInsets: WindowInsetsCompat,
    safeArea: PlacementSafeArea,
    marginPx: Insets,
    isRtl: Boolean,
    fitsDecor: Boolean,
    frameDistance: Insets?
): ModalSafeArea {
    // adjustResize shrinks the window for the IME; ModalView follows the size change in onSizeChanged.
    if (fitsDecor) return ModalSafeArea(Insets.NONE, Insets.NONE, WindowInsetsCompat.CONSUMED, tracksKeyboard = false)

    val insets = windowInsets.safeAreaInsets()
    val ime = windowInsets.getInsets(WindowInsetsCompat.Type.ime())
    val region = safeArea.regionOffset(insets)
    val handed = safeArea.handed(insets, marginPx, isRtl, frameDistance)
    return ModalSafeArea(
        padding = Insets.of(region.left, region.top, region.right, maxOf(region.bottom, ime.bottom)),
        respected = safeArea.modes.respectedOf(insets, isRtl),
        handed = windowInsets.withSafeArea(
            Insets.of(handed.left, handed.top, handed.right, maxOf(0, handed.bottom - ime.bottom))
        ),
        tracksKeyboard = true
    )
}
