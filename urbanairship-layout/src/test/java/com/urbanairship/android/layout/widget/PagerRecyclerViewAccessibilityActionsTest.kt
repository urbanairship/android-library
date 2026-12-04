/* Copyright Airship and Contributors */
package com.urbanairship.android.layout.widget

import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.recyclerview.widget.RecyclerView
import com.urbanairship.android.layout.environment.ViewEnvironment
import com.urbanairship.android.layout.info.AccessibilityAction
import com.urbanairship.android.layout.model.AnyModel
import com.urbanairship.android.layout.model.PagerModel
import com.urbanairship.android.layout.util.TestActivityRule
import com.urbanairship.json.jsonMapOf
import io.mockk.every
import io.mockk.mockk
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
public class PagerRecyclerViewAccessibilityActionsTest {

    @get:Rule
    internal val activities = TestActivityRule()

    private val activity = activities.start()
    private val performed = mutableListOf<AccessibilityAction>()
    private val pageModels = mutableMapOf<PagerRecyclerView, () -> List<AnyModel>>()
    private var touchDownTime = 0L

    @Before
    public fun setUp() {
        setAccessibilityEnabled(true)
    }

    @Test
    public fun testAPagesStopsOfferItsActions() {
        val button = Button(activity).apply { text = "Next" }
        val label = TextView(activity).apply { text = "Title" }
        val pager = show(listOf(page(button, label), page(Button(activity))))

        pager.setActions(listOf(NEXT, CLOSE), listOf(CLOSE))

        assertEquals(listOf("Next page", "Close message"), actionLabels(button))
        assertEquals(listOf("Next page", "Close message"), actionLabels(label))
    }

    @Test
    public fun testViewsThatAreNotStopsGetNoActions() {
        val container = FrameLayout(activity)
        val decoration = View(activity)
        val hidden = TextView(activity).apply {
            text = "Hidden"
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val pageView = page(container, decoration, hidden)
        val pager = show(listOf(pageView))

        pager.setActions(listOf(NEXT))

        listOf(pageView, container, decoration, hidden).forEach {
            assertTrue(actionLabels(it).isEmpty())
        }
        assertFalse(pager.createAccessibilityNodeInfo().isFocusable)
    }

    @Test
    public fun testEachPageKeepsOnlyItsOwnActionsAfterATurn() {
        val firstButton = Button(activity).apply { text = "First" }
        val secondButton = Button(activity).apply { text = "Second" }
        val pager = show(listOf(page(firstButton), page(secondButton)))
        pager.setActions(listOf(NEXT), listOf(CLOSE))

        pager.scrollTo(1, animate = false)
        idle()

        assertEquals(listOf("Next page"), actionLabels(firstButton))
        assertEquals(listOf("Close message"), actionLabels(secondButton))
    }

    @Test
    public fun testTurningBackLeavesThePagesActionsUntouched() {
        val firstButton = Button(activity).apply { text = "First" }
        val pager = show(listOf(page(firstButton), page(Button(activity).apply { text = "Second" })))
        pager.setActions(listOf(NEXT), listOf(CLOSE))
        val addedBefore = addedActions(firstButton)

        pager.scrollTo(1, animate = false)
        idle()
        pager.scrollTo(0, animate = false)
        idle()

        // Removing and re-adding would leave equal labels but new action objects.
        assertEquals(1, addedBefore.size)
        assertSame(addedBefore.single(), addedActions(firstButton).single())
    }

    @Test
    public fun testAPageSlidingIntoViewAlreadyHasItsActions() {
        val secondButton = Button(activity).apply { text = "Second" }
        val pager = show(listOf(page(Button(activity).apply { text = "First" }), page(secondButton)))
        pager.setActions(listOf(NEXT), listOf(CLOSE))
        assertFalse(secondButton.isAttachedToWindow)

        // Part of a swipe: the next page is half in view and no page turn has happened.
        pager.scrollBy(pager.width / 2, 0)

        assertTrue(secondButton.isAttachedToWindow)
        assertEquals(listOf("Close message"), actionLabels(secondButton))
    }

    @Test
    public fun testActionsFollowThePageWhenBranchingShiftsItsPosition() {
        val firstButton = Button(activity).apply { text = "First" }
        val insertedButton = Button(activity).apply { text = "Inserted" }
        val first = pageModel(page(firstButton))
        val inserted = pageModel(page(insertedButton))
        var pages = listOf(first)
        val pager = show { pages }
        pager.setPageAccessibilityActions(mapOf(first to listOf(NEXT)), performed::add)

        pages = listOf(inserted, first)
        pager.refresh()
        idle()
        pager.setPageAccessibilityActions(mapOf(first to listOf(NEXT), inserted to emptyList()), performed::add)
        idle()

        assertEquals(listOf("Next page"), actionLabels(firstButton))
        assertTrue(actionLabels(insertedButton).isEmpty())
    }

    @Test
    public fun testARebuiltPageGetsItsActionsAgain() {
        var label = TextView(activity).apply { text = "Built once" }
        val model = mockk<AnyModel>(relaxed = true) {
            every { createView(any(), any(), any()) } answers { page(label) }
        }
        val pager = show { listOf(model) }
        pager.setPageAccessibilityActions(mapOf(model to listOf(NEXT)), performed::add)

        label = TextView(activity).apply { text = "Built again" }
        pager.adapter!!.notifyItemChanged(0)
        idle()

        assertEquals(listOf("Next page"), actionLabels(label))
    }

    @Test
    public fun testActionsSetBeforeThePageAttachesAreAddedWhenItDoes() {
        val button = Button(activity).apply { text = "Next" }
        show(listOf(page(button))) { pager -> pager.setActions(listOf(NEXT)) }

        assertEquals(listOf("Next page"), actionLabels(button))
    }

    @Test
    public fun testAViewThatBecomesAStopLaterGetsTheActions() {
        val label = TextView(activity)
        val pager = show(listOf(page(label)))
        pager.setActions(listOf(NEXT))
        assertTrue(actionLabels(label).isEmpty())

        label.text = "Shown later"
        idle()

        assertEquals(listOf("Next page"), actionLabels(label))
    }

    @Test
    public fun testALiveRegionThatBecomesAStopLaterGetsTheActions() {
        val label = TextView(activity).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val pager = show(listOf(page(label)))
        pager.setActions(listOf(NEXT))
        assertTrue(actionLabels(label).isEmpty())

        label.text = "Shown later"
        idle()

        assertEquals(listOf("Next page"), actionLabels(label))
    }

    @Test
    public fun testChangesDuringAScrollAreAppliedOnceItSettles() {
        val label = TextView(activity)
        val pager = show(listOf(page(label), page(Button(activity).apply { text = "Second" })))
        pager.setActions(listOf(NEXT), emptyList())
        val y = pager.height / 2f

        pager.touch(MotionEvent.ACTION_DOWN, pager.width * 0.9f, y)
        pager.touch(MotionEvent.ACTION_MOVE, pager.width * 0.7f, y)
        pager.touch(MotionEvent.ACTION_MOVE, pager.width * 0.6f, y)
        assertEquals(RecyclerView.SCROLL_STATE_DRAGGING, pager.scrollState)
        label.text = "Shown mid-drag"
        idle()
        assertTrue(actionLabels(label).isEmpty())

        pager.touch(MotionEvent.ACTION_UP, pager.width * 0.6f, y)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))

        assertEquals(RecyclerView.SCROLL_STATE_IDLE, pager.scrollState)
        assertTrue(label.isAttachedToWindow)
        assertEquals(listOf("Next page"), actionLabels(label))
    }

    @Test
    public fun testContentChangesOtherThanTextDoNotWalkThePage() {
        val label = NodeCountingTextView().apply { text = "Title" }
        val progress = View(activity)
        val pager = show(listOf(page(label, progress)))
        pager.setActions(listOf(NEXT))
        idle()
        val nodesBefore = label.nodesCreated

        // What a progress bar sends on each update, and what follows motion in the page.
        listOf(
            AccessibilityEvent.CONTENT_CHANGE_TYPE_STATE_DESCRIPTION,
            AccessibilityEvent.CONTENT_CHANGE_TYPE_SUBTREE
        ).forEach { changeType ->
            progress.sendAccessibilityEventUnchecked(
                AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED).apply {
                    contentChangeTypes = changeType
                }
            )
            idle()
        }

        assertEquals(nodesBefore, label.nodesCreated)
    }

    @Test
    public fun testRunningAnActionCallsBackWithIt() {
        val button = Button(activity).apply { text = "Next" }
        val pager = show(listOf(page(button)))
        pager.setActions(listOf(NEXT, CLOSE))

        val closeId = button.createAccessibilityNodeInfo().actionList
            .first { it.label == "Close message" }.id
        assertTrue(button.performAccessibilityAction(closeId, null))

        assertEquals(1, performed.size)
        assertSame(CLOSE, performed.single())
    }

    @Test
    public fun testClearingAPagesActionsRemovesThem() {
        val button = Button(activity).apply { text = "Next" }
        val pager = show(listOf(page(button)))
        pager.setActions(listOf(NEXT))

        pager.setActions(emptyList())

        assertTrue(actionLabels(button).isEmpty())
    }

    @Test
    public fun testAViewFocusableOnlyThroughItsDelegateGetsTheActions() {
        val listItem = FrameLayout(activity).apply { addView(View(activity)) }
        ViewCompat.setAccessibilityDelegate(listItem, object : AccessibilityDelegateCompat() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfoCompat) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.isScreenReaderFocusable = true
            }
        })
        val pager = show(listOf(page(listItem)))

        pager.setActions(listOf(NEXT))

        assertEquals(listOf("Next page"), actionLabels(listItem))
    }

    @Test
    public fun testAnActionRemovedElsewhereIsAddedBack() {
        val button = Button(activity).apply { text = "Next" }
        val pager = show(listOf(page(button)))
        pager.setActions(listOf(NEXT, CLOSE))
        val nextId = button.createAccessibilityNodeInfo().actionList.first { it.label == "Next page" }.id

        ViewCompat.removeAccessibilityAction(button, nextId)
        idle()

        assertEquals(listOf("Next page", "Close message").sorted(), actionLabels(button).sorted())
    }

    @Test
    public fun testReplacingAViewsDelegateKeepsTheActions() {
        val button = Button(activity).apply { text = "Next" }
        val pager = show(listOf(page(button)))
        pager.setActions(listOf(NEXT))

        ViewCompat.setAccessibilityDelegate(button, AccessibilityDelegateCompat())

        assertEquals(listOf("Next page"), actionLabels(button))
    }

    @Test
    public fun testANestedPagersNewPageGetsTheEnclosingPagesActions() {
        val innerFirst = Button(activity).apply { text = "Inner first" }
        val innerSecond = Button(activity).apply { text = "Inner second" }
        val inner = pager(listOf(page(innerFirst), page(innerSecond)))
        val outer = show(listOf(page(inner)))
        outer.setActions(listOf(NEXT))
        inner.setActions(emptyList(), listOf(CLOSE))
        assertFalse(innerSecond.isAttachedToWindow)

        inner.scrollTo(1, animate = true)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))

        assertEquals(listOf("Close message", "Next page"), actionLabels(innerSecond).sorted())
    }

    @Test
    public fun testNoActionsAreAddedUntilAnAccessibilityServiceTurnsOn() {
        setAccessibilityEnabled(false)
        val button = Button(activity).apply { text = "Next" }
        val pager = show(listOf(page(button)))
        pager.setActions(listOf(NEXT))
        assertTrue(actionLabels(button).isEmpty())

        setAccessibilityEnabled(true)
        idle()

        assertEquals(listOf("Next page"), actionLabels(button))
    }

    @Test
    public fun testALayoutAloneDoesNotWalkThePage() {
        val label = NodeCountingTextView().apply { text = "Title" }
        val pager = show(listOf(page(label)))
        pager.setActions(listOf(NEXT))
        val nodesBefore = label.nodesCreated

        repeat(3) {
            pager.requestLayout()
            idle()
        }

        assertEquals(nodesBefore, label.nodesCreated)
    }

    private inner class NodeCountingTextView : TextView(activity) {
        var nodesCreated = 0
            private set

        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            nodesCreated++
        }
    }

    private fun setAccessibilityEnabled(enabled: Boolean) {
        shadowOf(activity.getSystemService(AccessibilityManager::class.java)).setEnabled(enabled)
    }

    // Spaced out in time, so a drag ends without a fling.
    private fun View.touch(action: Int, x: Float, y: Float) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
        val now = SystemClock.uptimeMillis()
        if (action == MotionEvent.ACTION_DOWN) touchDownTime = now
        val event = MotionEvent.obtain(touchDownTime, now, action, x, y, 0)
        dispatchTouchEvent(event)
        event.recycle()
    }

    private fun PagerRecyclerView.setActions(vararg perPage: List<AccessibilityAction>) {
        val models = pageModels.getValue(this)()
        setPageAccessibilityActions(models.zip(perPage).toMap(), performed::add)
    }

    private fun show(
        pageViews: List<View>,
        beforeLayout: (PagerRecyclerView) -> Unit = {}
    ): PagerRecyclerView {
        val models = pageViews.map(::pageModel)
        return show(beforeLayout) { models }
    }

    private fun show(
        beforeLayout: (PagerRecyclerView) -> Unit = {},
        pages: () -> List<AnyModel>
    ): PagerRecyclerView {
        val pager = pager(pages)
        activity.setContentView(LinearLayout(activity).apply {
            addView(pager, MATCH_PARENT, MATCH_PARENT)
        })
        beforeLayout(pager)
        idle()
        return pager
    }

    private fun pager(pageViews: List<View>): PagerRecyclerView {
        val models = pageViews.map(::pageModel)
        return pager { models }
    }

    private fun pager(pages: () -> List<AnyModel>): PagerRecyclerView {
        val model: PagerModel = mockk(relaxed = true) {
            every { isSinglePage } answers { pages().size < 2 }
            every { viewInfo } returns mockk(relaxed = true)
            every { this@mockk.pages } answers { pages() }
            every { getPageViewId(any()) } answers { View.generateViewId() }
        }
        return PagerRecyclerView(activity, model, mockk<ViewEnvironment>(relaxed = true)).also {
            pageModels[it] = pages
        }
    }

    private fun pageModel(pageView: View): AnyModel = mockk(relaxed = true) {
        every { createView(any(), any(), any()) } returns pageView
    }

    private fun page(vararg children: View): FrameLayout = FrameLayout(activity).apply {
        children.forEach { addView(it) }
    }

    // ViewCompat keeps the actions it added in this tag.
    private fun addedActions(view: View): List<Any> =
        (view.getTag(androidx.core.R.id.tag_accessibility_actions) as? List<*>).orEmpty().filterNotNull()

    private fun actionLabels(view: View): List<String> =
        view.createAccessibilityNodeInfo().actionList.mapNotNull { it.label?.toString() }

    private fun idle() {
        shadowOf(Looper.getMainLooper()).idle()
    }

    private companion object {
        private fun action(label: String) = AccessibilityAction(
            jsonMapOf("localized_content_description" to jsonMapOf("fallback" to label))
        )

        private val NEXT = action("Next page")
        private val CLOSE = action("Close message")
    }
}
