/* Copyright Airship and Contributors */
package com.urbanairship.android.layout.widget

import android.content.Context
import android.os.Looper
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.test.core.app.ApplicationProvider
import com.urbanairship.android.layout.environment.ViewEnvironment
import com.urbanairship.android.layout.model.AnyModel
import com.urbanairship.android.layout.model.PagerModel
import com.urbanairship.android.layout.util.TestActivityRule
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/**
 * A pager with no height of its own is as tall as the taller of its first page and the page
 * showing, with a shorter page centred -- as on iOS, where pages of 60, 300, 30 and 200 come out
 * 60, 300, 60 and 200.
 */
@RunWith(RobolectricTestRunner::class)
public class PagerRecyclerViewAutoHeightTest {

    @get:Rule
    internal val activities = TestActivityRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val viewEnvironment: ViewEnvironment = mockk(relaxed = true)
    private val width = 1080
    private val room = 1000

    @Test
    public fun takesTheTallerOfTheFirstPageAndThePageShowing() {
        val pager = buildPager(60, 300, 30, 200)

        val heights = (0 until 4).map { position ->
            pager.scrollToPosition(position)
            hug(pager)
            hug(pager)
            pager.measuredHeight
        }

        assertEquals(listOf(60, 300, 60, 200), heights)
    }

    @Test
    public fun centresAPageShorterThanTheFirst() {
        val pager = buildPager(60, 30)
        hug(pager)
        pager.scrollToPosition(1)
        hug(pager)
        hug(pager)

        val page = pageAt(pager, 1)
        assertEquals(60, pager.measuredHeight)
        assertEquals(15, page.top)
        assertEquals(30, page.height)
    }

    @Test
    public fun aShorterSecondPassDoesNotShrinkAPagesHeight() {
        val pager = buildPager(60, 300, 30)
        hug(pager)
        pager.scrollToPosition(1)
        hug(pager)
        hug(pager, room = 100)
        pager.scrollToPosition(2)
        hug(pager)
        hug(pager)

        pager.scrollTo(1)
        // The re-measure `scrollTo` posts, landing before the slide brings the page in.
        pager.requestLayout()
        hug(pager)

        assertEquals(300, pager.measuredHeight)
    }

    @Test
    public fun aPageChangeThatSnapsBackResizesForThePageShowing() {
        val pager = buildPager(60, 300)
        showInWindow(pager)
        pager.scrollTo(1)
        // A few frames in: sized for the next page, still nearer the first.
        repeat(3) { shadowOf(Looper.getMainLooper()).runOneTask() }
        assertEquals(300, pager.height)
        assertEquals(0, pager.getDisplayedItemPosition())

        pager.stopScroll()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(60, pager.height)
    }

    @Test
    public fun aBranchChangeAfterThePageShowingKeepsTheFirstPagesHeight() {
        val first = pageModel(300)
        val showing = pageModel(60)
        var pages = listOf(first, showing, pageModel(30))
        val pager = buildPager { pages }
        hug(pager)
        pager.scrollToPosition(1)
        hug(pager)
        hug(pager)

        pages = listOf(first, showing, pageModel(200))
        pager.refresh()
        hug(pager)

        assertEquals(300, pager.measuredHeight)
    }

    @Test
    public fun aPagerWithAHeightKeepsIt() {
        val pager = buildPager(60, 300)
        pager.measure(
            MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(600, MeasureSpec.EXACTLY)
        )
        pager.layout(0, 0, width, 600)

        val page = pageAt(pager, 0)
        assertEquals(600, pager.measuredHeight)
        assertEquals(600, page.height)
    }

    private fun pageAt(pager: PagerRecyclerView, position: Int): View =
        (0 until pager.childCount)
            .map { pager.getChildAt(it) }
            .first { pager.getChildAdapterPosition(it) == position }
            .let { (it as ViewGroup).getChildAt(0) }

    private fun showInWindow(pager: PagerRecyclerView) {
        val activity = activities.start()
        activity.setContentView(FrameLayout(activity).apply {
            addView(pager, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        })
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
    }

    /** Measures and lays out the pager as an auto-height parent would. */
    private fun hug(pager: PagerRecyclerView, room: Int = this.room) {
        pager.measure(
            MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(room, MeasureSpec.AT_MOST)
        )
        pager.layout(0, 0, width, pager.measuredHeight)
    }

    private fun buildPager(vararg pageHeights: Int): PagerRecyclerView {
        val pageModels = pageHeights.map(::pageModel)
        return buildPager { pageModels }
    }

    private fun buildPager(pageModels: () -> List<AnyModel>): PagerRecyclerView {
        val model: PagerModel = mockk(relaxed = true) {
            every { isSinglePage } returns false
            every { viewInfo } returns mockk(relaxed = true) {
                every { isSwipeDisabled } returns false
            }
            every { pages } answers { pageModels() }
        }
        return PagerRecyclerView(context, model, viewEnvironment)
    }

    private fun pageModel(height: Int): AnyModel = mockk(relaxed = true) {
        every { createView(any(), any(), any()) } answers { FixedHeightView(context, height) }
    }

    /** A page whose content is a fixed height, whatever room it is offered. */
    private class FixedHeightView(context: Context, private val contentHeight: Int) : View(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            setMeasuredDimension(
                MeasureSpec.getSize(widthMeasureSpec),
                resolveSize(contentHeight, heightMeasureSpec)
            )
        }
    }
}
