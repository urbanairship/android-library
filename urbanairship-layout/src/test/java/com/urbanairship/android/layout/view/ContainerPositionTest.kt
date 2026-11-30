/* Copyright Airship and Contributors */
package com.urbanairship.android.layout.view

import android.content.Context
import android.content.pm.ApplicationInfo
import android.view.View
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.test.core.app.ApplicationProvider
import com.urbanairship.android.layout.environment.LayoutState
import com.urbanairship.android.layout.environment.ModelEnvironment
import com.urbanairship.android.layout.environment.ViewEnvironment
import com.urbanairship.android.layout.info.ViewInfo
import com.urbanairship.android.layout.model.ContainerLayoutModel
import com.urbanairship.android.layout.property.Margin
import com.urbanairship.android.layout.ui.LayoutViewModel
import com.urbanairship.android.layout.util.ConstraintSetBuilder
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

/** Where container items and parent-constrained views land horizontally, in LTR and RTL. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
public class ContainerPositionTest {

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
        // RTL never resolves unless the host app declares android:supportsRtl.
        context.applicationInfo.flags = context.applicationInfo.flags or ApplicationInfo.FLAG_SUPPORTS_RTL
    }

    @After
    public fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    public fun testStartItemSitsLeftInLtr() {
        val frame = item("start", View.LAYOUT_DIRECTION_LTR)

        assertEquals(MARGIN_START, frame.left)
    }

    @Test
    public fun testStartItemSitsRightInRtl() {
        val frame = item("start", View.LAYOUT_DIRECTION_RTL)

        assertEquals(SIZE - MARGIN_START, frame.right)
    }

    @Test
    public fun testEndItemSitsLeftInRtl() {
        val frame = item("end", View.LAYOUT_DIRECTION_RTL)

        assertEquals(MARGIN_END, frame.left)
    }

    @Test
    public fun testParentMarginsMirrorInRtl() {
        val parent = ConstraintLayout(context).apply { layoutDirection = View.LAYOUT_DIRECTION_RTL }
        val child = View(context).apply { id = View.generateViewId() }
        parent.addView(child)
        ConstraintSetBuilder.newBuilder(context)
            .constrainWithinParent(child.id, Margin(0, 0, MARGIN_START, MARGIN_END))
            .build()
            .applyTo(parent)
        layout(parent)

        assertEquals(MARGIN_END, child.left)
        assertEquals(SIZE - MARGIN_START, child.right)
    }

    private fun item(horizontal: String, direction: Int): View {
        val json = JsonValue.parseString(
            """
            {
              "type": "container",
              "items": [
                {
                  "position": {"horizontal": "$horizontal", "vertical": "top"},
                  "size": {"width": $ITEM_WIDTH, "height": 50},
                  "margin": {"start": $MARGIN_START, "end": $MARGIN_END},
                  "view": {"type": "empty_view"}
                }
              ]
            }
            """.trimIndent()
        ).requireMap()
        val info = ViewInfo.viewInfoFromJson(json)
        val model = LayoutViewModel().getOrCreateModel(info, mockEnv) as ContainerLayoutModel
        val view = model.createView(context, viewEnv, null) as ContainerLayoutView
        view.layoutDirection = direction
        layout(view)
        return view.getChildAt(0)
    }

    private fun layout(view: View) {
        val spec = View.MeasureSpec.makeMeasureSpec(SIZE, View.MeasureSpec.EXACTLY)
        view.measure(spec, spec)
        view.layout(0, 0, SIZE, SIZE)
    }

    private companion object {
        private const val SIZE = 400
        private const val ITEM_WIDTH = 100
        private const val MARGIN_START = 10
        private const val MARGIN_END = 20
    }
}
