/* Copyright Airship and Contributors */
package com.urbanairship.android.layout.widget

import android.content.Context
import android.graphics.Rect
import android.util.DisplayMetrics
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.ViewGroup
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.LinearSmoothScroller
import androidx.recyclerview.widget.OrientationHelper
import androidx.recyclerview.widget.PagerSnapHelper
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.RecyclerViewAccessibilityDelegate
import com.urbanairship.UALog
import com.urbanairship.android.layout.environment.ViewEnvironment
import com.urbanairship.android.layout.info.AccessibilityAction
import com.urbanairship.android.layout.model.AnyModel
import com.urbanairship.android.layout.model.BaseModel
import com.urbanairship.android.layout.model.PagerModel
import com.urbanairship.android.layout.view.PagerView
import kotlin.math.abs

internal class PagerRecyclerView(
    context: Context,
    private val model: PagerModel,
    private val viewEnvironment: ViewEnvironment
) : RecyclerView(context) {

    private lateinit var adapter: PagerAdapter
    private var layoutManager: LinearLayoutManager? = null
    private lateinit var snapHelper: PagerSnapHelper

    private var isInternalScroll = false
    private var isSettling = false
    private var hadFocusDuringScroll = false
    private var isHoldingFocus = false
    private var missedFocusRequest = false

    private var listener: PagerView.OnScrollListener? = null

    private var onPageActionPerformed: (AccessibilityAction) -> Unit = {}
    private val pageAccessibilityActions = PageAccessibilityActions { onPageActionPerformed(it) }
    private var actionsByPage: Map<AnyModel, List<AccessibilityAction>> = emptyMap()
    private var isApplyingPageActions = false
    private val pagesToReapply = mutableSetOf<View>()
    private val reapplyPages = Runnable {
        if (scrollState != SCROLL_STATE_IDLE) return@Runnable
        val pages = pagesToReapply.toList()
        pagesToReapply.clear()
        pages.filter { it.parent === this }.forEach(::applyPageAccessibilityActions)
    }

    private val accessibilityManager =
        context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
    private val accessibilityStateListener =
        AccessibilityManager.AccessibilityStateChangeListener { enabled ->
            if (enabled) applyPageAccessibilityActions()
        }

    /**
     * Adds each page's actions to the views in that page that a screen reader stops on.
     *
     * Every attached page gets its own actions, not only the one showing, so a page's actions
     * are in place before it slides into view. Pages are walked only while an accessibility
     * service is on, and again only when one attaches or its content reports an accessibility
     * change, never on layout alone.
     *
     * @param actionsByPage each page's model mapped to its actions.
     * @param onActionPerformed called with the action a screen reader runs.
     */
    fun setPageAccessibilityActions(
        actionsByPage: Map<AnyModel, List<AccessibilityAction>>,
        onActionPerformed: (AccessibilityAction) -> Unit
    ) {
        this.actionsByPage = actionsByPage
        onPageActionPerformed = onActionPerformed
        applyPageAccessibilityActions()
        applyEnclosingPagersAccessibilityActions()
    }

    // Pages are attached mid-scroll, which runs no layout pass.
    override fun onChildAttachedToWindow(child: View) {
        super.onChildAttachedToWindow(child)
        applyPageAccessibilityActions(child)
        applyEnclosingPagersAccessibilityActions()
    }

    // Text, visibility, clickability and added views in a page report here, so a view that
    // becomes a stop gets the actions.
    override fun notifySubtreeAccessibilityStateChanged(child: View, source: View, changeType: Int) {
        super.notifySubtreeAccessibilityStateChanged(child, source, changeType)
        reapplyPageLater(child)
    }

    // A live region sends its text changes as an event and skips the subtree notification above.
    // Other content changes arrive here on every progress tick and after any motion, so they're ignored.
    override fun onRequestSendAccessibilityEvent(child: View, event: AccessibilityEvent): Boolean {
        val textChanges = AccessibilityEvent.CONTENT_CHANGE_TYPE_TEXT or
            AccessibilityEvent.CONTENT_CHANGE_TYPE_CONTENT_DESCRIPTION
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
            event.contentChangeTypes and textChanges != 0
        ) {
            reapplyPageLater(child)
        }
        return super.onRequestSendAccessibilityEvent(child, event)
    }

    // Changes report in bursts, often during a page's own updates, so they're handled once, after.
    // A scroll reports every page it moves, so those wait until it settles.
    private fun reapplyPageLater(page: View) {
        if (isApplyingPageActions || actionsByPage.isEmpty()) return
        val isFirst = pagesToReapply.isEmpty()
        pagesToReapply.add(page)
        if (isFirst && scrollState == SCROLL_STATE_IDLE) post(reapplyPages)
    }

    override fun onScrollStateChanged(state: Int) {
        super.onScrollStateChanged(state)
        if (state == SCROLL_STATE_IDLE && pagesToReapply.isNotEmpty()) {
            removeCallbacks(reapplyPages)
            post(reapplyPages)
        }
    }

    private fun applyPageAccessibilityActions() {
        for (index in 0 until childCount) {
            getChildAt(index)?.let(::applyPageAccessibilityActions)
        }
    }

    private fun applyPageAccessibilityActions(page: View) {
        if (actionsByPage.isEmpty() || accessibilityManager?.isEnabled != true) return
        val position = getChildAdapterPosition(page).takeIf { it != NO_POSITION } ?: return
        // Looked up by model, as positions shift when branching changes the page list.
        val actions = actionsByPage[adapter.getItemAtPosition(position)] ?: return
        // Adding an action reports an accessibility change, which would schedule this page again.
        isApplyingPageActions = true
        try {
            pageAccessibilityActions.applyTo(page, actions)
        } finally {
            isApplyingPageActions = false
        }
    }

    // A nested pager's new page may not report up to the enclosing pagers, so the page holding
    // this pager in each of them is applied from here.
    private fun applyEnclosingPagersAccessibilityActions() {
        var page: View = this
        var ancestor = parent
        while (ancestor is View) {
            (ancestor as? PagerRecyclerView)?.applyPageAccessibilityActions(page)
            page = ancestor
            ancestor = ancestor.parent
        }
    }

    /**
     * Each page's own height from the last time it was measured. Keyed by page, so a branch that
     * reroutes the pager keeps the heights of pages still on it: page 0 is often off screen, and
     * nothing would measure it again.
     */
    private val pageHeights = mutableMapOf<BaseModel<*, *, *>, Int>()

    /** The height last measured for the page at [position], if it has been measured. */
    private fun pageHeightAt(position: Int): Int? =
        if (position in 0 until adapter.itemCount) pageHeights[adapter.getItemAtPosition(position)] else null

    /**
     * The page an auto-height pager is sized for: the one being paged to, from the moment the
     * page change starts, so the pager resizes alongside the slide rather than after it settles.
     */
    private var sizedFor = 0

    /** Sizes the pager for [position] if it isn't already, re-measuring when it hugs its pages. */
    private fun sizeFor(position: Int) {
        if (position == NO_POSITION || position == sizedFor) return
        sizedFor = position
        // Posted: a scroll callback can arrive mid-layout, where a request would be dropped.
        if (adapter.hugsPages) post { requestLayout() }
    }

    fun refresh() {
        if (adapter.setItems(model.pages)) {
            pageHeights.keys.retainAll(model.pages.toSet())
            requestLayout()
        }
    }

    fun configure() {
        isHorizontalScrollBarEnabled = false

        snapHelper = SnapHelper()
        snapHelper.attachToRecyclerView(this)

        layoutManager = if (model.isSinglePage || model.viewInfo.isSwipeDisabled) {
            SwipeDisabledLinearLayoutManager(context, LinearLayoutManager.HORIZONTAL) { isInternalScroll }
        } else {
            ThomasLinearLayoutManager(context, LinearLayoutManager.HORIZONTAL) { isInternalScroll }
        }

        setLayoutManager(layoutManager)

        setAccessibilityDelegateCompat(object : RecyclerViewAccessibilityDelegate(this) {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfoCompat) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.isFocusable = false
                info.removeAction(AccessibilityActionCompat.ACTION_FOCUS)
            }
        })

        addOnScrollListener(recyclerScrollListener)

        adapter = PagerAdapter(model, viewEnvironment)
        adapter.setStateRestorationPolicy(Adapter.StateRestorationPolicy.PREVENT_WHEN_EMPTY)
        adapter.setItems(model.pages)
        setAdapter(adapter)

        // Pass along any calls to apply insets to the view.
        ViewCompat.setOnApplyWindowInsetsListener(this) { _: View, insets: WindowInsetsCompat ->
            for (index in 0..<childCount) {
                ViewCompat.dispatchApplyWindowInsets(getChildAt(index), insets)
            }
            insets
        }

        // This is fixing an eventual measuring issue (depending on the pager size) in the recycler view in RTL
        // It also fixes scroll on restored views
        scrollToPosition(0)
    }

    fun getDisplayedItemPosition(): Int {
        return snapHelper
            .findSnapView(layoutManager)
            ?.let(::getChildAdapterPosition)
            ?: NO_POSITION
    }

    fun getDisplayedPageView(): View? = layoutManager?.let { snapHelper.findSnapView(it) }

    fun scrollTo(position: Int, animate: Boolean = true) {
        val displayed = getDisplayedItemPosition()
        UALog.v { "ThomasPager RecyclerView scrollTo($position) displayed=$displayed isInternalScroll=$isInternalScroll animate=$animate" }
        if (position == displayed) {
            return
        }

        // Flag programmatic scrolls to suppress swipe reporting and block
        // touch events until SCROLL_STATE_IDLE. Only set when we can verify
        // the displayed position — during layout (NO_POSITION) the scroll
        // may be a no-op that never idles, which would leave the flag stuck.
        if (displayed != NO_POSITION) {
            isInternalScroll = true
        }

        hadFocusDuringScroll = hadFocusDuringScroll || hasFocus()
        if (displayed != NO_POSITION) holdFocusDuringScroll()

        sizeFor(position)
        if (animate) {
            smoothScrollToPosition(position)
        } else {
            scrollToPosition(position)
            // scrollToPosition doesn't trigger onScrollStateChanged, so post
            // a synthetic idle to clear isInternalScroll and report position.
            post { recyclerScrollListener.onScrollStateChanged(this, SCROLL_STATE_IDLE) }
        }
    }

    fun setPagerScrollListener(listener: PagerView.OnScrollListener?) {
        this.listener = listener
    }

    /** The last page a drag/settle came to rest on. */
    private var previousPosition = 0

    /**
     * The track's own absolute position, from page 0 -- not a per-page figure that re-zeroes on
     * each page.
     *
     * A `parallax` background is meant to have drifted once you're on a later page, and to stay
     * drifted while you sit there: that permanent translate *is* the effect. Reporting each page's
     * own relative offset instead cancels it out, so the background wobbles during a drag and
     * lands back exactly where it started, with no net movement across the pager at all. iOS
     * (`Pager.pagerContentOffset`, `-(width * pageIndex) + drag`) and web
     * (`--parallax-x-offset`, `currentIndex * -100%`) are both absolute for this reason.
     */
    private fun contentOffset(): Float {
        if (width == 0) return 0f

        // The lowest-numbered page still on screen, and how far it has been pushed out of the
        // viewport: whole pages from its index, the fraction of a page from its own edge.
        //
        // Read from the pages rather than from `computeHorizontalScrollOffset`, which
        // `RecyclerView` answers `0` for whenever its `LayoutManager` reports it cannot scroll
        // -- which is exactly what a `disable_swipe` pager's does, leaving a layer pinned at
        // rest however many pages the buttons had stepped through.
        var position = NO_POSITION
        var page: View? = null
        for (index in 0 until childCount) {
            val child = getChildAt(index) ?: continue
            val childPosition = getChildAdapterPosition(child)
            if (childPosition != NO_POSITION && (position == NO_POSITION || childPosition < position)) {
                position = childPosition
                page = child
            }
        }
        val firstPage = page ?: return 0f

        // A page slides the way its own direction advances, so the sign of the fraction follows
        // the layout direction; the index never does. What a layer follows is how far the pager
        // has come from its first page, which is the same journey whichever way the pages run --
        // iOS derives it from the page index (`-(width * pageIndex)`) for the same reason.
        val pushedOut = if (layoutDirection == LAYOUT_DIRECTION_RTL) firstPage.left else -firstPage.left
        return (position * width + pushedOut).toFloat()
    }

    /**
     * Sizes a pager with no height of its own as iOS does: as tall as the taller of its first page
     * and the page showing, with a shorter page centred.
     *
     * A wrap-content `RecyclerView` takes its height from whatever pages its first layout placed
     * and never measures again on a page turn, so on its own it stays at the first page's height
     * and clips a taller one. Pages of 60, 300, 30 and 200 come out 60, 300, 60 and 200.
     */
    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val hugs = MeasureSpec.getMode(heightSpec) != MeasureSpec.EXACTLY
        if (::adapter.isInitialized && adapter.hugsPages != hugs) {
            adapter.hugsPages = hugs
            for (index in 0 until childCount) {
                (getChildAt(index) as? ViewGroup)?.let(adapter::placePage)
            }
        }

        super.onMeasure(widthSpec, heightSpec)
        if (!hugs) return

        measurePages(heightSpec)
        // At rest the page showing is the one sized for; mid-change, the one being paged to.
        if (scrollState == SCROLL_STATE_IDLE && !isInternalScroll) {
            getDisplayedItemPosition().takeIf { it != NO_POSITION }?.let { sizedFor = it }
        }
        val tallest = maxOf(pageHeightAt(0) ?: 0, pageHeightAt(sizedFor) ?: 0)
        if (tallest == 0) return
        setMeasuredDimension(measuredWidth, resolveSize(tallest + paddingTop + paddingBottom, heightSpec))
    }

    /**
     * Measures each laid-out page at its own height, within what the pager may take.
     *
     * Asked directly rather than read back: `RecyclerView` keeps a page's last measurement while
     * it still fits the spec, and a page laid out in a shorter row would never grow past it.
     */
    private fun measurePages(heightSpec: Int) {
        val limit = MeasureSpec.getSize(heightSpec)
        val isLimited = MeasureSpec.getMode(heightSpec) != MeasureSpec.UNSPECIFIED
        val pageHeightSpec = when {
            isLimited -> MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST)
            else -> MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        }
        for (index in 0 until childCount) {
            val holder = getChildAt(index) as? ViewGroup ?: continue
            val position = getChildAdapterPosition(holder)
            val page = holder.getChildAt(0) ?: continue
            if (position == NO_POSITION || position >= adapter.itemCount) continue
            val item = adapter.getItemAtPosition(position)
            page.measure(MeasureSpec.makeMeasureSpec(measuredWidth, MeasureSpec.EXACTLY), pageHeightSpec)
            val measured = page.measuredHeight
            // A parent's second pass can offer less room than its first; a page cut to that room
            // keeps the taller height it measured before.
            pageHeights[item] = if (isLimited && measured >= limit) {
                maxOf(measured, pageHeights[item] ?: 0)
            } else {
                measured
            }
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        // A parallax background reads this before the first scroll, not just after: a pager
        // sitting on page one, never swiped, still has a resting offset to be placed against.
        listener?.onContentOffsetChanged(contentOffset())
        focusPageAfterMissedRequest()
    }

    private val recyclerScrollListener: OnScrollListener = object : OnScrollListener() {

        override fun onScrolled(v: RecyclerView, dx: Int, dy: Int) {
            // Read straight off the live scroll on every frame, drag and settle alike -- the same
            // reason iOS hands its modern track a `nil` animation and web writes
            // `--parallax-x-offset` directly: this already *is* the real position, so replaying it
            // through a second animation of our own could only lag behind whatever curve the
            // RecyclerView's own snap actually used.
            listener?.onContentOffsetChanged(contentOffset())
            // A swipe is sized for the page nearest the centre as it passes; Next and Back
            // already sized for their target in `scrollTo`.
            if (!isInternalScroll) sizeFor(getDisplayedItemPosition())
            // The page sized for may only attach once the slide brings it in, unmeasured.
            if (adapter.hugsPages && pageHeightAt(sizedFor) == null &&
                findViewHolderForAdapterPosition(sizedFor) != null
            ) {
                post { requestLayout() }
            }
        }

        override fun onScrollStateChanged(v: RecyclerView, state: Int) {
            val stateName = when (state) {
                SCROLL_STATE_IDLE -> "IDLE"
                SCROLL_STATE_DRAGGING -> "DRAGGING"
                SCROLL_STATE_SETTLING -> "SETTLING"
                else -> "UNKNOWN($state)"
            }
            UALog.v { "ThomasPager RecyclerView onScrollStateChanged=$stateName isInternalScroll=$isInternalScroll" }

            listener?.onScrollStateChanged(state != SCROLL_STATE_IDLE)

            if (state != SCROLL_STATE_IDLE) {
                hadFocusDuringScroll = hadFocusDuringScroll || hasFocus()
            }

            // Re-stated on settle, in case the snap was instant enough that onScrolled never ran
            // for its final frame -- a page's resting offset is a real position like any other,
            // not a return to zero.
            if (state == SCROLL_STATE_IDLE) {
                listener?.onContentOffsetChanged(contentOffset())
            }

            // Block new user swipes while the snap animation is playing so that
            // rapid swipes can't accumulate multiple page jumps before IDLE.
            isSettling = state == SCROLL_STATE_SETTLING && !isInternalScroll

            // Only report page position changes once the scroll has fully settled.
            // During DRAGGING/SETTLING, findSnapView can momentarily return an
            // adjacent page (e.g. during edge overscroll snap-back), which would
            // cause a false page change and a visible "bounce."
            if (state == SCROLL_STATE_IDLE) {
                val position: Int = getDisplayedItemPosition()
                UALog.v { "ThomasPager RecyclerView IDLE position=$position previousPosition=$previousPosition isInternalScroll=$isInternalScroll" }
                // Also when a page change snapped back short of the page it was sized for.
                sizeFor(position)
                if (position != NO_POSITION && position != previousPosition) {
                    listener?.onScrollTo(position, isInternalScroll)
                    previousPosition = position
                    // Settled: whatever the slide measured, measure the resting page once more.
                    if (adapter.hugsPages) requestLayout()
                } else if (position != NO_POSITION && isInternalScroll) {
                    // Scroll ended at the same position — the programmatic scroll
                    // was interrupted/snapped back. Notify so state can be corrected.
                    listener?.onScrollTo(position, isInternalScroll)
                }
                isInternalScroll = false
                isSettling = false
                releaseFocusHold()

                // A modal can page with nothing focused, and then a page's first control should
                // take focus as soon as one appears.
                val modalHasNoFocus = viewEnvironment.receivesKeysWithoutFocus && rootView.findFocus() == null
                if (hadFocusDuringScroll || modalHasNoFocus) {
                    hadFocusDuringScroll = false
                    moveFocusIntoPage(position)
                }
            }
        }
    }

    /**
     * Moves key focus into the page at [position] if it's on this view or in an off-screen page;
     * leaves focus already in the page, or outside the pager, alone.
     */
    private fun moveFocusIntoPage(position: Int) {
        if (isInTouchMode || position == NO_POSITION) return
        val page = layoutManager?.findViewByPosition(position) ?: return
        val focused = rootView.findFocus()
        if (focused != null && focused !== this) {
            if (page.isAncestorOf(focused) || !isAncestorOf(focused)) return
        }
        if (!page.requestFocus(View.FOCUS_DOWN)) focusPagerItself()
    }

    // A plain requestFocus offers focus to the pages first, and focusing a control on an
    // off-screen neighbour scrolls the pager to it.
    private fun focusPagerItself() {
        if (!takesKeyFocus || isFocused) return
        val focusability = descendantFocusability
        descendantFocusability = FOCUS_BLOCK_DESCENDANTS
        requestFocus()
        descendantFocusability = focusability
    }

    /**
     * Moves focus from inside the outgoing page onto the pager until the page turn settles.
     *
     * Recycling the outgoing page drops the focused view, and the window then hands focus to the
     * first focusable view it finds: a control elsewhere in the scene, the host app, or nothing.
     * This applies even to a pager that isn't a focus stop of its own, which keeps focus once
     * the turn lands on a page with nothing focusable.
     */
    private fun holdFocusDuringScroll() {
        if (isInTouchMode || isHoldingFocus) return
        val focused = findFocus() ?: return
        if (focused === this) return

        isHoldingFocus = true
        focusPagerItself()
        descendantFocusability = FOCUS_BLOCK_DESCENDANTS
    }

    private fun releaseFocusHold() {
        if (!isHoldingFocus) return
        isHoldingFocus = false
        descendantFocusability = FOCUS_AFTER_DESCENDANTS
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        accessibilityManager?.addAccessibilityStateChangeListener(accessibilityStateListener)
    }

    override fun onDetachedFromWindow() {
        releaseFocusHold()
        accessibilityManager?.removeAccessibilityStateChangeListener(accessibilityStateListener)
        removeCallbacks(reapplyPages)
        pagesToReapply.clear()
        super.onDetachedFromWindow()
    }

    // Holding focus on a page with nothing focusable leaves the arrows searching from a view that
    // is often the full size of its scene, with a close button drawn over it.
    override fun focusSearch(direction: Int): View? =
        super.focusSearch(direction) ?: inOrderFallback(direction)?.let { super.focusSearch(it) }

    // A modal turns its pager from anywhere, so the pager only needs focus to get keys elsewhere.
    // One left holding focus still counts, or a search in focus order from it finds nothing.
    private val takesKeyFocus: Boolean
        get() = isInTouchMode || isHoldingFocus || isFocused ||
            (!viewEnvironment.receivesKeysWithoutFocus && model.handlesDirectionalKeys)

    // Neighbouring pages stay attached just off-screen, and focusing a control on one would move
    // focus out of sight without turning the page.
    private val displayedPage: View?
        get() = getDisplayedPageView()?.takeIf { it.visibility == VISIBLE }

    override fun addFocusables(views: ArrayList<View>, direction: Int, focusableMode: Int) {
        val count = views.size
        if (descendantFocusability != FOCUS_BLOCK_DESCENDANTS) {
            displayedPage?.addFocusables(views, direction, focusableMode)
        }
        if (takesKeyFocus && (views.size == count || descendantFocusability != FOCUS_AFTER_DESCENDANTS)) {
            addOwnFocusable(views, direction, focusableMode)
        }
    }

    private fun addOwnFocusable(views: ArrayList<View>, direction: Int, focusableMode: Int) {
        val focusability = descendantFocusability
        descendantFocusability = FOCUS_BLOCK_DESCENDANTS
        super.addFocusables(views, direction, focusableMode)
        descendantFocusability = focusability
    }

    override fun onRequestFocusInDescendants(direction: Int, previouslyFocusedRect: Rect?): Boolean {
        val page = displayedPage
        if (page == null) {
            missedFocusRequest = !isInTouchMode
            return false
        }
        return !isComputingLayout && page.requestFocus(direction, previouslyFocusedRect)
    }

    // A window picks its initial focus before the pager lays out its first page, so that focus
    // lands on a control elsewhere in the scene, such as the close button.
    private fun focusPageAfterMissedRequest() {
        if (!missedFocusRequest || displayedPage == null) return
        missedFocusRequest = false
        post { if (!isInTouchMode) displayedPage?.requestFocus(View.FOCUS_DOWN) }
    }

    override fun requestFocus(direction: Int, previouslyFocusedRect: Rect?): Boolean =
        if (takesKeyFocus) {
            super.requestFocus(direction, previouslyFocusedRect)
        } else {
            onRequestFocusInDescendants(direction, previouslyFocusedRect)
        }

    private fun View.isAncestorOf(view: View): Boolean {
        var parent = view.parent
        while (parent != null) {
            if (parent === this) return true
            parent = parent.parent
        }
        return false
    }

    init {
        id = model.recyclerViewId
        configure()
    }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        // Block touches during programmatic scrolls and while the snap animation
        // is settling after a user swipe — prevents rapid swipes from accumulating
        // multiple page changes before IDLE.
        return isInternalScroll || isSettling || super.onInterceptTouchEvent(e)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (isInternalScroll || isSettling) return true
        return super.onTouchEvent(e)
    }

    private open class ThomasLinearLayoutManager(
        context: Context?,
        orientation: Int,
        private val isInternalScrollInProgress: () -> Boolean
    ) : LinearLayoutManager(context, orientation, false) {

        init {
            // Disable prefetch so that we won't get display events from items that aren't yet visible.
            // TODO: revisit this now that we have a better way for models to determine if they
            //   are displayed in the current pager page.
            isItemPrefetchEnabled = false
        }

        override fun requestChildRectangleOnScreen(
            parent: RecyclerView,
            child: View,
            rect: Rect,
            immediate: Boolean,
            focusedChildVisible: Boolean
        ): Boolean {
            // Prevent TalkBack from scrolling back to focused element during programmatic scrolls
            if (isInternalScrollInProgress()) {
                return false
            }
            // RecyclerView offsets a focused view's rect by that view's own scroll, so a field with
            // scrolled text asks for a rect partly or wholly off its page.
            val onPage = Rect(rect)
            if (!onPage.intersect(0, 0, child.width, child.height)) {
                return false
            }
            return super.requestChildRectangleOnScreen(parent, child, onPage, immediate, focusedChildVisible)
        }

        // Pages only change through the pager model, so directional focus never lays out and
        // scrolls to a neighbouring page on its own.
        override fun onFocusSearchFailed(
            focused: View,
            direction: Int,
            recycler: Recycler,
            state: State
        ): View? = null

        override fun generateDefaultLayoutParams(): LayoutParams {
            return LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }

        override fun smoothScrollToPosition(
            recyclerView: RecyclerView, state: State?, position: Int
        ) {
            val smoothScroller = ThomasSmoothScroller(recyclerView.context)
            smoothScroller.targetPosition = position
            startSmoothScroll(smoothScroller)
        }
    }

    /**
     * Custom `LinearLayoutManager` that disables scrolling via touch, but can still be scrolled programmatically.
     */
    private class SwipeDisabledLinearLayoutManager(
        context: Context?,
        orientation: Int,
        isInternalScrollInProgress: () -> Boolean
    ) : ThomasLinearLayoutManager(context, orientation, isInternalScrollInProgress) {

        override fun canScrollHorizontally(): Boolean {
            return false
        }

        override fun smoothScrollToPosition(
            recyclerView: RecyclerView, state: State?, position: Int
        ) {
            val smoothScroller = SwipeDisabledSmoothScroller(recyclerView.context)
            smoothScroller.targetPosition = position
            startSmoothScroll(smoothScroller)
        }

        /** Custom `LinearSmoothScroller` with overrides to remain functional when touch swipes are disabled.  */
        private class SwipeDisabledSmoothScroller(context: Context) : ThomasSmoothScroller(context) {

            override fun calculateDxToMakeVisible(view: View, snapPreference: Int): Int {
                val layoutManager = layoutManager ?: return 0
                val params = view.layoutParams as LayoutParams
                val left = layoutManager.getDecoratedLeft(view) - params.leftMargin
                val right = layoutManager.getDecoratedRight(view) + params.rightMargin
                val start = layoutManager.paddingLeft
                val end = layoutManager.width - layoutManager.paddingRight
                return calculateDtToFit(left, right, start, end, snapPreference)
            }
        }
    }

    /** Custom `LinearSmoothScroller` with overrides to customize the animation speed.  */
    private open class ThomasSmoothScroller(context: Context) : LinearSmoothScroller(context) {

        override fun calculateSpeedPerPixel(displayMetrics: DisplayMetrics): Float {
            return MILLISECONDS_PER_INCH / displayMetrics.densityDpi
        }

        // At a fixed speed a page change grows with the page's width, to well over a second on a tablet.
        override fun calculateTimeForDeceleration(dx: Int): Int =
            minOf(super.calculateTimeForDeceleration(dx), MAX_PAGE_CHANGE_MS)

        companion object {
            const val MILLISECONDS_PER_INCH = 65f
            const val MAX_PAGE_CHANGE_MS = 500
        }
    }

    /** Custom `PagerSnapHelper` with overrides to remain functional when touch swipes are disabled.  */
    private class SnapHelper : PagerSnapHelper() {

        private var verticalHelper: OrientationHelper? = null
        private var horizontalHelper: OrientationHelper? = null

        override fun findSnapView(layoutManager: LayoutManager): View? {
            if (layoutManager.canScrollVertically()) {
                return findCenterView(layoutManager, getVerticalHelper(layoutManager))
            }
            // Always use horizontal helper pagers with disabled swipes are fixed too.
            return findCenterView(layoutManager, getHorizontalHelper(layoutManager))
        }

        fun findCenterView(layoutManager: LayoutManager, helper: OrientationHelper): View? {
            val childCount = layoutManager.childCount
            if (childCount == 0) {
                return null
            }

            var closestChild: View? = null
            val center = helper.startAfterPadding + helper.totalSpace / 2
            var absClosest = Int.MAX_VALUE

            for (i in 0..<childCount) {
                val child = layoutManager.getChildAt(i)
                val childCenter =
                    helper.getDecoratedStart(child) + (helper.getDecoratedMeasurement(child) / 2)
                val absDistance = abs(childCenter - center)

                /* if child center is closer than previous closest, set it as closest  */
                if (absDistance < absClosest) {
                    absClosest = absDistance
                    closestChild = child
                }
            }
            return closestChild
        }

        fun getVerticalHelper(layoutManager: LayoutManager): OrientationHelper {
            val saved = verticalHelper
            if (saved?.layoutManager == layoutManager) {
                return saved
            }

            val result = OrientationHelper.createVerticalHelper(layoutManager)
            verticalHelper = result
            return result
        }

        fun getHorizontalHelper(
            layoutManager: LayoutManager
        ): OrientationHelper {
            val saved = horizontalHelper
            if (saved?.layoutManager == layoutManager) {
                return saved
            }

            val result = OrientationHelper.createHorizontalHelper(layoutManager)
            horizontalHelper = result
            return result
        }
    }
}
