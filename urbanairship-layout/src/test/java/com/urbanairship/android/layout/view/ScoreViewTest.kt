/* Copyright Airship and Contributors */
package com.urbanairship.android.layout.view

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Looper
import android.view.View
import androidx.test.core.app.ApplicationProvider
import com.urbanairship.android.layout.model.ScoreModel
import com.urbanairship.android.layout.property.ScoreStyle
import com.urbanairship.json.JsonValue
import com.urbanairship.json.jsonListOf
import com.urbanairship.json.jsonMapOf
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode

@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
public class ScoreViewTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private val rowWidth = 300
    private val rowHeight = 44
    private val spacing = 8

    @Test
    public fun testItemsAreSquare() {
        val items = scoreRow(start = 0, end = 4).children()

        items.forEach { assertEquals(it.height, it.width) }
        assertEquals(rowHeight, items.first().height)
    }

    @Test
    public fun testItemsArePackedAtTheStatedSpacing() {
        val items = scoreRow(start = 0, end = 4).children()

        items.zipWithNext().forEach { (left, right) ->
            assertEquals(spacing, right.left - left.right)
        }
    }

    @Test
    public fun testTheRowIsCentred() {
        val items = scoreRow(start = 0, end = 4).children()

        assertEquals(rowWidth - items.last().right, items.first().left)
    }

    @Test
    public fun testTheRowRunsRightToLeftInRtl() {
        context.applicationInfo.flags =
            context.applicationInfo.flags or ApplicationInfo.FLAG_SUPPORTS_RTL
        val items = scoreRow(start = 0, end = 4, rtl = true).children()

        assertEquals(rowWidth - items.first().right, items.last().left)
        items.zipWithNext().forEach { (before, after) ->
            assertEquals(spacing, before.left - after.right)
        }
    }

    @Test
    public fun testWrappedItemsMirrorInRtl() {
        context.applicationInfo.flags =
            context.applicationInfo.flags or ApplicationInfo.FLAG_SUPPORTS_RTL
        val ltr = wrappedScore(selectedFontSize = 14).children()
        val rtl = wrappedScore(selectedFontSize = 14, rtl = true).children()

        ltr.zip(rtl).forEach { (l, r) ->
            assertEquals(rowWidth - l.right, r.left)
            assertEquals(l.top, r.top)
        }
    }

    @Test
    public fun testAFewItemsAreAsBigAsTheirText() {
        val items = scoreRow(start = 1, end = 3, rowHeight = null).children()

        items.forEach { assertEquals(44, it.width) }
        items.forEach { assertEquals(44, it.height) }
    }

    @Test
    public fun testLargeTextStopsAtTheMaximumSide() {
        val items = scoreRow(start = 1, end = 3, rowHeight = null, fontSize = 40).children()

        items.forEach { assertEquals(66, it.width) }
    }

    @Test
    public fun testManyItemsShrinkToTheirShare() {
        val items = scoreRow(start = 0, end = 10, rowHeight = null).children()

        // 300 wide, less ten gaps of 8, over eleven.
        items.forEach { assertEquals(20, it.width) }
    }

    @Test
    public fun testWrappedItemsGrowWithTheirText() {
        val small = wrappedScore(selectedFontSize = 14).children().first()
        val large = wrappedScore(selectedFontSize = 40).children().first()

        // The tappable minimum covers a small font; a large one has to be given room of its own.
        assertEquals(44, small.measuredWidth)
        assertEquals(small.measuredWidth, small.measuredHeight)
        assertEquals(large.measuredWidth, large.measuredHeight)
        assertTrue(
            "expected an item larger than ${small.measuredWidth}, was ${large.measuredWidth}",
            large.measuredWidth > small.measuredWidth
        )
    }

    @Test
    public fun testSelectingAnItemDoesNotResizeIt() {
        val view = wrappedScoreView(selectedFontSize = 40, unselectedFontSize = 14)
        val item = (view.getChildAt(0) as WrappingViewGroup).getChildAt(0)
        val widthBeforeSelection = item.measuredWidth

        view.setSelectedScore(0)
        shadowOf(Looper.getMainLooper()).idle()
        view.measure(
            View.MeasureSpec.makeMeasureSpec(rowWidth, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)

        assertEquals(widthBeforeSelection, item.measuredWidth)
    }

    /** The items of a wrapping score, which size themselves rather than sharing out a row. */
    private fun wrappedScore(
        selectedFontSize: Int,
        unselectedFontSize: Int = selectedFontSize,
        rtl: Boolean = false
    ): WrappingViewGroup =
        wrappedScoreView(selectedFontSize, unselectedFontSize, rtl).getChildAt(0) as WrappingViewGroup

    private fun wrappedScoreView(
        selectedFontSize: Int,
        unselectedFontSize: Int = selectedFontSize,
        rtl: Boolean = false
    ): ScoreView {
        val style = ScoreStyle.WrappingNumberRange.fromJson(
            jsonMapOf(
                "type" to "number_range",
                "start" to 0,
                "end" to 10,
                "spacing" to spacing,
                "wrapping" to jsonMapOf("max_items_per_line" to 6, "line_spacing" to 8),
                "bindings" to bindings(selectedFontSize, unselectedFontSize)
            )
        ) as ScoreStyle.WrappingNumberRange

        val model = mockk<ScoreModel>(relaxed = true)
        every { model.viewId } returns View.generateViewId()
        every { model.viewInfo.style } returns style

        val view = ScoreView(context, model)
        if (rtl) view.layoutDirection = View.LAYOUT_DIRECTION_RTL
        shadowOf(Looper.getMainLooper()).idle()
        view.measure(
            View.MeasureSpec.makeMeasureSpec(rowWidth, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        return view
    }

    private fun WrappingViewGroup.children(): List<View> =
        (0 until childCount).map { getChildAt(it) }

    private fun scoreRow(
        start: Int,
        end: Int,
        rowHeight: Int? = this.rowHeight,
        fontSize: Int = 14,
        rtl: Boolean = false
    ): ScoreView {
        val style = ScoreStyle.NumberRange.fromJson(
            jsonMapOf(
                "type" to "number_range",
                "start" to start,
                "end" to end,
                "spacing" to spacing,
                "bindings" to bindings(fontSize)
            )
        )

        val model = mockk<ScoreModel>(relaxed = true)
        every { model.viewId } returns View.generateViewId()
        every { model.viewInfo.style } returns style

        val view = ScoreView(context, model)
        if (rtl) view.layoutDirection = View.LAYOUT_DIRECTION_RTL
        shadowOf(Looper.getMainLooper()).idle()
        view.measure(
            View.MeasureSpec.makeMeasureSpec(rowWidth, View.MeasureSpec.EXACTLY),
            rowHeight?.let { View.MeasureSpec.makeMeasureSpec(it, View.MeasureSpec.EXACTLY) }
                ?: View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        return view
    }

    /** A filled square either way round, which is the simplest thing a score item can be. */
    private fun bindings(selectedFontSize: Int = 14, unselectedFontSize: Int = selectedFontSize): JsonValue {
        fun textAppearance(fontSize: Int) = jsonMapOf(
            "font_size" to fontSize,
            "alignment" to "center",
            "color" to jsonMapOf("default" to jsonMapOf("hex" to "#000000", "alpha" to 1.0))
        )

        fun binding(hex: String, fontSize: Int) = jsonMapOf(
            "text_appearance" to textAppearance(fontSize),
            "shapes" to jsonListOf(
                jsonMapOf(
                    "type" to "rectangle",
                    "aspect_ratio" to 1.0,
                    "color" to jsonMapOf("default" to jsonMapOf("hex" to hex, "alpha" to 1.0))
                )
            )
        )

        return jsonMapOf(
            "selected" to binding("#5588ff", selectedFontSize),
            "unselected" to binding("#ffffff", unselectedFontSize)
        ).toJsonValue()
    }

    private fun ScoreView.children(): List<View> =
        (0 until childCount).map { getChildAt(it) }
}
