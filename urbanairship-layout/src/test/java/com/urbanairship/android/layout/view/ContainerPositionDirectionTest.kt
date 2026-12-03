/* Copyright Airship and Contributors */
package com.urbanairship.android.layout.view

import android.content.Context
import android.content.pm.ApplicationInfo
import android.view.View
import androidx.test.core.app.ApplicationProvider
import com.urbanairship.android.layout.environment.LayoutState
import com.urbanairship.android.layout.environment.ModelEnvironment
import com.urbanairship.android.layout.environment.ViewEnvironment
import com.urbanairship.android.layout.info.ViewInfo
import com.urbanairship.android.layout.model.ContainerLayoutModel
import com.urbanairship.android.layout.ui.LayoutViewModel
import com.urbanairship.json.JsonValue
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A container item's horizontal `start` and `end` follow the layout direction, as its margins do. */
@OptIn(ExperimentalCoroutinesApi::class)
@Config(qualifiers = "mdpi", sdk = [34])
@RunWith(RobolectricTestRunner::class)
public class ContainerPositionDirectionTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val testDispatcher = StandardTestDispatcher()
    private val testScope = TestScope(testDispatcher)

    private val mockEnv: ModelEnvironment = mockk(relaxed = true) {
        every { layoutState } returns LayoutState.EMPTY
        every { layoutEvents } returns emptyFlow()
        every { modelScope } returns testScope
    }
    private val viewEnv: ViewEnvironment = mockk(relaxed = true) {
        every { isIgnoringSafeAreas } returns false
    }

    @Before
    public fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    public fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun container(horizontal: String, margin: String, rtl: Boolean): ContainerLayoutView {
        // A view only resolves a right-to-left direction in an app that declares RTL support.
        if (rtl) context.applicationInfo.flags = context.applicationInfo.flags or ApplicationInfo.FLAG_SUPPORTS_RTL
        val json = JsonValue.parseString(
            """
            {"type": "container", "items": [{
              "position": {"horizontal": "$horizontal", "vertical": "top"},
              "size": {"width": $ITEM_WIDTH, "height": 48},
              "margin": {$margin},
              "view": {"type": "empty_view"}
            }]}
            """.trimIndent()
        ).requireMap()
        val model = LayoutViewModel().getOrCreateModel(ViewInfo.viewInfoFromJson(json), mockEnv) as ContainerLayoutModel
        val view = model.createView(context, viewEnv, null) as ContainerLayoutView
        if (rtl) view.layoutDirection = View.LAYOUT_DIRECTION_RTL
        view.measure(
            View.MeasureSpec.makeMeasureSpec(WIDTH, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(500, View.MeasureSpec.EXACTLY)
        )
        view.layout(0, 0, WIDTH, 500)
        return view
    }

    @Test
    public fun testStartSitsAtTheLeftEdgeLeftToRight() {
        val frame = container("start", """"start": $MARGIN""", rtl = false).getChildAt(0)
        assertEquals(MARGIN, frame.left)
        assertEquals(MARGIN + ITEM_WIDTH, frame.right)
    }

    @Test
    public fun testEndSitsAtTheRightEdgeLeftToRight() {
        val frame = container("end", """"end": $MARGIN""", rtl = false).getChildAt(0)
        assertEquals(WIDTH - MARGIN, frame.right)
    }

    @Test
    public fun testStartSitsAtTheRightEdgeRightToLeft() {
        val frame = container("start", """"start": $MARGIN""", rtl = true).getChildAt(0)
        assertEquals(WIDTH - MARGIN, frame.right)
        assertEquals(WIDTH - MARGIN - ITEM_WIDTH, frame.left)
    }

    @Test
    public fun testEndSitsAtTheLeftEdgeRightToLeft() {
        val frame = container("end", """"end": $MARGIN""", rtl = true).getChildAt(0)
        assertEquals(MARGIN, frame.left)
    }

    @Test
    public fun testCenterTakesTheStartMarginFromTheRightRightToLeft() {
        val frame = container("center", """"start": ${2 * MARGIN}""", rtl = true).getChildAt(0)
        assertEquals((WIDTH - 2 * MARGIN - ITEM_WIDTH) / 2, frame.left)
    }

    private companion object {
        private const val WIDTH = 300
        private const val ITEM_WIDTH = 100
        private const val MARGIN = 10
    }
}
