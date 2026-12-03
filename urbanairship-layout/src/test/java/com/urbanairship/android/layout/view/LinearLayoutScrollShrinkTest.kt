/* Copyright Airship and Contributors */
package com.urbanairship.android.layout.view

import android.content.Context
import android.view.View
import android.view.View.MeasureSpec
import android.webkit.WebChromeClient
import androidx.test.core.app.ApplicationProvider
import com.urbanairship.android.layout.environment.ModelEnvironment
import com.urbanairship.android.layout.environment.ViewEnvironment
import com.urbanairship.android.layout.info.ViewInfo
import com.urbanairship.android.layout.ui.LayoutViewModel
import com.urbanairship.android.layout.util.Factory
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

/**
 * An auto-length `scroll_layout` in a bounded stack gives up room along its scroll axis, so its
 * siblings keep their own lengths and the scroll takes what they leave.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
public class LinearLayoutScrollShrinkTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val testDispatcher = StandardTestDispatcher()
    private val testScope = TestScope(testDispatcher)

    private val mockEnv: ModelEnvironment = mockk(relaxed = true) {
        every { layoutEvents } returns emptyFlow()
        every { modelScope } returns testScope
        every { layoutState } returns mockk(relaxed = true) {
            every { pager } returns null
            every { videoControl } returns null
        }
    }
    private val viewEnv: ViewEnvironment = mockk(relaxed = true) {
        every { isIgnoringSafeAreas } returns false
        every { webChromeClientFactory() } returns Factory { WebChromeClient() }
    }

    @Before
    public fun setUp() {
        Dispatchers.setMain(testDispatcher)
        every { mockEnv.withState(any()) } returns mockEnv
    }

    @After
    public fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    public fun aVerticalScrollShrinksSoTheItemsAfterItStayInABoundedColumn() {
        val stack = build(
            direction = "vertical",
            items = listOf(
                fixed(width = "100%", height = "$HEADER"),
                scroll("vertical", width = "100%", height = "auto", content = fixed("100%", "$CONTENT")),
                fixed(width = "100%", height = "$FOOTER")
            )
        )

        measureAndLayout(stack, exactly(WIDTH), atMost(BOUND))

        val (header, scroll, footer) = stackChildren(stack)
        assertEquals(BOUND, stack.measuredHeight)
        assertEquals(HEADER, header.height)
        assertEquals(BOUND - HEADER - FOOTER, scroll.height)
        assertEquals(FOOTER, footer.height)
        assertEquals(BOUND, footer.bottom)
    }

    @Test
    public fun aHorizontalScrollShrinksSoTheItemsAfterItStayInABoundedRow() {
        val stack = build(
            direction = "horizontal",
            items = listOf(
                fixed(width = "$HEADER", height = "100%"),
                scroll("horizontal", width = "auto", height = "100%", content = fixed("$CONTENT", "100%")),
                fixed(width = "$FOOTER", height = "100%")
            )
        )

        measureAndLayout(stack, atMost(BOUND), exactly(WIDTH))

        val (header, scroll, footer) = stackChildren(stack)
        assertEquals(BOUND, stack.measuredWidth)
        assertEquals(HEADER, header.width)
        assertEquals(BOUND - HEADER - FOOTER, scroll.width)
        assertEquals(FOOTER, footer.width)
        assertEquals(BOUND, footer.right)
    }

    @Test
    public fun aHorizontalScrollKeepsItsHeightInABoundedColumn() {
        val stack = build(
            direction = "vertical",
            items = listOf(
                scroll("horizontal", width = "100%", height = "auto", content = fixed("$CONTENT", "$FOOTER")),
                fixed(width = "100%", height = "${BOUND - FOOTER / 2}")
            )
        )

        measureAndLayout(stack, exactly(WIDTH), atMost(BOUND))

        val (scroll) = stackChildren(stack)
        assertEquals(FOOTER, scroll.height)
    }

    @Test
    public fun aGridHoldingAHorizontalScrollKeepsItsHeightInABoundedColumn() {
        val stack = build(
            direction = "vertical",
            items = listOf(
                wrapped(grid(scroll("horizontal", width = "100%", height = "auto", content = fixed("$CONTENT", "$FOOTER")))),
                fixed(width = "100%", height = "${BOUND - FOOTER / 2}")
            )
        )

        // Measured only: laying a grid out publishes its state, which the mocked environment can't hold.
        stack.measure(exactly(WIDTH), atMost(BOUND))

        val (grid) = stackChildren(stack)
        assertEquals(FOOTER, grid.measuredHeight)
    }

    @Test
    public fun aButtonHoldingAHorizontalScrollKeepsItsHeightInABoundedColumn() {
        val button = """
            {"type": "button_layout", "identifier": "button",
             "view": {"type": "scroll_layout", "direction": "horizontal",
                      "view": {"type": "linear_layout", "direction": "vertical", "items": [${fixed("$CONTENT", "$FOOTER")}]}}}
        """.trimIndent()
        val stack = build(
            direction = "vertical",
            items = listOf(
                wrapped(button),
                fixed(width = "100%", height = "${BOUND - FOOTER / 2}")
            )
        )

        measureAndLayout(stack, exactly(WIDTH), atMost(BOUND))

        val (wrapper) = stackChildren(stack)
        assertEquals(FOOTER, wrapper.height)
    }

    @Test
    public fun aButtonHoldingAStackWithAHorizontalScrollKeepsItsHeightInABoundedColumn() {
        val scroll = scroll("horizontal", width = "100%", height = "auto", content = fixed("$CONTENT", "$FOOTER"))
        val button = """
            {"type": "button_layout", "identifier": "button",
             "view": {"type": "linear_layout", "direction": "vertical", "items": [$scroll]}}
        """.trimIndent()
        val stack = build(
            direction = "vertical",
            items = listOf(
                wrapped(button),
                fixed(width = "100%", height = "${BOUND - FOOTER / 2}")
            )
        )

        measureAndLayout(stack, exactly(WIDTH), atMost(BOUND))

        val (wrapper) = stackChildren(stack)
        assertEquals(FOOTER, wrapper.height)
    }

    @Test
    public fun aButtonHoldingAListOfAVerticalScrollShrinksInABoundedColumn() {
        val scroll = scroll("vertical", width = "100%", height = "auto", content = fixed("100%", "$CONTENT"))
            .replaceFirst("{", """{"accessibility_role": {"type": "list_item"}, """)
        val button = """
            {"type": "button_layout", "identifier": "button",
             "view": {"type": "linear_layout", "direction": "vertical", "accessibility_role": {"type": "list_view"},
                      "items": [$scroll]}}
        """.trimIndent()
        val stack = build(
            direction = "vertical",
            items = listOf(
                wrapped(button),
                fixed(width = "100%", height = "$FOOTER")
            )
        )

        measureAndLayout(stack, exactly(WIDTH), atMost(BOUND))

        val (wrapper, footer) = stackChildren(stack)
        assertEquals(BOUND - FOOTER, wrapper.height)
        assertEquals(BOUND, footer.bottom)
    }

    private fun grid(item: String): String = """
        {"type": "grid_layout", "identifier": "grid",
         "config": {"columns": {"type": "fixed", "count": 1}},
         "items": [$item]}
    """.trimIndent()

    private fun wrapped(view: String): String = """
        {"size": {"width": "100%", "height": "auto"}, "view": $view}
    """.trimIndent()

    private fun build(direction: String, items: List<String>): LinearLayoutView {
        val json = """
            {"type": "linear_layout", "direction": "$direction", "items": [${items.joinToString()}]}
        """.trimIndent()
        val info = ViewInfo.viewInfoFromJson(JsonValue.parseString(json).requireMap())
        return LayoutViewModel().getOrCreateModel(info, mockEnv)
            .createView(context, viewEnv, null) as LinearLayoutView
    }

    private fun fixed(width: String, height: String): String = """
        {"size": {"width": ${length(width)}, "height": ${length(height)}},
         "view": {"type": "linear_layout", "direction": "vertical", "items": []}}
    """.trimIndent()

    private fun scroll(direction: String, width: String, height: String, content: String): String = """
        {"size": {"width": ${length(width)}, "height": ${length(height)}},
         "view": {"type": "scroll_layout", "direction": "$direction",
                  "view": {"type": "linear_layout", "direction": "vertical", "items": [$content]}}}
    """.trimIndent()

    private fun length(value: String): String =
        if (value.endsWith("%") || value == "auto") "\"$value\"" else value

    private fun stackChildren(stack: LinearLayoutView): List<View> =
        (0 until stack.childCount).map { stack.getChildAt(it) }

    private fun measureAndLayout(view: View, widthSpec: Int, heightSpec: Int) {
        view.measure(widthSpec, heightSpec)
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
    }

    private fun exactly(size: Int) = MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY)
    private fun atMost(size: Int) = MeasureSpec.makeMeasureSpec(size, MeasureSpec.AT_MOST)

    private companion object {
        private const val WIDTH = 400
        private const val BOUND = 500
        private const val HEADER = 40
        private const val FOOTER = 32
        private const val CONTENT = 2000
    }
}
