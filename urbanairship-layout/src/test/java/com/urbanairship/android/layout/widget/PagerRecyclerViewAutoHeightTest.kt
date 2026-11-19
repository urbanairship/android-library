/* Copyright Airship and Contributors */
package com.urbanairship.android.layout.widget

import android.content.Context
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import androidx.test.core.app.ApplicationProvider
import com.urbanairship.android.layout.environment.ViewEnvironment
import com.urbanairship.android.layout.model.AnyModel
import com.urbanairship.android.layout.model.PagerModel
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * A pager with no height of its own is as tall as the taller of its first page and the page
 * showing, with a shorter page centred -- as on iOS, where pages of 60, 300, 30 and 200 come out
 * 60, 300, 60 and 200.
 */
@RunWith(RobolectricTestRunner::class)
public class PagerRecyclerViewAutoHeightTest {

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

    /** Measures and lays out the pager as an auto-height parent would. */
    private fun hug(pager: PagerRecyclerView) {
        pager.measure(
            MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(room, MeasureSpec.AT_MOST)
        )
        pager.layout(0, 0, width, pager.measuredHeight)
    }

    private fun buildPager(vararg pageHeights: Int): PagerRecyclerView {
        val pageModels = pageHeights.map { height ->
            mockk<AnyModel>(relaxed = true) {
                every { createView(any(), any(), any()) } answers { FixedHeightView(context, height) }
            }
        }
        val model: PagerModel = mockk(relaxed = true) {
            every { isSinglePage } returns false
            every { viewInfo } returns mockk(relaxed = true) {
                every { isSwipeDisabled } returns false
            }
            every { pages } returns pageModels
        }
        return PagerRecyclerView(context, model, viewEnvironment)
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
