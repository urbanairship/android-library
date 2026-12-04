/* Copyright Airship and Contributors */
package com.urbanairship.android.layout.ui

import android.view.ViewGroup
import com.urbanairship.android.layout.model.Background
import com.urbanairship.android.layout.property.EnvironmentConditionsContext
import com.urbanairship.android.layout.property.NamedColorsContext
import com.urbanairship.android.layout.property.BannerPlacement
import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.transition.TransitionManager
import android.view.KeyEvent
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.view.inputmethod.InputMethodManager
import androidx.annotation.RestrictTo
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.constraintlayout.widget.ConstraintLayout.LayoutParams.MATCH_CONSTRAINT
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import com.urbanairship.android.layout.environment.EnvironmentFrameTracker
import com.urbanairship.android.layout.BannerPresentation
import com.urbanairship.android.layout.environment.ViewEnvironment
import com.urbanairship.android.layout.model.AnyModel
import com.urbanairship.android.layout.property.BannerTransition
import com.urbanairship.android.layout.property.ConstrainedSize
import com.urbanairship.android.layout.property.PlacementSafeArea
import com.urbanairship.android.layout.property.safeAreaInsets
import com.urbanairship.android.layout.property.withSafeArea
import com.urbanairship.android.layout.property.VerticalPosition
import com.urbanairship.android.layout.property.toPhysicalPx
import com.urbanairship.android.layout.util.ConstraintSetBuilder
import com.urbanairship.android.layout.util.LayoutUtils
import com.urbanairship.android.layout.util.ResourceUtils
import com.urbanairship.android.layout.view.dispatchScenePagerKey
import com.urbanairship.android.layout.widget.BoxShadowPainter
import com.urbanairship.android.layout.widget.ConstrainedFrameLayout
import com.urbanairship.android.layout.widget.FocusRing
import kotlin.math.roundToInt

/**
 * Positions and sizes banner content within the bounds of a banner host.
 *
 * Enter/exit animations, swipe to dismiss, and the auto-dismiss timer are handled by the
 * hosting view.
 *
 * @hide
 */
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
public class ThomasBannerView internal constructor(
    context: Context,
    private val model: AnyModel,
    private val presentation: BannerPresentation,
    private val environment: ViewEnvironment
) : ConstraintLayout(context) {

    private var bannerFrame: ConstrainedFrameLayout? = null

    /**
     * The banner's configured transition, defaulting to a slide when the payload omits one.
     */
    private val bannerTransition: BannerTransition
        get() = resolvedPlacement().transition ?: BannerTransition.default()

    /**
     * The edge the banner slides from/to.
     */
    private val bannerPosition: VerticalPosition
        get() = resolvedPlacement().position.vertical

    /**
     * Listener notified when the banner frame's bounds (relative to this view) change. Used by
     * the host to size and position animations and swipe-to-dismiss gestures relative to the
     * banner content.
     */
    public var frameBoundsChangedListener: ((Rect) -> Unit)? = null

    /** Reports this view's bounds as `$environment.frame`: the space the host gives the scene. */
    private val environmentFrame = EnvironmentFrameTracker { frame, isFirst ->
        model.publishEnvironment(this, frame, immediate = isFirst)
    }

    /** What the placement's colors resolve against, so they see the layout's environment conditions and named colors. */
    private val conditionsContext = NamedColorsContext.wrap(
        EnvironmentConditionsContext.wrap(context) { model.environmentConditionValues },
        model.namedColors
    )

    init {
        id = model.viewId
        // The frame's shadow can reach into the inset padding.
        clipToPadding = false
        model.seedEnvironment(this)
        configureBanner()
        EnvironmentConditionsWatcher(this, model) { onEnvironmentConditionsChanged() }
        FocusRing.install(this)
    }

    /** Returns the placement the window and the layout's environment conditions select now. */
    internal fun resolvedPlacement(): BannerPlacement =
        presentation.getResolvedPlacement(context, model.environmentConditionValues)

    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        super.dispatchKeyEvent(event) || dispatchScenePagerKey(event)

    /** The scene, created once and moved into a new frame when the placement changes. */
    private lateinit var contentView: View

    /** The placement the frame was built for. */
    private lateinit var shownPlacement: BannerPlacement

    /** Called whenever the layout's environment conditions or configuration select another placement. */
    internal var onPlacementChanged: ((BannerPlacement) -> Unit)? = null

    /**
     * Moves the scene into a frame for the placement the new values select, or resolves the
     * frame's colors again in place; the scene's own views refresh themselves.
     */
    private fun onEnvironmentConditionsChanged() {
        val resolved = resolvedPlacement()
        if (showPlacement(resolved)) return
        // The same placement has the same size, so only its colors can have changed.
        if (!model.selectsOnEnvironmentConditions) return
        val frame = bannerFrame ?: return
        val background = Background(resolved.backgroundColor, resolved.border)
        LayoutUtils.updateBackground(frame, background, background)
        applyShadow(frame, resolved)
    }

    /**
     * Moves the scene into a new frame for [placement], unless it is the placement already shown.
     *
     * @param placement the placement the current conditions and configuration select.
     * @return whether the frame was replaced.
     */
    private fun showPlacement(placement: BannerPlacement): Boolean {
        if (placement === shownPlacement) return false
        bannerFrame?.let(::removeView)
        buildFrame(placement)
        applySizeConstraints()
        // The pinned edge, and so its inset padding, can move with the placement.
        applyWindowInsets()
        return true
    }

    /** Builds a frame sized, colored and shadowed for [placement], and moves the scene into it. */
    private fun buildFrame(placement: BannerPlacement): ConstrainedFrameLayout {
        val frame = makeFrame(placement.size)
        (contentView.parent as? ViewGroup)?.removeView(contentView)
        frame.addView(contentView)
        addView(frame)
        LayoutUtils.applyBorderAndBackground(frame, null, placement.border, placement.backgroundColor)
        applyShadow(frame, placement)
        shownPlacement = placement
        onPlacementChanged?.invoke(placement)
        return frame
    }

    private fun configureBanner() {
        contentView = model.createView(context, environment, null)
        val frame = buildFrame(resolvedPlacement())

        applySizeConstraints()

        animateIn(frame)
    }

    /** The part of the IME the bottom padding last cleared, in pixels. */
    private var clearedKeyboard = 0

    /** How far above the window's bottom the banner sat when its bottom padding was last set, in pixels. */
    private var clearedAboveWindowBottom = 0

    /**
     * How far the host has moved this view down from where it rests, in pixels; negative is up.
     *
     * A host that slides or drags the banner sets this before it moves it, so a drag doesn't read as
     * a host that ends above the window's bottom. Compose places an `AndroidView` at its translated
     * position, so the view can't tell the two apart from its window location alone; the move's
     * global layout then re-applies the insets.
     */
    internal var hostTranslationY: Float = 0f

    /**
     * Re-applies the insets when a layout changes how much of the IME or the window's bottom the banner covers.
     *
     * A banner attached while the IME is up is padded by the whole IME until its first layout tells
     * it how much it overlaps, and nothing else re-applies the insets then. Below API 30 a host in
     * `adjustPan` also pans its window for the IME without dispatching insets, so
     * [dispatchApplyWindowInsets] never sees the keyboard; [ViewCompat.getRootWindowInsets] does,
     * from the root view's visible insets. A host that ends above the window's bottom, such as one
     * above a bottom navigation bar, is likewise only known once laid out.
     */
    private val bottomEdgeListener = ViewTreeObserver.OnGlobalLayoutListener {
        val placement = shownPlacement
        // Under `auto` the frame is handed how far it reaches into each inset, so a move re-applies.
        if (placement.safeArea.isAuto && frameWindowDistance() != handedForDistance) {
            applyWindowInsets()
            return@OnGlobalLayoutListener
        }
        if (!PlacementSafeArea.reachedEdges(placement.size, placement.position.asPosition()).bottom) {
            return@OnGlobalLayoutListener
        }
        val ime = ViewCompat.getRootWindowInsets(this)?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: 0
        if (keyboardOverlap(ime) == clearedKeyboard && aboveWindowBottom() == clearedAboveWindowBottom) {
            return@OnGlobalLayoutListener
        }
        applyWindowInsets()
    }

    /**
     * Returns how much of an IME [imeBottom] pixels tall, counted from the window's bottom, this view overlaps.
     *
     * A host that resizes for the IME (`adjustResize` without edge-to-edge) already ends above it:
     * below API 30 androidx still reports the whole IME there, so clearing it all would float the
     * banner a keyboard's height above the keyboard.
     *
     * @param imeBottom the IME's bottom inset from the root window insets.
     * @return the pixels of [imeBottom] below this view's bottom, or all of it before the first layout.
     */
    private fun keyboardOverlap(imeBottom: Int): Int {
        if (imeBottom == 0 || !isLaidOut) return imeBottom
        return maxOf(0, imeBottom - aboveWindowBottom())
    }

    /**
     * Returns how far this view's bottom sits above the window's bottom where it rests, or 0 before the first layout.
     *
     * Clamped at 0 for a host that reaches past the window's bottom.
     *
     * @return the gap in pixels.
     */
    private fun aboveWindowBottom(): Int {
        if (!isLaidOut) return 0
        val location = IntArray(2)
        getLocationInWindow(location)
        val restingTop = location[1] - hostTranslationY.roundToInt()
        return maxOf(0, rootView.height - (restingTop + height))
    }

    /** The frame's distance from each window edge when its insets were last applied, or null before its first layout. */
    private var handedForDistance: Insets? = null

    /**
     * Returns the frame's distance from each window edge where the banner rests: this view against
     * the window edge its placement is anchored to, or centred on an axis it isn't anchored on.
     *
     * Worked out from layout sizes rather than the view's window location, which follows a host's
     * slide or drag of an ancestor.
     *
     * @return the distance in pixels, or null before the frame is laid out.
     */
    private fun frameWindowDistance(): Insets? {
        val frame = bannerFrame?.takeIf { it.isLaidOut } ?: return null
        val windowWidth = rootView.width
        val windowHeight = rootView.height
        val viewTop = when (shownPlacement.position.vertical) {
            VerticalPosition.TOP -> 0
            VerticalPosition.BOTTOM -> windowHeight - clearedAboveWindowBottom - height
            VerticalPosition.CENTER -> (windowHeight - height) / 2
        }
        val viewLeft = (windowWidth - width) / 2
        return Insets.of(
            viewLeft + frame.left,
            viewTop + frame.top,
            windowWidth - viewLeft - frame.right,
            windowHeight - viewTop - frame.bottom
        )
    }

    /**
     * Applies window insets to the banner and hands its frame what the placement passes on.
     *
     * The frame receives insets only from [applyWindowInsets]; letting `ViewGroup` forward them too
     * would hand it every inset whatever its edge's mode.
     *
     * @param insets the insets the host dispatched to the banner, used only as the signal to re-apply.
     * @return [insets] unconsumed, so the host's other views still receive them.
     */
    override fun dispatchApplyWindowInsets(insets: WindowInsets): WindowInsets {
        applyWindowInsets()
        return insets
    }

    /**
     * Pads the banner off the edges it keeps clear and dispatches to its frame what each edge hands down.
     *
     * Only the edges the banner reaches are kept clear: the edge it is anchored to, and both sides
     * of an axis it fills. A full-width bottom banner keeps clear of the bottom, left and right; an
     * `80%`-wide one centred at the bottom keeps clear of the bottom only. A respected, reached edge
     * keeps the frame `max(inset, margin)` from the window edge; in the safe-area region the margin
     * is added to the inset instead. A negative margin never pulls the frame into a respected inset.
     *
     * Both the padding and what the frame is handed come from [ViewCompat.getRootWindowInsets], so
     * neither depends on what the host or its earlier siblings consumed. A banner that reaches the
     * bottom also clears the part of the IME it overlaps whatever that edge's mode, and hands its
     * frame the bottom inset less that part, so content above the keyboard doesn't also clear the
     * navigation bar.
     */
    private fun applyWindowInsets() {
        val insets = ViewCompat.getRootWindowInsets(this) ?: return

        // The placement the frame was built for, so the padding and the frame's margins always agree.
        val placement = shownPlacement
        val safeArea = placement.safeArea
        val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
        val isRtl = layoutDirection == View.LAYOUT_DIRECTION_RTL
        val reached = PlacementSafeArea.reachedEdges(placement.size, placement.position.asPosition())
        // A host that ends above the window's bottom already clears that much of the bottom inset.
        clearedAboveWindowBottom = if (reached.bottom) aboveWindowBottom() else 0
        val bars = insets.safeAreaInsets().let {
            Insets.of(it.left, it.top, it.right, maxOf(0, it.bottom - clearedAboveWindowBottom))
        }
        val respected = safeArea.modes.respectedOf(bars, isRtl)
        val region = safeArea.regionOffset(bars)
        val margin = placement.margin.toPhysicalPx(context, isRtl)
        // The frame's margin counts toward a respected inset, but sits on top of the region's offset.
        fun clear(isReached: Boolean, respectedInset: Int, marginPx: Int, regionInset: Int) =
            if (isReached) maxOf(respectedInset - marginPx, regionInset, 0) else 0
        // The IME counts from the window's bottom, so it covers the navigation bar too.
        val keyboard = if (reached.bottom) keyboardOverlap(ime.bottom) else 0
        clearedKeyboard = keyboard
        updatePadding(
            left = clear(if (isRtl) reached.end else reached.start, respected.left, margin.left, region.left),
            top = clear(reached.top, respected.top, margin.top, region.top),
            right = clear(if (isRtl) reached.start else reached.end, respected.right, margin.right, region.right),
            bottom = maxOf(clear(reached.bottom, respected.bottom, margin.bottom, region.bottom), keyboard)
        )

        val distance = frameWindowDistance()
        handedForDistance = distance
        // `bars` already leaves out the part of the bottom inset below the host.
        val fromBars = distance?.let { Insets.of(it.left, it.top, it.right, it.bottom - clearedAboveWindowBottom) }
        val handed = safeArea.handed(bars, margin, isRtl, fromBars)
        val handedInsets = insets.withSafeArea(
            Insets.of(handed.left, handed.top, handed.right, maxOf(0, handed.bottom - keyboard))
        )
        bannerFrame?.let { ViewCompat.dispatchApplyWindowInsets(it, handedInsets) }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // Apply immediately from the root insets so the first frame is correct even if no dispatch
        // is pending, then request a pass for later changes (rotation, IME).
        applyWindowInsets()
        ViewCompat.requestApplyInsets(this)
        viewTreeObserver.addOnGlobalLayoutListener(bottomEdgeListener)
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnGlobalLayoutListener(bottomEdgeListener)
        hideKeyboardLeftWithoutAnEditor()
        super.onDetachedFromWindow()
    }

    /**
     * Hides the IME unless a text editor outside the banner still holds focus.
     *
     * Removing the banner clears the focus of any input inside it, but the IME it raised stays up
     * over the host with nothing to type into. An editor in the host that kept focus owns the IME,
     * so it is left alone.
     */
    private fun hideKeyboardLeftWithoutAnEditor() {
        if (rootView.findFocus()?.onCheckIsTextEditor() == true) return
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager ?: return
        imm.hideSoftInputFromWindow(windowToken, 0)
    }

    /** Runs the enter transition on the [frame] via the [TransitionFactory]. */
    private fun animateIn(frame: View) {
        frame.visibility = INVISIBLE
        post {
            val transition = TransitionFactory.bannerTransition(bannerTransition.enter, frame, bannerPosition)
            TransitionManager.beginDelayedTransition(this, transition)
            frame.visibility = VISIBLE
        }
    }

    private fun makeFrame(size: ConstrainedSize) =
        ConstrainedFrameLayout(conditionsContext, size).apply {
            id = generateViewId()
            layoutParams = LayoutParams(MATCH_CONSTRAINT, MATCH_CONSTRAINT)
            addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
                if (left != oldLeft || top != oldTop || right != oldRight || bottom != oldBottom) {
                    frameBoundsChangedListener?.invoke(Rect(left, top, right, bottom))
                }
            }
        }.also {
            BoxShadowPainter.followAnimations(it)
            bannerFrame = it
        }

    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean {
        if (child === bannerFrame) BoxShadowPainter.drawBehind(canvas, child)
        return super.drawChild(canvas, child, drawingTime)
    }

    /** Draws [placement]'s box shadow around [view], or removes the one an earlier placement drew. */
    private fun applyShadow(view: View, placement: BannerPlacement) {
        BoxShadowPainter.apply(view, placement.shadow?.boxShadow, placement.border)
    }

    /** Window bounds the size constraints were last applied for (loop/churn guard). */
    private var lastWindowWidth = 0
    private var lastWindowHeight = 0

    /**
     * Builds and applies the frame's size/position constraints, fitting any overflowing
     * `aspect_ratio` within the window (see [ConstraintSetBuilder.aspectRatioWithinBounds]).
     *
     * Re-resolves the placement because orientation may select a different one. Called from
     * [configureBanner] and [refitToConfiguration] — the latter matters when the host activity
     * handles its own `configChanges` (no recreate), so the banner view persists and `init` never
     * re-runs; without re-applying here a portrait-fitted px box would stay stale in landscape.
     */
    private fun applySizeConstraints() {
        val frame = bannerFrame ?: return
        val placement = resolvedPlacement()
        val viewId = frame.id
        val size = placement.size
        val margin = placement.margin

        val relativeToWindow = placement.safeArea.isWindow

        // Percent base: the region `size_relative_to` names. A 100% size spans the parent less
        // its padding instead, see ConstraintSetBuilder.width.
        val window = ResourceUtils.getWindowPixels(context, this)
        val windowWidthPx = window.width(relativeToWindow)
        val windowHeightPx = window.height(relativeToWindow)

        // Overflow bound / fitted-size target: window minus the frame's outer margins.
        val horizontalMargin = (margin?.start ?: 0) + (margin?.end ?: 0)
        val verticalMargin = (margin?.top ?: 0) + (margin?.bottom ?: 0)
        val horizontalMarginPx = ResourceUtils.dpToPx(context, horizontalMargin).toInt()
        val verticalMarginPx = ResourceUtils.dpToPx(context, verticalMargin).toInt()

        val availableWidthPx = (windowWidthPx - horizontalMarginPx).coerceAtLeast(0)
        val availableHeightPx = (windowHeightPx - verticalMarginPx).coerceAtLeast(0)

        lastWindowWidth = windowWidthPx
        lastWindowHeight = windowHeightPx

        ConstraintSetBuilder.newBuilder(context, this)
            .position(placement.position.asPosition(), viewId)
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
            .margin(margin, viewId)
            .build()
            .applyTo(this)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        environmentFrame.onMeasure(widthMeasureSpec, heightMeasureSpec)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        environmentFrame.onLayout(right - left, bottom - top)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        // Below API 30 the window is only readable once laid out, after init's constraints.
        post { refitToConfiguration() }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration?) {
        super.onConfigurationChanged(newConfig)
        environmentFrame.onConfigurationChanged()
        requestLayout()
        refitToConfiguration()
    }

    /**
     * Moves the scene into the placement the configuration selects, or re-applies the size
     * constraints if the window differs from the one they were built for.
     */
    private fun refitToConfiguration() {
        val placement = resolvedPlacement()
        if (showPlacement(placement)) return
        val relativeToWindow = placement.safeArea.isWindow
        val window = ResourceUtils.getWindowPixels(context, this)
        if (window.width(relativeToWindow) != lastWindowWidth || window.height(relativeToWindow) != lastWindowHeight) {
            applySizeConstraints()
        }
    }
}

/**
 * Tells a banner view how far its host has moved it down from where it rests; negative is up.
 *
 * Call it whenever a slide or drag changes the vertical translation, so the banner measures its
 * insets where it rests rather than where the drag has put it. Does nothing for other views.
 *
 * @param translationY the host's vertical translation of the banner, in pixels.
 */
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
public fun View.setBannerHostTranslationY(translationY: Float) {
    (this as? ThomasBannerView)?.hostTranslationY = translationY
}
