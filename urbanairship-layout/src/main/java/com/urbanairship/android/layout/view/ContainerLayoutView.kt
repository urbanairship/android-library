/* Copyright Airship and Contributors */
package com.urbanairship.android.layout.view

import android.animation.LayoutTransition
import kotlin.math.max
import kotlin.math.roundToInt
import android.content.Context
import android.graphics.Canvas
import android.util.SparseArray
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.WindowInsets
import android.widget.FrameLayout
import androidx.annotation.VisibleForTesting
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import com.urbanairship.android.layout.environment.ThomasState
import com.urbanairship.android.layout.environment.ViewEnvironment
import com.urbanairship.android.layout.model.Background
import com.urbanairship.android.layout.model.BaseModel
import com.urbanairship.android.layout.model.ContainerLayoutModel
import com.urbanairship.android.layout.model.ContainerLayoutModel.Item
import com.urbanairship.android.layout.model.ItemProperties
import com.urbanairship.android.layout.property.Background as BackgroundLayer
import com.urbanairship.android.layout.property.Margin
import com.urbanairship.android.layout.property.SAFE_AREA_TYPES
import com.urbanairship.android.layout.property.safeAreaInsets
import com.urbanairship.android.layout.property.withSafeArea
import com.urbanairship.android.layout.property.SafeAreaInsets
import com.urbanairship.android.layout.util.ConstraintSetBuilder
import com.urbanairship.android.layout.util.LayoutUtils
import com.urbanairship.android.layout.util.ResourceUtils
import com.urbanairship.android.layout.util.isLayoutRtl
import com.urbanairship.android.layout.property.Size
import com.urbanairship.android.layout.widget.BoxShadowPainter
import com.urbanairship.android.layout.widget.AutoSizeProvider
import com.urbanairship.android.layout.widget.BackgroundsPainter
import com.urbanairship.android.layout.widget.backgroundsBoxHeight
import com.urbanairship.android.layout.widget.backgroundsBoxWidth
import com.urbanairship.android.layout.widget.paintBackgroundsBox
import com.urbanairship.android.layout.widget.drawInsideStroke
import com.urbanairship.android.layout.widget.VideoBackgroundChildren
import com.urbanairship.android.layout.widget.ClippableConstraintLayout
import com.urbanairship.android.layout.widget.borrowedPercentBase
import com.urbanairship.android.layout.widget.establishesLength
import com.urbanairship.android.layout.widget.statesLength
import com.urbanairship.android.layout.widget.ItemWrapper
import com.urbanairship.android.layout.widget.ShadowPassThrough
import com.urbanairship.android.layout.widget.LengthBasisProvider
import com.urbanairship.android.layout.widget.ShrinkableView

internal class ContainerLayoutView(
    context: Context,
    private val model: ContainerLayoutModel,
    private val viewEnvironment: ViewEnvironment,
    private val itemProperties: ItemProperties? = null
) : ClippableConstraintLayout(context), BaseView, ShrinkableView, AutoSizeProvider,
    LengthBasisProvider {

    // frameId -> the item's safe area mode on each edge.
    private val frameSafeAreaModes = SparseArray<SafeAreaInsets.Edges>()
    // frameId -> the respected insets its margin carries, so unchanged insets skip the rebuild.
    private val frameInsetMargins = SparseArray<Insets>()
    // The direction the frames' margins were last built for, once insets have been dispatched.
    private var marginsBuiltRtl: Boolean? = null
    private val constraintBuilder = ConstraintSetBuilder.newBuilder(context)
    private val frameMargins = SparseArray<Margin>()
    // frameId -> the item's declared size, for which axes hug and so may need their margins held.
    private val frameSizes = SparseArray<Size>()
    // frameId -> aspectRatio for height-auto items with a declared width. A percent width is solved
    // with the other percent items; onMeasure derives the height from it here rather than leaving it
    // to the constraint set's dimension ratio, which resolves against the container height instead.
    private val frameHeightRatios = SparseArray<Double>()
    // frameId -> aspectRatio for width-auto items with a declared height. The constraint set's
    // `"W,ratio:1"` wins over `constrainedWidth`, so onMeasure caps a derived width wider than us.
    private val frameWidthRatios = SparseArray<Double>()
    // frameId -> declared size, for the items in either ratio map. The fit overwrites a points
    // length in the frame's params, so each pass restores it from here.
    private val ratioFrameSizes = SparseArray<Size>()
    // frameId -> percent, for items sized as a percent of us on that axis. Only consulted when our
    // own size isn't fixed by our parent; otherwise ConstraintLayout resolves them natively.
    private val framePercentWidths = SparseArray<Float>()
    private val framePercentHeights = SparseArray<Float>()
    // frameId -> the width the percent solve gave it this pass. The ratio pass derives height from
    // this rather than from `measuredWidth`, which is a pass behind it when we resolve after
    // measuring. Not inferable from `lp.width`: MATCH_CONSTRAINT is 0, as is a resolved zero.
    private val resolvedFrameWidths = SparseArray<Int>()
    // Declared size paired with the view it was declared on, for the length-basis walk. Keyed off
    // the item rather than the frame: the frame's params are ours to rewrite during measurement,
    // while the declaration never changes.
    private val itemDeclarations = mutableListOf<Pair<Size, View>>()
    // Frames of the items holding a focusable control, in drawing order, when there's more than one item.
    private val focusRoutedFrames = mutableListOf<ViewGroup>()

    /** Whether arrow keys are routed between overlapping items. */
    @VisibleForTesting
    internal var routesFocus = true

    // Never touched by measure/layout above -- see `BackgroundsPainter`.
    private val backgroundsPainter = BackgroundsPainter(context, viewEnvironment) {
        // postInvalidate(), not invalidate() -- the image loader's onImageLoaded callback
        // is not guaranteed to run on the UI thread, and invalidate() silently no-ops when
        // called off it.
        postInvalidate()
    }

    private val videoBackgrounds = VideoBackgroundChildren(
        layers = model.viewInfo.backgrounds.orEmpty().map { it to null },
        models = model.videoBackgroundModels,
        context = context,
        viewEnvironment = viewEnvironment
    )

    init {
        backgroundsPainter.backgrounds = model.viewInfo.backgrounds
        backgroundsPainter.attachedViewBackgrounds = videoBackgrounds.paintedByView
        clipChildren = true
        // Before the items, so the layer draws below them. Carries no constraints of its own --
        // it's sized and placed against the container's box, not against its siblings.
        videoBackgrounds.addTo(this)
        addItems(model.items, constraintBuilder)
        constraintBuilder.build().applyTo(this)

        layoutTransition = LayoutTransition().apply {
            // Prevent unwanted flickering when switching visibility between two views
            disableTransitionType(LayoutTransition.APPEARING)
        }

        model.listener = object : BaseModel.Listener {
            // An image layer resolves its own `view_overrides` against this; a video layer is
            // its own `MediaModel` and gets the state through that.
            override fun onStateUpdated(state: ThomasState) {
                backgroundsPainter.state = state
            }

            override fun setVisibility(visible: Boolean) {
                this@ContainerLayoutView.isVisible = visible
            }

            override fun setEnabled(enabled: Boolean) {
                this@ContainerLayoutView.isEnabled = enabled
            }

            override fun setBackground(old: Background?, new: Background) {
                LayoutUtils.updateBackground(this@ContainerLayoutView, old, new)
            }
        }
    }

    override fun isShrinkable(): Boolean = true

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        videoBackgrounds.placeInto(
            backgroundsPainter, backgroundsBoxWidth, backgroundsBoxHeight, paddingLeft, paddingTop
        )
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        super.dispatchKeyEvent(event) || (routesFocus && routeContainerFocus(event, focusRoutedFrames))

    override fun dispatchDraw(canvas: Canvas) {
        // Children stop inside the stroke, so a rounded one isn't painted over at the corners.
        drawInsideStroke(canvas) {
            paintBackgroundsBox(canvas) { w, h -> backgroundsPainter.drawLayersBefore(canvas, w, h) }
            super.dispatchDraw(canvas)
        }
    }

    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean {
        BoxShadowPainter.drawBehind(canvas, child)
        val result = super.drawChild(canvas, child, drawingTime)
        // Anything stacked above a layer drawn as a real view has to blend against that view's
        // live pixels, so it goes down here rather than before the children.
        val attachedIndex = videoBackgrounds.indexOf(child)
        if (attachedIndex >= 0) {
            paintBackgroundsBox(canvas) { w, h ->
                backgroundsPainter.drawLayersAfter(canvas, w, h, attachedIndex)
            }
        }
        return result
    }

    private fun addItems(items: List<Item>, constraintBuilder: ConstraintSetBuilder) {
        for (item in items) {
            addItem(constraintBuilder, item)
        }
    }

    private fun addItem(constraintBuilder: ConstraintSetBuilder, item: Item) {
        val itemView = item.model.createView(context, viewEnvironment, ItemProperties(item.info.size, item.info.position))

        val frameId = generateViewId()
        val frame: ViewGroup = ItemFrame(context).apply {
            id = frameId
            addView(itemView, MATCH_PARENT, MATCH_PARENT)
        }

        addView(frame)
        if (model.items.size > 1 && item.info.info.containsFocusableControl) focusRoutedFrames.add(frame)

        val info = item.info
        constraintBuilder
            .position(info.position, frameId)
            .size(info.size, frameId)
            .margin(info.margin, frameId)
        frameSafeAreaModes.put(frameId, info.safeAreaModes)
        frameMargins.put(frameId, info.margin ?: Margin.NONE)
        frameSizes.put(frameId, info.size)
        holdMargins(frameId, Insets.NONE)
        itemDeclarations.add(info.size to itemView)

        // Track items that need the 2-pass height fix (declared width + auto height + ratio). A
        // percent width is still a percentage of us like any other, so it also goes through the
        // percent solve below — only the height is ours to derive.
        val size = info.size
        if (size.aspectRatio != null && size.height.isAuto && !size.width.isAuto) {
            frameHeightRatios.put(frameId, size.aspectRatio)
            ratioFrameSizes.put(frameId, size)
        }
        if (size.aspectRatio != null && size.width.isAuto && !size.height.isAuto) {
            frameWidthRatios.put(frameId, size.aspectRatio)
            ratioFrameSizes.put(frameId, size)
        }
        if (size.width.isPercent) framePercentWidths.put(frameId, size.width.getFloat())
        if (size.height.isPercent) framePercentHeights.put(frameId, size.height.getFloat())
    }

    private var isAutoWidth = false
    private var isAutoHeight = false

    /**
     * A length the item declared is a length, however our parent went about measuring us. `AT_MOST`
     * is a bound we were given, not a sign we size ourselves to our content: a `100%` container
     * measured that way takes the bound, and media below it has a real ceiling to crop into.
     *
     * The spec is the fallback for the root, where no item above us declared anything.
     */
    override fun isAutoSized(horizontal: Boolean): Boolean {
        declaredDimension(horizontal)?.let { return it.isAuto }

        return if (horizontal) isAutoWidth else isAutoHeight
    }

    override fun inheritsLength(horizontal: Boolean): Boolean {
        if (declaredDimension(horizontal)?.type != Size.DimensionType.PERCENT) return false

        // Only while the share is still unresolved. Measured against a parent that has settled, a
        // percentage of it is a length like any other, and what is below us has a real box. Still
        // being measured, it is the question we were asked, passed along.
        return if (horizontal) isAutoWidth else isAutoHeight
    }

    private fun declaredDimension(horizontal: Boolean): Size.Dimension? =
        if (horizontal) itemProperties?.size?.width else itemProperties?.size?.height

    /**
     * Whether any item gives [horizontal] a length of its own, rather than a share of ours.
     *
     * Answered from the declarations, so a stack above us can tell whether we could ever supply the
     * length its percentages need. Auto defers to the content, so the question passes down.
     */
    override fun establishesLength(horizontal: Boolean): Boolean =
        itemDeclarations.any { (size, view) ->
            if (view.visibility == GONE) return@any false

            val dimension = if (horizontal) size.width else size.height
            when {
                dimension.isPercent -> false
                dimension.isAuto -> view.establishesLength(horizontal)
                else -> true
            }
        }

    /**
     * Whether any item states a length on [horizontal]. See [LengthBasisProvider.statesLength].
     *
     * The same declarations as [establishesLength], with the leaf answer inverted.
     */
    override fun statesLength(horizontal: Boolean): Boolean =
        itemDeclarations.any { (size, view) ->
            if (view.visibility == GONE) return@any false

            val dimension = if (horizontal) size.width else size.height
            when {
                dimension.isPercent -> false
                dimension.isAuto -> view.statesLength(horizontal)
                else -> true
            }
        }

    /**
     * Whether any item takes exactly the whole of [horizontal].
     *
     * Separate from [establishesLength], which answers a parent asking whether we could supply the
     * length its percentages need — an item that is a share of us can never be that. This asks a
     * narrower question, about resolving our own items: we overlay rather than stack, so our size
     * on either axis is our largest item, and the whole of the largest is the largest. That settles
     * on the first pass where a fraction would halve away, so an item at the whole is worth
     * resolving against even when nothing else supplies a length.
     */
    private fun hasFullPercentItem(horizontal: Boolean): Boolean =
        itemDeclarations.any { (size, view) ->
            if (view.visibility == GONE) return@any false

            val dimension = if (horizontal) size.width else size.height
            dimension.isPercent && dimension.getFloat() == 1f
        }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val widthMode = MeasureSpec.getMode(widthMeasureSpec)
        val heightMode = MeasureSpec.getMode(heightMeasureSpec)

        resolvedFrameWidths.clear()

        // Recorded before any child is measured, since that's when they ask. A fixed container is
        // a real ceiling and stops the search here; an auto one is only passing slack through.
        isAutoWidth = widthMode != MeasureSpec.EXACTLY
        isAutoHeight = heightMode != MeasureSpec.EXACTLY

        // Fixed by our parent: the base is the spec, known before anything is measured, so resolve
        // straight away in one pass. ConstraintLayout's own percent would size the item's content
        // and lay its margins outside it, which is a different rule from every other path here —
        // percentages cover the space an item occupies, margins included.
        if (widthMode == MeasureSpec.EXACTLY && framePercentWidths.size() > 0) {
            resolvePercentFrames(
                framePercentWidths,
                (MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight).coerceAtLeast(0),
                horizontal = true
            )
        }
        if (heightMode == MeasureSpec.EXACTLY && framePercentHeights.size() > 0) {
            resolvePercentFrames(
                framePercentHeights,
                (MeasureSpec.getSize(heightMeasureSpec) - paddingTop - paddingBottom).coerceAtLeast(0),
                horizontal = false
            )
        }

        // Anything not fixed needs a size worked out first, below.
        val autoWidths = widthMode != MeasureSpec.EXACTLY && framePercentWidths.size() > 0
        val autoHeights = heightMode != MeasureSpec.EXACTLY && framePercentHeights.size() > 0

        // Measured unbounded on an axis means we have no size of our own to resolve against, so we
        // look for a scroll layout above us to borrow a viewport from.
        val borrowedWidth =
            if (autoWidths && widthMode == MeasureSpec.UNSPECIFIED) borrowedPercentBase(horizontal = true) else 0
        val borrowedHeight =
            if (autoHeights && heightMode == MeasureSpec.UNSPECIFIED) borrowedPercentBase(horizontal = false) else 0

        // ...and we can only resolve when one of those two panned out. With neither, percent items
        // keep the content size they measure below, matching iOS, where a percent with no parent
        // size to work from falls back to auto rather than collapsing.
        //
        // A borrowed viewport is a real length and settles the axis on its own. Failing that it
        // takes an item supplying a length to give the axis a size worth taking a percentage of —
        // an `AT_MOST` only says how much room we have, and an `UNSPECIFIED` not even that. Without
        // one the base would be 0 and every item would collapse.
        //
        // An item supplying a length is worth resolving against however we were measured, which is
        // what the stacks already do: `solveMainAxisLength` takes a borrowed viewport first and
        // otherwise solves from its own fixed content, bounded or not. Requiring `AT_MOST` here left
        // a percent item at its own content in any hierarchy that ran out of length basis above us,
        // which a `height: auto` modal is enough to do — its root stack has only a `100%` item to
        // solve from, so it measures this whole subtree unbounded and a `height: 100%` background
        // image stayed at the bitmap's intrinsic size.
        //
        // An item at exactly the whole counts too: it supplies no length, but 100% of our largest
        // item is that item, so resolving against the first pass settles instead of collapsing.
        // Without this, two `100% x 100%` items left each other with nothing to take a share of.
        // Bounded only, matching the stacks, where the no-solution case — percentages summing to
        // the whole or past it — likewise takes the bound only when there is a real one.
        val resolveWidths = autoWidths &&
                (borrowedWidth > 0 ||
                        establishesLength(horizontal = true) ||
                        (widthMode == MeasureSpec.AT_MOST && hasFullPercentItem(horizontal = true)))
        val resolveHeights = autoHeights &&
                (borrowedHeight > 0 ||
                        establishesLength(horizontal = false) ||
                        (heightMode == MeasureSpec.AT_MOST && hasFullPercentItem(horizontal = false)))

        if (frameHeightRatios.size() == 0 && frameWidthRatios.size() == 0 && !autoWidths && !autoHeights) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            return
        }

        restoreRatioFrames()

        // First pass: measure percent items as auto. They can't resolve against a size we don't
        // have yet, and this clears any size left on them by an earlier pass.
        if (autoWidths) {
            forEachFrame(framePercentWidths) { it.width = LayoutParams.WRAP_CONTENT }
        }
        if (autoHeights) {
            forEachFrame(framePercentHeights) { it.height = LayoutParams.WRAP_CONTENT }
        }

        // Ratio items measure at WRAP_CONTENT height so the `"H,ratio:1"` the constraint set left on
        // them can't resolve: with a MATCH_CONSTRAINT dimension ConstraintLayout derives the *width*
        // from the container height, which ignores both the declared percent and our width. The
        // width comes from the percent solve like any other item, and the height from the ratio
        // pass below.
        for (i in 0 until frameHeightRatios.size()) {
            val frame = findViewById<View>(frameHeightRatios.keyAt(i)) ?: continue
            frame.applyParams { it.height = LayoutParams.WRAP_CONTENT }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)

        var needsRemeasure = false

        if (resolveWidths) {
            val base = percentBase(widthMode, borrowedWidth, framePercentWidths, horizontal = true)
            needsRemeasure = resolvePercentFrames(framePercentWidths, base, horizontal = true) ||
                    needsRemeasure
        }
        if (resolveHeights) {
            val base = percentBase(heightMode, borrowedHeight, framePercentHeights, horizontal = false)
            needsRemeasure = resolvePercentFrames(framePercentHeights, base, horizontal = false) ||
                    needsRemeasure
        }

        // Derive each height from its width, then fit the box to us, as `.aspectRatio(.fit)` does.
        for (i in 0 until frameHeightRatios.size()) {
            val frameId = frameHeightRatios.keyAt(i)
            val ratio = frameHeightRatios.valueAt(i)
            val frame = findViewById<View>(frameId) ?: continue

            // The solved width when there was one, otherwise whatever the item measured to without
            // one — the same fallback a percent item with no ratio gets here, so the two agree.
            val naturalW = resolvedFrameWidths.get(frameId, NO_RESOLVED_WIDTH)
                .takeIf { it != NO_RESOLVED_WIDTH } ?: frame.measuredWidth
            val naturalH = (naturalW / ratio).roundToInt()

            frame.applyParams { lp ->
                val (correctW, correctH) =
                    fitRatio(naturalW, naturalH, ratio, lp, widthMeasureSpec, heightMeasureSpec)
                if (lp.width != correctW || lp.height != correctH) {
                    lp.width = correctW
                    lp.height = correctH
                    needsRemeasure = true
                }
            }
        }

        needsRemeasure = fitWidthRatioFrames(widthMeasureSpec, heightMeasureSpec) || needsRemeasure

        if (needsRemeasure) super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    /**
     * Puts each ratio item's params back to its declaration, so an item fitted on an earlier pass
     * can grow again.
     *
     * A width-auto item goes back to the constraint set's ratio, and a points length to its value.
     * Percent lengths are left alone: the percent solve rewrites them every pass.
     */
    private fun restoreRatioFrames() {
        for (i in 0 until ratioFrameSizes.size()) {
            val frame = findViewById<View>(ratioFrameSizes.keyAt(i)) ?: continue
            val size = ratioFrameSizes.valueAt(i)
            frame.applyParams { lp ->
                if (size.width.isAuto) lp.width = ConstraintLayout.LayoutParams.MATCH_CONSTRAINT
                if (size.width.isAbsolute) lp.width = pointsToPx(size.width)
                if (size.height.isAbsolute) lp.height = pointsToPx(size.height)
            }
        }
    }

    private fun pointsToPx(dimension: Size.Dimension): Int =
        ResourceUtils.dpToPx(context, dimension.getInt()).toInt()

    /**
     * Shrinks each width-auto ratio item that overflows us to the largest box of its ratio that
     * fits. An item that already fits keeps the constraint set's ratio untouched.
     *
     * The width is derived from the item's declared or solved height.
     *
     * @param widthMeasureSpec our width spec.
     * @param heightMeasureSpec our height spec.
     * @return true if any item's layout params changed.
     */
    private fun fitWidthRatioFrames(widthMeasureSpec: Int, heightMeasureSpec: Int): Boolean {
        var changed = false
        for (i in 0 until frameWidthRatios.size()) {
            val frame = findViewById<View>(frameWidthRatios.keyAt(i)) ?: continue
            val ratio = frameWidthRatios.valueAt(i)
            frame.applyParams { lp ->
                // The declared or solved height when there is one, otherwise what the item measured to.
                val naturalH = lp.height.takeIf { it > 0 } ?: frame.measuredHeight
                val naturalW = (naturalH * ratio).roundToInt()
                val (fitW, fitH) =
                    fitRatio(naturalW, naturalH, ratio, lp, widthMeasureSpec, heightMeasureSpec)
                if (fitW != naturalW || fitH != naturalH) {
                    lp.width = fitW
                    lp.height = fitH
                    changed = true
                }
            }
        }
        return changed
    }

    /**
     * Returns the largest box of [ratio] that fits inside us, or [width] x [height] when that
     * already fits, matching iOS's `.aspectRatio(.fit)`.
     *
     * Any spec but `UNSPECIFIED` is a bound, `AT_MOST` included: a container sized to its content
     * still can't grow past what its parent offers. The item fits inside our padding and its own
     * margins.
     *
     * @param width the item's unfitted width, in pixels.
     * @param height the item's unfitted height, in pixels.
     * @param ratio width over height.
     * @param lp the item's params, for its margins.
     * @param widthMeasureSpec our width spec.
     * @param heightMeasureSpec our height spec.
     * @return the fitted width and height, in pixels.
     */
    private fun fitRatio(
        width: Int,
        height: Int,
        ratio: Double,
        lp: ConstraintLayout.LayoutParams,
        widthMeasureSpec: Int,
        heightMeasureSpec: Int
    ): Pair<Int, Int> {
        val maxW = ratioBound(
            widthMeasureSpec, paddingLeft + paddingRight + lp.leftMargin + lp.rightMargin
        )
        val maxH = ratioBound(
            heightMeasureSpec, paddingTop + paddingBottom + lp.topMargin + lp.bottomMargin
        )

        var fitW = width
        var fitH = height
        if (maxW != null && fitW > maxW) {
            fitW = maxW
            fitH = (maxW / ratio).roundToInt()
        }
        if (maxH != null && fitH > maxH) {
            fitH = maxH
            fitW = (maxH * ratio).roundToInt()
        }
        return fitW to fitH
    }

    /** Returns the room [spec] leaves after [insets], or null when the spec is unbounded. */
    private fun ratioBound(spec: Int, insets: Int): Int? =
        if (MeasureSpec.getMode(spec) == MeasureSpec.UNSPECIFIED) {
            null
        } else {
            (MeasureSpec.getSize(spec) - insets).coerceAtLeast(0)
        }

    /**
     * The size percent items resolve against on one axis: the viewport borrowed from a scroll
     * layout when we were measured unbounded, or otherwise the box we wrap to.
     *
     * That box is the extent of every item except the ones that are a *fraction* of us. A container
     * sized to its content can't take its size from a fraction of itself — `H = max(H * percent)`
     * has no solution but zero. An item at exactly the whole is not that: it is our largest item
     * whenever it is the largest, and its content is a length like any other. This is where iOS's
     * remeasure loop converges.
     */
    private fun percentBase(
        mode: Int,
        borrowed: Int,
        percents: SparseArray<Float>,
        horizontal: Boolean
    ): Int {
        // A borrowed viewport settles the axis outright. Without one, an unbounded spec carries no
        // size to fall back on, so the content box below is all there is — the same order
        // `solveMainAxisLength` takes it in.
        if (mode == MeasureSpec.UNSPECIFIED && borrowed > 0) return borrowed

        // Our non-percent items, plus any item at exactly the whole. We overlay rather than stack,
        // so our size is our largest item — and an item at the whole *is* that largest item
        // whenever it is the largest. Its first-pass measurement is its own content, a real length
        // like any other, so counting it settles rather than dividing.
        //
        // A fraction still can't decide us: resolving a 60% item against its own content would only
        // shrink it below that content and call the result stable.
        //
        // Counting the whole matters because leaving it out left a `100%` item resolving against
        // whichever non-percent sibling happened to be present, however small — the dismiss button
        // on a modal scene collapsed a full-page pager to 48pt.
        var base = 0
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility == GONE) continue
            // A `backgrounds` layer fills whatever the container resolves to; it never decides it.
            if (videoBackgrounds.contains(child)) continue
            // Absent from `percents` boxes to null: not a percent on this axis, so it counts.
            val percent = percents.get(child.id)
            if (percent != null && percent != 1f) continue
            val lp = child.layoutParams as ConstraintLayout.LayoutParams
            base = max(
                base,
                if (horizontal) {
                    child.measuredWidth + lp.leftMargin + lp.rightMargin
                } else {
                    child.measuredHeight + lp.topMargin + lp.bottomMargin
                }
            )
        }

        return base
    }

    /**
     * Applies [base] to the percent items on one axis, clamping into what's left of the base after
     * each item's own margins — matching iOS, which bounds percent sizes the same way.
     *
     * Returns true if any item's layout params changed.
     */
    private fun resolvePercentFrames(
        percents: SparseArray<Float>,
        base: Int,
        horizontal: Boolean
    ): Boolean {
        var changed = false
        for (i in 0 until percents.size()) {
            val frame = findViewById<View>(percents.keyAt(i)) ?: continue
            frame.applyParams { lp ->
                val margins = if (horizontal) {
                    lp.leftMargin + lp.rightMargin
                } else {
                    lp.topMargin + lp.bottomMargin
                }
                // A percentage covers the space the item occupies, margins included, so they come
                // out of its share — the same rule the linear layout's slot distribution uses.
                val resolved = (minOf((percents.valueAt(i) * base).toInt(), base) - margins)
                    .coerceAtLeast(0)

                if (horizontal) resolvedFrameWidths.put(percents.keyAt(i), resolved)

                if (horizontal && lp.width != resolved) {
                    lp.width = resolved
                    changed = true
                } else if (!horizontal && lp.height != resolved) {
                    lp.height = resolved
                    changed = true
                }
            }
        }
        return changed
    }

    private inline fun forEachFrame(
        frames: SparseArray<Float>,
        block: (ConstraintLayout.LayoutParams) -> Unit
    ) {
        for (i in 0 until frames.size()) {
            val frame = findViewById<View>(frames.keyAt(i)) ?: continue
            frame.applyParams(block)
        }
    }

    /**
     * Applies [block] to the frame's params, and tells the frame if they changed.
     *
     * Every size we solve here is written straight onto the params rather than through
     * `setLayoutParams`, so nothing marks the frame. ConstraintLayout copies params into its solver
     * in `setChildrenConstraints()`, which it only reaches from `updateHierarchy()` when one of its
     * *children* reports `isLayoutRequested` — a dirty flag on the container itself doesn't do it.
     * So on any pass where the children are already clean the solve is silently dropped and the
     * solver reuses the previous pass's dimensions.
     *
     * That is two bugs. A modal shrinking for the IME left its page laid out at the old height,
     * overflowing the top by the difference; and the bounded pass that corrects an unbounded one
     * never landed, so a `height: 100%` item kept whatever the unbounded pass had settled on.
     * ConstraintLayout's own source flags the shape — "window insets change may do that, we receive
     * a second onMeasure before onLayout".
     *
     * [View.forceLayout] rather than [View.requestLayout]: it sets the same flag `isLayoutRequested`
     * reads, without walking a layout request up the tree — not something to start from inside a
     * measure pass. Only on a real change, so a settled hierarchy still measures clean.
     */
    private inline fun View.applyParams(block: (ConstraintLayout.LayoutParams) -> Unit) {
        val lp = layoutParams as ConstraintLayout.LayoutParams
        val width = lp.width
        val height = lp.height
        block(lp)
        if (lp.width != width || lp.height != height) {
            forceLayout()
        }
    }

    /**
     * Hands each item the insets its modes cascade, and adds the ones it respects to its margin.
     *
     * Doesn't call super: `ViewGroup` would dispatch the insets to the item frames a second time,
     * replacing what each one was handed.
     *
     * @param insets the insets the parent dispatched.
     * @return [insets], unchanged.
     */
    override fun dispatchApplyWindowInsets(insets: WindowInsets): WindowInsets {
        // Not through onApplyWindowInsets, whose fitSystemWindows fallback dispatches back here.
        val applied = WindowInsetsCompat.toWindowInsetsCompat(insets, this)
        // Consumed insets still reach the items as zero, clearing margins and nested containers.
        val received = if (applied.isConsumed) Insets.NONE else applied.safeAreaInsets()
        applyInsetsToFrames(if (applied.isConsumed) NO_INSETS else applied, received)
        marginsBuiltRtl = isLayoutRtl
        return insets
    }

    override fun onRtlPropertiesChanged(layoutDirection: Int) {
        super.onRtlPropertiesChanged(layoutDirection)
        // A direction change alone redispatches no insets, so the margins would stay on the old side.
        val builtRtl = marginsBuiltRtl ?: return
        if (builtRtl != (layoutDirection == LAYOUT_DIRECTION_RTL)) ViewCompat.requestApplyInsets(this)
    }

    /**
     * Dispatches to each item frame [received] kept on its `cascade` edges, and sets its margin to
     * its own plus [received] on its respected edges.
     *
     * @param applied the insets this view received, which the item frames' insets are built from.
     * @param received the safe-area insets on each physical edge.
     */
    private fun applyInsetsToFrames(applied: WindowInsetsCompat, received: Insets) {
        val isRtl = layoutDirection == View.LAYOUT_DIRECTION_RTL
        var constraintsChanged = false
        for (i in 0 until childCount) {
            // Only the item frames below -- a `backgrounds` layer has no constraints to inset.
            val child = getChildAt(i).takeUnless(videoBackgrounds::contains) as? ViewGroup
                ?: continue
            val modes = frameSafeAreaModes[child.id] ?: continue

            val handed = applied.withSafeArea(modes.cascadedOf(received, isRtl))
            ViewCompat.dispatchApplyWindowInsets(child, handed)

            val respected = modes.respectedOf(received, isRtl)
            val margined = frameInsetMargins[child.id] ?: Insets.NONE
            // A side inset moves between the start and end margins when the direction flips.
            val sidesFlipped = respected != Insets.NONE && marginsBuiltRtl != isRtl
            if (respected != margined || sidesFlipped) {
                constraintBuilder.margin(frameMargins[child.id], respected, isRtl, child.id)
                holdMargins(child.id, respected)
                frameInsetMargins.put(child.id, respected)
                constraintsChanged = true
            }
        }
        if (constraintsChanged) {
            constraintBuilder.build().applyTo(this)
        }
    }

    /**
     * Caps each `auto` axis of a frame at the room its margins leave, where it has margins on that axis and
     * content that can shrink along it.
     *
     * A plain WRAP_CONTENT ignores its margins, so a scroll taller than the room runs into a respected inset.
     * Content that can't shrink, such as a label, overflows centred instead, as on iOS; capped, it would be
     * clipped from the top. Capping also re-measures the content at exactly its own length, which an auto stack
     * sharing its length among percentage items reads as a stated one, so the cap is left off where it holds
     * nothing.
     *
     * @param frameId the item frame.
     * @param respected the respected insets its margins carry.
     */
    private fun holdMargins(frameId: Int, respected: Insets) {
        val size = frameSizes[frameId] ?: return
        val margin = frameMargins[frameId] ?: Margin.NONE
        val px = { dp: Int -> ResourceUtils.dpToPx(context, dp).toInt() }
        val across = px(margin.start + margin.end) + respected.left + respected.right
        val down = px(margin.top + margin.bottom) + respected.top + respected.bottom
        val content = (findViewById<ViewGroup>(frameId)?.getChildAt(0) as? ShrinkableView)
        val shrinks = { horizontal: Boolean -> content?.isShrinkable(horizontal) == true }
        constraintBuilder.constraints.constrainedWidth(frameId, size.width.isAuto && across > 0 && shrinks(true))
        constraintBuilder.constraints.constrainedHeight(frameId, size.height.isAuto && down > 0 && shrinks(false))
    }

    /** The frame carrying one item's declared size. See [ItemWrapper]. */
    private class ItemFrame(context: Context) : FrameLayout(context), ItemWrapper, ShadowPassThrough {
        override val shadowContent: View? get() = getChildAt(0)
    }

    private companion object {
        /** `SparseArray` default for "the percent solve didn't run for this frame". */
        const val NO_RESOLVED_WIDTH = -1

        /** Insets of zero on every safe-area edge. */
        val NO_INSETS: WindowInsetsCompat = WindowInsetsCompat.Builder()
            .setInsets(SAFE_AREA_TYPES, Insets.NONE)
            .build()
    }
}
