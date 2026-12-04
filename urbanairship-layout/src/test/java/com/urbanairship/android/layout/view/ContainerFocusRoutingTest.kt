/* Copyright Airship and Contributors */
package com.urbanairship.android.layout.view

import android.app.Activity
import android.graphics.Rect
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ScrollView
import androidx.core.widget.NestedScrollView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.platform.app.InstrumentationRegistry
import com.urbanairship.Airship
import com.urbanairship.android.layout.AirshipCustomViewManager
import com.urbanairship.android.layout.EmbeddedPresentation
import com.urbanairship.android.layout.ModalPresentation
import com.urbanairship.android.layout.environment.LayoutState
import com.urbanairship.android.layout.environment.ModelEnvironment
import com.urbanairship.android.layout.environment.ViewEnvironment
import com.urbanairship.android.layout.info.LayoutInfo
import com.urbanairship.android.layout.info.ViewInfo
import com.urbanairship.android.layout.ui.LayoutViewModel
import com.urbanairship.android.layout.ui.ThomasEmbeddedView
import com.urbanairship.android.layout.util.TestActivityRule
import com.urbanairship.images.ImageLoader
import com.urbanairship.json.JsonValue
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import java.time.Duration
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Checks [ContainerFocusRouting]'s target rule, and walks every arrow key from every control of real
 * scenes with routing on and off.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w320dp-h470dp-mdpi")
public class ContainerFocusRoutingTest {

    @get:Rule
    internal val activities = TestActivityRule()

    private val testDispatcher = StandardTestDispatcher()
    private val viewEnv: ViewEnvironment = mockk(relaxed = true) {
        every { isIgnoringSafeAreas } returns false
        every { imageCache() } returns null
    }
    private lateinit var activity: Activity

    @Before
    public fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher(testDispatcher.scheduler))
        mockkObject(Airship)
        every { Airship.imageLoader } returns mockk<ImageLoader>(relaxed = true)
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
    }

    @After
    public fun tearDown() {
        unmockkObject(Airship)
        Dispatchers.resetMain()
    }

    private val big = Rect(0, 0, 400, 300)
    private val closeAtTopEnd = Rect(320, 0, 400, 60)

    @Test
    public fun testAnItemDrawnInsideAnotherIsReachedByMovingTowardIt() {
        val frames = mapOf(0 to big, 1 to closeAtTopEnd)
        assertEquals(1, ContainerFocusRouting.target(0, View.FOCUS_UP, frames))
        assertEquals(1, ContainerFocusRouting.target(0, View.FOCUS_RIGHT, frames))
    }

    @Test
    public fun testNoMoveAwayFromTheOverlappingItemIsRouted() {
        val frames = mapOf(0 to big, 1 to closeAtTopEnd)
        assertNull(ContainerFocusRouting.target(0, View.FOCUS_DOWN, frames))
        assertNull(ContainerFocusRouting.target(0, View.FOCUS_LEFT, frames))
    }

    @Test
    public fun testTheOverlappingItemRoutesBackToTheItemBeneathIt() {
        val frames = mapOf(0 to big, 1 to closeAtTopEnd)
        assertEquals(0, ContainerFocusRouting.target(1, View.FOCUS_DOWN, frames))
        assertEquals(0, ContainerFocusRouting.target(1, View.FOCUS_LEFT, frames))
        assertNull(ContainerFocusRouting.target(1, View.FOCUS_UP, frames))
        assertNull(ContainerFocusRouting.target(1, View.FOCUS_RIGHT, frames))
    }

    @Test
    public fun testItemsThatDontOverlapAreLeftToTheSystem() {
        val frames = mapOf(0 to big, 1 to Rect(500, 0, 580, 60))
        assertNull(ContainerFocusRouting.target(0, View.FOCUS_RIGHT, frames))
        assertNull(ContainerFocusRouting.target(1, View.FOCUS_LEFT, frames))
    }

    @Test
    public fun testFramesThatOnlyShareAnEdgeDontOverlap() {
        val frames = mapOf(0 to big, 1 to Rect(400, 0, 480, 60))
        assertNull(ContainerFocusRouting.target(0, View.FOCUS_RIGHT, frames))
    }

    @Test
    public fun testTheNearestQualifyingItemWins() {
        val nearer = Rect(300, 20, 380, 80)
        val farther = Rect(340, 0, 400, 40)
        assertEquals(2, ContainerFocusRouting.target(0, View.FOCUS_UP, mapOf(0 to big, 1 to farther, 2 to nearer)))
    }

    @Test
    public fun testEquallyNearItemsResolveToTheOneDrawnOnTop() {
        val frames = mapOf(0 to big, 1 to closeAtTopEnd, 2 to Rect(closeAtTopEnd))
        assertEquals(2, ContainerFocusRouting.target(0, View.FOCUS_UP, frames))
    }

    @Test
    public fun testAnItemWithNoFrameRoutesNowhere() {
        assertNull(ContainerFocusRouting.target(0, View.FOCUS_UP, mapOf(1 to closeAtTopEnd)))
    }

    @Test
    public fun testFocusableControlClassification() {
        fun info(json: String) = ViewInfo.viewInfoFromJson(JsonValue.parseString(json).requireMap())
        assertFalse(info(label("x")).containsFocusableControl)
        assertTrue(info(labelButton("b")).containsFocusableControl)
        assertFalse(info("""{"type": "container", "items": [${item("center", "center", SMALL, label("x"))}]}""").containsFocusableControl)
        val linear = """{"type": "linear_layout", "direction": "vertical", "items": [{"size": $SMALL, "view": ${labelButton("b")}}]}"""
        assertTrue(info("""{"type": "container", "items": [${item("center", "center", SMALL, linear)}]}""").containsFocusableControl)
        assertFalse(info(VIDEO).containsFocusableControl)
        assertTrue(info(CUSTOM).containsFocusableControl)
        assertTrue(info(async(label("x"))).containsFocusableControl)
    }

    @Test
    public fun testCloseOverACustomViewIsReachedBothWays() {
        AirshipCustomViewManager.register("full") { _ -> View(activity).apply { isFocusable = true } }
        try {
            val root = show("""{"type": "container", "items": [${item("center", "center", FULL, CUSTOM)}, $CLOSE]}""")
            val close = root.find<LabelButtonView>()
            val custom = root.findAll<View>().single { it.parent is CustomView }

            assertSame(close, root.press(custom, View.FOCUS_UP))
            assertSame(custom, root.press(close, View.FOCUS_DOWN))
        } finally {
            AirshipCustomViewManager.unregister("full")
        }
    }

    @Test
    public fun testCloseOverAnAsyncViewsPlaceholderIsReachedBothWays() {
        every { Airship.runtimeConfig } returns mockk(relaxed = true)
        val root = show("""
            {"type": "container", "items": [${item("center", "center", FULL, async(wrapper("background")))}, $CLOSE]}
        """)
        val button = root.find<ButtonLayoutView>()
        val close = root.find<LabelButtonView>()

        assertSame(close, root.press(button, View.FOCUS_UP))
        assertSame(button, root.press(close, View.FOCUS_DOWN))
    }

    @Test
    public fun testCloseOverAFullSizeButtonIsReachedBothWays() {
        val root = show(CLOSE_OVER_BUTTON)
        val button = root.find<ButtonLayoutView>()
        val close = root.find<LabelButtonView>()

        assertSame(close, root.press(button, View.FOCUS_UP))
        assertSame(close, root.press(button, View.FOCUS_RIGHT))
        assertSame(button, root.press(close, View.FOCUS_DOWN))
        assertSame(button, root.press(close, View.FOCUS_LEFT))
    }

    @Test
    public fun testAButtonHoldingAFieldIsEnteredWithDownAndLeftWithUp() {
        val root = show(FIELD_IN_BUTTON)
        val button = root.find<ButtonLayoutView>()
        val field = root.find<EditText>()

        assertSame(field, root.press(button, View.FOCUS_DOWN))
        assertSame(button, root.press(field, View.FOCUS_UP))
        for (direction in listOf(View.FOCUS_UP, View.FOCUS_LEFT, View.FOCUS_RIGHT)) {
            assertSame(button, root.press(button, direction))
        }
    }

    @Test
    public fun testACloseOverAButtonHoldingAFieldReachesBoth() {
        val root = show(CLOSE_OVER_FIELD)
        val button = root.find<ButtonLayoutView>()
        val field = root.find<EditText>()
        val close = root.find<LabelButtonView>()

        assertSame(close, root.press(button, View.FOCUS_UP))
        assertSame(button, root.press(close, View.FOCUS_UP))
        assertSame(field, root.press(close, View.FOCUS_DOWN))
    }

    @Test
    public fun testAContainerRoleButtonWithNoDescriptionIsFocusableUntilAScreenReaderRuns() {
        val root = show(FIELD_IN_BUTTON.replace(""""identifier": "background"""", """"identifier": "background", "accessibility_role": {"type": "container"}"""))
        val button = root.findAll<ButtonLayoutView>(focusableOnly = false).single()
        val field = root.find<EditText>()

        assertTrue(button.isFocusable)
        assertSame(field, root.press(button, View.FOCUS_DOWN))
        assertSame(button, root.press(field, View.FOCUS_UP))

        val accessibility = shadowOf(activity.getSystemService(AccessibilityManager::class.java))
        accessibility.setTouchExplorationEnabled(true)
        assertFalse(button.isFocusable)

        accessibility.setTouchExplorationEnabled(false)
        assertTrue(button.isFocusable)
    }

    @Test
    public fun testFocusingAControlThatScrollsItsOwnContentDoesNotTurnThePageBack() {
        // A centred single-line EditText scrolls its text by about half a million pixels; 200 leaves it part on the page.
        for (scrolled in listOf(200, 500_000)) {
            val root = show(SCREEN_ACTION_PAGES)
            root.press(root.find<ButtonLayoutView>(), View.FOCUS_RIGHT)
            repeat(20) { settle() }
            assertEquals(1, root.displayedPage())

            val control = root.findAll<LabelButtonView>().single { it.width > 40 }
            control.scrollTo(scrolled, 0)
            control.requestFocus()
            repeat(20) { settle() }

            assertSame(control, root.findFocus())
            assertEquals("scrolled $scrolled", 1, root.displayedPage())
        }
    }

    @Test
    public fun testAWrappingButtonInAGridIsReachedFromEverySide() {
        val root = show(GRID)
        val wrapper = root.find<ButtonLayoutView>()
        val (x, y) = wrapper.locationOnScreen()
        val buttons = root.findAll<LabelButtonView>().associateBy { it.locationOnScreen().toList() }
        val above = buttons.getValue(listOf(x, y - 100))
        val beside = buttons.getValue(listOf(x + wrapper.width, y))
        val inner = buttons.values.single { it.width == 40 }

        assertSame(wrapper, root.press(above, View.FOCUS_DOWN))
        assertSame(above, root.press(wrapper, View.FOCUS_UP))
        assertSame(inner, root.press(wrapper, View.FOCUS_DOWN))
        assertSame(wrapper, root.press(inner, View.FOCUS_UP))
        assertSame(beside, root.press(wrapper, View.FOCUS_RIGHT))
        assertSame(wrapper, root.press(beside, View.FOCUS_LEFT))
    }

    @Test
    public fun testDownFromAButtonWrappingTextThatDoesNotScrollStaysPut() {
        val root = show("""
            {"type": "container", "items": [
              ${item("center", "center", FULL, """{"type": "button_layout", "identifier": "background", "view":
                  {"type": "scroll_layout", "direction": "vertical", "view": ${label("text")}}}""")},
              $CLOSE
            ]}
        """)
        val button = root.find<ButtonLayoutView>()

        assertSame(button, root.press(button, View.FOCUS_DOWN))
    }

    @Test
    public fun testWrappingButtonsStackedInAScrollAreWalkedInOrder() {
        val cards = (1..5).joinToString(",") {
            """{"size": {"width": "100%", "height": 150}, "view": ${wrapper("card$it", item("center", "center", SMALL, labelButton("in$it")))}}"""
        }
        val root = show("""{"type": "scroll_layout", "direction": "vertical", "view":
            {"type": "linear_layout", "direction": "vertical", "items": [$cards]}}""")
        val wrappers = root.findAll<ButtonLayoutView>()
        val inners = root.findAll<LabelButtonView>()
        val order = wrappers.zip(inners).flatMap { (wrapper, inner) -> listOf(wrapper, inner) }

        wrappers.first().requestFocus()
        settle()
        val down = order.drop(1).map { root.key(KeyEvent.KEYCODE_DPAD_DOWN); root.findFocus() }
        assertEquals(order.drop(1), down)

        val up = order.dropLast(1).map { root.key(KeyEvent.KEYCODE_DPAD_UP); root.findFocus() }
        assertEquals(order.dropLast(1).reversed(), up)
    }

    @Test
    public fun testASingleLineFieldIsPlacedAtItsBoundsForFocusSearch() {
        val root = show(FIELD_IN_BUTTON)
        val field = root.find<EditText>()

        field.scrollTo(500_000, 0)

        val placed = Rect().also {
            field.getFocusedRect(it)
            root.offsetDescendantRectToMyCoords(field, it)
        }
        val bounds = Rect(field.left, field.top, field.right, field.bottom)
            .also { root.offsetDescendantRectToMyCoords(field.parent as View, it) }

        assertEquals(bounds, placed)
        assertSame(root.find<ButtonLayoutView>(), root.press(field, View.FOCUS_UP))
    }

    @Test
    public fun testButtonsNestedThreeDeepAreWalkedInAndOut() {
        val root = show(NESTED_THREE)
        val (outer, card) = root.findAll<ButtonLayoutView>().sortedByDescending { it.height }
        val close = root.find<LabelButtonView>()

        assertSame(card, root.press(outer, View.FOCUS_DOWN))
        assertSame(close, root.press(card, View.FOCUS_DOWN))
        assertSame(card, root.press(close, View.FOCUS_UP))
        assertSame(outer, root.press(card, View.FOCUS_UP))
        assertSame(outer, root.press(outer, View.FOCUS_UP))
    }

    @Test
    public fun testControlsOverAPageAreReachedFromThePage() {
        val root = show(CONTROLS_OVER_PAGE)
        val page = root.find<ButtonLayoutView>()
        val (play, mute) = root.findAll<LabelButtonView>().sortedBy { it.locationOnScreen()[0] }

        assertSame(mute, root.press(page, View.FOCUS_DOWN))
        assertSame(page, root.press(play, View.FOCUS_UP))
        assertSame(page, root.press(mute, View.FOCUS_UP))
        assertSame(mute, root.press(play, View.FOCUS_RIGHT))
    }

    @Test
    public fun testAPagersPageAndTheCloseOverItReachEachOtherAndRightStillPages() {
        val root = show(CLOSE_OVER_PAGER)
        val close = root.findAll<LabelButtonView>().single { it.width == 40 }
        val first = root.findAll<LabelButtonView>().single { it !== close }

        assertSame(close, root.press(first, View.FOCUS_UP))
        assertSame(first, root.press(close, View.FOCUS_DOWN))

        root.press(first, View.FOCUS_RIGHT)
        assertEquals(1, root.displayedPage())
    }

    @Test
    public fun testCloseOverAScrollOfButtonsIsReachedBothWays() {
        val root = show(CLOSE_OVER_SCROLLING_BUTTONS)
        val close = root.findAll<LabelButtonView>().single { it.width == 40 }
        val rows = root.findAll<LabelButtonView>().filter { it !== close }

        assertTrue(root.press(close, View.FOCUS_DOWN) in rows)
        assertSame(close, root.press(rows.minBy { it.locationOnScreen()[1] }, View.FOCUS_UP))
    }

    @Test
    public fun testCloseOverAScrollWithNoControlsIsLeftAsItWas() {
        val root = show(CLOSE_OVER_SCROLL)
        assertEquals(root.focusGraph(routing = false), root.focusGraph(routing = true))
    }

    @Test
    public fun testUpInAScrolledTallWrapperScrollsRatherThanJumpingToTheCloseOffScreen() {
        val root = show(TALL_SCROLLING_WRAPPER)
        val wrapper = root.find<ButtonLayoutView>()
        val close = root.find<LabelButtonView>()
        val scroll = root.findAll<NestedScrollView>(focusableOnly = false).single()

        wrapper.requestFocus()
        repeat(3) { root.key(KeyEvent.KEYCODE_DPAD_DOWN) }
        val scrolled = scroll.scrollY
        assertTrue("scrolled down: $scrolled", scrolled > 470)

        root.key(KeyEvent.KEYCODE_DPAD_UP)
        assertSame(wrapper, root.findFocus())
        assertTrue("scrolled back up a step: ${scroll.scrollY}", scroll.scrollY in 1 until scrolled)

        repeat(10) { root.key(KeyEvent.KEYCODE_DPAD_UP) }
        assertSame(close, root.findFocus())
    }

    @Test
    public fun testDownWithNothingToRouteToScrollsAHostScrollView() {
        assertDownScrollsTheHost(routing = true)
    }

    @Test
    public fun testDownScrollsAHostScrollViewWithoutRouting() {
        assertDownScrollsTheHost(routing = false)
    }

    private fun assertDownScrollsTheHost(routing: Boolean) {
        val (scene, host) = embeddedInHostScroll()
        scene.setRouting(routing)
        val button = scene.find<ButtonLayoutView>()
        button.requestFocus()
        scene.key(KeyEvent.KEYCODE_DPAD_DOWN)
        assertSame(button, scene.findFocus())
        assertTrue("scrolled the host: ${host.scrollY}", host.scrollY > 0)
    }

    @Test
    public fun testDownFromTheCloseInAHostScrollViewMovesToTheButtonUnderIt() {
        val (scene, host) = embeddedInHostScroll()
        val close = scene.find<LabelButtonView>()
        close.requestFocus()
        scene.key(KeyEvent.KEYCODE_DPAD_DOWN)
        assertSame(scene.find<ButtonLayoutView>(), scene.findFocus())
        assertEquals(0, host.scrollY)
    }

    @Test
    public fun testTouchModeRoutesNothing() {
        for (touchMode in listOf(false, true)) {
            InstrumentationRegistry.getInstrumentation().setInTouchMode(touchMode)
            val root = show(CLOSE_OVER_BUTTON)
            // Focusable in touch mode, so the button is there to route to either way.
            val button = root.find<ButtonLayoutView>().apply { isFocusableInTouchMode = true }
            val close = root.find<LabelButtonView>().apply { isFocusableInTouchMode = true }
            close.requestFocus()
            assertEquals(touchMode, root.isInTouchMode)

            val container = root.findAll<ContainerLayoutView>(focusableOnly = false).first()
            val routed = container.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN))
            assertEquals(!touchMode, routed)
            assertSame(if (touchMode) close else button, root.findFocus())
        }
    }

    @Test
    public fun testAnArrowWithAModifierHeldRoutesNothing() {
        val root = show(CLOSE_OVER_BUTTON)
        val button = root.find<ButtonLayoutView>()
        button.requestFocus()
        settle()

        val container = root.findAll<ContainerLayoutView>(focusableOnly = false).first()
        val shiftUp = KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_UP, 0, KeyEvent.META_SHIFT_ON)
        assertFalse(container.dispatchKeyEvent(shiftUp))
        assertSame(button, root.findFocus())
    }

    @Test
    public fun testEveryControlReachesEveryOtherInTheSupportedShapes() {
        for ((name, json) in SUPPORTED_SHAPES) {
            val graph = show(json).focusGraph(routing = true)
            for (start in graph.keys) {
                assertEquals("$name from ${start.describe()}", graph.keys, graph.reachableFrom(start))
            }
        }
    }

    @Test
    public fun testNothingReachedWithWrappingButtonsAtTheirBoundsIsLost() {
        // Not the random layouts: sibling wrapping buttons that overlap each other hide one another's top edges.
        for ((name, json) in SUPPORTED_SHAPES) assertKeepsWhatPlainBoundsReach(name, show(json))
    }

    /** Checks nothing reachable with wrapping buttons placed at their bounds and no routing is lost with both on. */
    private fun assertKeepsWhatPlainBoundsReach(name: String, root: ViewGroup) {
        val wrappers = root.findAll<ButtonLayoutView>(focusableOnly = false)
        wrappers.forEach { it.placesFocusOnTopEdge = false }
        val before = root.focusGraph(routing = false)
        wrappers.forEach { it.placesFocusOnTopEdge = true }
        val after = root.focusGraph(routing = true)

        for (start in before.keys) {
            val lost = before.reachableFrom(start) - after.reachableFrom(start)
            assertTrue("$name lost ${lost.map { it.describe() }} from ${start.describe()}", lost.isEmpty())
        }
    }

    @Test
    public fun testTheSupportedShapesKeepEverythingReachedWithoutRouting() {
        for ((name, json) in SUPPORTED_SHAPES) assertKeepsReachability(name, show(json))
    }

    @Test
    public fun testRandomLayoutsKeepEverythingReachedWithoutRouting() {
        for (seed in 0 until FUZZ_LAYOUTS) {
            assertKeepsReachability("seed $seed", show(randomLayout(Random(seed))))
        }
    }

    /**
     * Checks nothing reachable without routing is lost with it, and holding an arrow never visits a
     * control twice, other than a button that wraps controls: Up alternates between it and a control
     * drawn over its top.
     */
    private fun assertKeepsReachability(name: String, root: ViewGroup) {
        val before = root.focusGraph(routing = false)
        val after = root.focusGraph(routing = true)
        assertEquals(name, before.keys, after.keys)

        for (start in before.keys) {
            val lost = before.reachableFrom(start) - after.reachableFrom(start)
            assertTrue("$name lost ${lost.map { it.describe() }} from ${start.describe()}", lost.isEmpty())

            for (direction in ARROWS) {
                val visited = mutableListOf(start)
                var at = start
                while (true) {
                    at = after.getValue(at)[direction] ?: break
                    if (at in visited) {
                        val loop = visited.drop(visited.indexOf(at))
                        assertTrue(
                            "$name holding $direction revisits: ${(visited + at).map { it.describe() }}",
                            direction == View.FOCUS_UP && loop.any { it is ButtonLayoutView && it.getChildAt(0).hasFocusable() }
                        )
                        break
                    }
                    visited += at
                }
            }
        }
    }

    /** Returns where each arrow moves focus from each control, or null where it stays. */
    private fun ViewGroup.focusGraph(routing: Boolean): Map<View, Map<Int, View?>> {
        setRouting(routing)
        return findAll<View>().associateWith { from ->
            ARROWS.associateWith { direction -> press(from, direction).takeIf { it !== from } }
        }
    }

    private fun ViewGroup.setRouting(routing: Boolean) {
        findAll<ContainerLayoutView>(focusableOnly = false).forEach { it.routesFocus = routing }
    }

    private fun Map<View, Map<Int, View?>>.reachableFrom(start: View): Set<View> {
        val seen = mutableSetOf(start)
        val queue = ArrayDeque(listOf(start))
        while (queue.isNotEmpty()) {
            getValue(queue.removeFirst()).values.filterNotNull().filter(seen::add).forEach(queue::addLast)
        }
        return seen
    }

    /** Focuses [from], presses the arrow for [direction] and returns what has focus. */
    private fun ViewGroup.press(from: View, direction: Int): View? {
        from.requestFocus()
        settle()
        key(KEY_CODES.getValue(direction))
        return findFocus()
    }

    /** Sends a press and release through the window's decor view, and moves focus as `ViewRootImpl` does when the press is unhandled. */
    private fun ViewGroup.key(keyCode: Int) {
        val decor = rootView
        if (!decor.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))) {
            val direction = KEY_CODES.entries.single { it.value == keyCode }.key
            decor.findFocus()?.focusSearch(direction)?.requestFocus(direction)
        }
        decor.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        settle()
    }

    /** Shows [json] full screen in a real modal scene and returns the scene's root view. */
    private fun show(json: String): ViewGroup {
        val layout = LayoutInfo(JsonValue.parseString(modal(json)).optMap())
        activity = activities.start()
        val model = LayoutViewModel().getOrCreateModel(layout.view, environment(layout))
        val view = ModalView(activity, model, layout.presentation as ModalPresentation, viewEnv)
        activity.setContentView(view, FrameLayout.LayoutParams(320, 470))
        settle()
        return view
    }

    /** Shows a scene taller than the screen in a host [ScrollView] the height of the screen. */
    private fun embeddedInHostScroll(): Pair<ViewGroup, ScrollView> {
        val layout = LayoutInfo(JsonValue.parseString(EMBEDDED_TALL).optMap())
        activity = activities.start()
        val model = LayoutViewModel().getOrCreateModel(layout.view, environment(layout))
        val scene = ThomasEmbeddedView(activity, model, layout.presentation as EmbeddedPresentation, viewEnv, fillWidth = true)
        val host = ScrollView(activity).apply {
            addView(scene, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        activity.setContentView(host, FrameLayout.LayoutParams(320, 470))
        settle()
        return scene to host
    }

    private fun environment(layout: LayoutInfo) = ModelEnvironment(
        layoutState = LayoutState.EMPTY,
        reporter = mockk(relaxUnitFun = true),
        actionsRunner = mockk(relaxUnitFun = true),
        displayTimer = mockk(relaxed = true),
        modelScope = TestScope(testDispatcher),
        environmentConditions = layout.environmentConditions,
        selectsOnEnvironmentConditions = layout.selectsOnEnvironmentConditions
    )

    private fun settle() {
        repeat(3) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            testDispatcher.scheduler.advanceUntilIdle()
        }
    }

    private fun ViewGroup.displayedPage(): Int =
        findAll<RecyclerView>(focusableOnly = false).single()
            .let { (it.layoutManager as LinearLayoutManager).findFirstCompletelyVisibleItemPosition() }

    private inline fun <reified T : View> ViewGroup.find(): T = findAll<T>().single()

    private inline fun <reified T : View> ViewGroup.findAll(focusableOnly: Boolean = true): List<T> =
        if (focusableOnly) {
            ArrayList<View>().also { addFocusables(it, View.FOCUS_DOWN, View.FOCUSABLES_ALL) }.filterIsInstance<T>()
        } else {
            descendants().filterIsInstance<T>().toList()
        }

    private fun View.descendants(): Sequence<View> = sequence {
        yield(this@descendants)
        if (this@descendants is ViewGroup) (0 until childCount).forEach { yieldAll(getChildAt(it).descendants()) }
    }

    private fun View.locationOnScreen(): IntArray = IntArray(2).also(::getLocationInWindow)

    private fun View.describe(): String {
        val at = locationOnScreen()
        return "${javaClass.simpleName}(${at[0]},${at[1]} ${width}x$height)"
    }

    private companion object {
        private const val FUZZ_LAYOUTS = 60

        private val ARROWS = listOf(View.FOCUS_UP, View.FOCUS_DOWN, View.FOCUS_LEFT, View.FOCUS_RIGHT)

        private val KEY_CODES = mapOf(
            View.FOCUS_UP to KeyEvent.KEYCODE_DPAD_UP,
            View.FOCUS_DOWN to KeyEvent.KEYCODE_DPAD_DOWN,
            View.FOCUS_LEFT to KeyEvent.KEYCODE_DPAD_LEFT,
            View.FOCUS_RIGHT to KeyEvent.KEYCODE_DPAD_RIGHT
        )

        private fun modal(view: String) = """
            {"version": 1,
             "presentation": {"type": "modal", "default_placement": {"size": {"width": "100%", "height": "100%"}}},
             "view": $view}
        """

        /** Returns a container of up to three items, each a small button or a button_layout of more. */
        private fun randomLayout(random: Random): String {
            var next = 0
            fun item(depth: Int): String {
                val id = "v${next++}"
                val horizontal = listOf("start", "center", "end").random(random)
                val vertical = listOf("top", "center", "bottom").random(random)
                val nested = depth < 3 && random.nextInt(3) > 0
                val size = if (nested) {
                    val width = 40 + random.nextInt(61)
                    val height = 30 + random.nextInt(71)
                    """{"width": "$width%", "height": "$height%"}"""
                } else {
                    val width = 30 + random.nextInt(60)
                    """{"width": $width, "height": 40}"""
                }
                val view = if (nested) {
                    val items = List(1 + random.nextInt(3)) { item(depth + 1) }.joinToString(",")
                    """{"type": "button_layout", "identifier": "$id", "view": {"type": "container", "items": [$items]}}"""
                } else {
                    labelButton(id)
                }
                return """{"position": {"horizontal": "$horizontal", "vertical": "$vertical"}, "size": $size, "view": $view}"""
            }
            val items = List(1 + random.nextInt(3)) { item(0) }.joinToString(",")
            return """{"type": "container", "items": [$items]}"""
        }

        private fun label(text: String): String = """
            {"type": "label", "text": "$text",
             "text_appearance": {"font_size": 14, "color": {"default": {"type": "hex", "hex": "#000000", "alpha": 1}}}}
        """

        private fun labelButton(id: String): String =
            """{"type": "label_button", "identifier": "$id", "label": ${label(id)}}"""

        private fun item(horizontal: String, vertical: String, size: String, view: String, margin: String = "{}") =
            """{"position": {"horizontal": "$horizontal", "vertical": "$vertical"}, "size": $size, "margin": $margin, "view": $view}"""

        private fun wrapper(id: String, vararg items: String) =
            """{"type": "button_layout", "identifier": "$id", "view": {"type": "container", "items": [${items.joinToString(",")}]}}"""

        private fun page(id: String, view: String) = """{"identifier": "$id", "view": $view}"""

        private const val FULL = """{"width": "100%", "height": "100%"}"""
        private const val SMALL = """{"width": 40, "height": 40}"""
        private const val ROW = """{"width": "80%", "height": 40}"""

        private val CLOSE = item("end", "top", SMALL, labelButton("close"))

        private val VIDEO = """
            {"type": "media", "media_type": "video", "media_fit": "center_crop", "url": "https://example.com/v.mp4",
             "video": {"aspect_ratio": 1.77, "show_controls": false, "autoplay": false, "muted": true, "loop": false}}
        """

        private const val CUSTOM = """{"type": "custom_view", "name": "full"}"""

        private fun async(placeholder: String) = """
            {"type": "async_view_controller", "identifier": "async", "placeholder": $placeholder,
             "request": {"type": "content", "url": "https://example.com/view.json"}}
        """

        private val CLOSE_OVER_BUTTON = """
            {"type": "container", "items": [${item("center", "center", FULL, wrapper("background"))}, $CLOSE]}
        """

        private val FIELD_IN_BUTTON_ITEM = item("center", "center", FULL, wrapper("background", item("center", "top", ROW, """
            {"type": "text_input", "identifier": "field", "input_type": "text",
             "text_appearance": {"font_size": 14, "color": {"default": {"type": "hex", "hex": "#000000", "alpha": 1}}}}
        """, """{"top": 60}""")))

        private fun form(vararg items: String) = """
            {"type": "form_controller", "identifier": "form", "submit": "submit_event", "view":
              {"type": "container", "items": [${items.joinToString(",")}]}}
        """

        private val FIELD_IN_BUTTON = form(FIELD_IN_BUTTON_ITEM)

        private val CLOSE_OVER_FIELD = form(FIELD_IN_BUTTON_ITEM, CLOSE)

        private val NESTED_THREE = wrapper("outer",
            item("center", "bottom", """{"width": "60%", "height": "45%"}""", wrapper("card", CLOSE)))

        private val CONTROLS_OVER_PAGE = """
            {"type": "container", "items": [
              ${item("center", "center", FULL, wrapper("page"))},
              ${item("start", "top", """{"width": 60, "height": 40}""", labelButton("play"), """{"start": 16, "top": 300}""")},
              ${item("start", "top", """{"width": 60, "height": 40}""", labelButton("mute"), """{"start": 96, "top": 300}""")}
            ]}
        """

        private val SCREEN_ACTION_PAGES = """
            {"type": "pager_controller", "identifier": "pc", "view": {"type": "container", "items": [
              ${item("center", "center", FULL, """
                {"type": "pager", "items": [
                  ${page("p1", wrapper("action1", item("center", "top", ROW, labelButton("first"), """{"top": 45}""")))},
                  ${page("p2", wrapper("action2", item("center", "top", ROW, labelButton("second"), """{"top": 45}""")))}
                ]}
              """)},
              $CLOSE
            ]}}
        """

        private val CLOSE_OVER_PAGER = """
            {"type": "pager_controller", "identifier": "pc", "view": {"type": "container", "items": [
              ${item("center", "center", FULL, """
                {"type": "pager", "items": [
                  ${page("p1", """{"type": "container", "items": [${item("center", "center", ROW, labelButton("first"))}]}""")},
                  ${page("p2", """{"type": "container", "items": [${item("center", "center", ROW, labelButton("second"))}]}""")}
                ]}
              """)},
              $CLOSE
            ]}}
        """

        private val CLOSE_OVER_SCROLLING_BUTTONS = """
            {"type": "container", "items": [
              ${item("center", "center", FULL, """
                {"type": "scroll_layout", "direction": "vertical", "view": {"type": "linear_layout", "direction": "vertical", "items": [
                  ${(1..12).joinToString(",") { """{"size": {"width": "100%", "height": 60}, "view": ${labelButton("row$it")}}""" }}
                ]}}
              """)},
              $CLOSE
            ]}
        """

        private val CLOSE_OVER_SCROLL = """
            {"type": "container", "items": [
              ${item("center", "center", FULL, """
                {"type": "scroll_layout", "direction": "vertical", "view": {
                  "type": "container", "items": [${item("center", "top", """{"width": "100%", "height": 2000}""", """{"type": "empty_view"}""")}]
                }}
              """)},
              $CLOSE
            ]}
        """

        private val TALL_SCROLLING_WRAPPER = """
            {"type": "scroll_layout", "direction": "vertical", "view": {"type": "container", "items": [
              ${item("center", "top", """{"width": "100%", "height": 2000}""", wrapper("tall"))},
              $CLOSE
            ]}}
        """

        private val EMBEDDED_TALL = """
            {"version": 1,
             "presentation": {"type": "embedded", "embedded_id": "home",
               "default_placement": {"size": {"width": "100%", "height": "auto"}}},
             "view": {"type": "linear_layout", "direction": "vertical", "items": [
               {"size": {"width": "100%", "height": 300}, "view": {"type": "container", "items": [
                 ${item("center", "center", FULL, wrapper("background"))}, $CLOSE
               ]}},
               {"size": {"width": "100%", "height": 1500}, "view": {"type": "empty_view"}}
             ]}}
        """

        private fun gridRow(height: Int, start: String, end: String) = """
            {"size": {"width": "100%", "height": $height}, "view": {"type": "linear_layout", "direction": "horizontal", "items": [
              {"size": {"width": "50%", "height": "100%"}, "view": $start},
              {"size": {"width": "50%", "height": "100%"}, "view": $end}
            ]}}
        """

        private val GRID = """
            {"type": "linear_layout", "direction": "vertical", "items": [
              ${gridRow(100, labelButton("x"), labelButton("y"))},
              ${gridRow(200, wrapper("wrapper", item("center", "center", SMALL, labelButton("in"))), labelButton("z"))},
              ${gridRow(100, labelButton("p"), labelButton("q"))}
            ]}
        """

        private val SUPPORTED_SHAPES = mapOf(
            "a wrapping button in a grid" to GRID,
            "close over a full-size button" to CLOSE_OVER_BUTTON,
            "controls over a page" to CONTROLS_OVER_PAGE,
            "wrapper beside a button" to """
                {"type": "container", "items": [
                  ${item("center", "top", """{"width": "100%", "height": "70%"}""", wrapper("wrapper", CLOSE))},
                  ${item("center", "bottom", ROW, labelButton("next"))}
                ]}
            """,
            "close over a button holding a field" to CLOSE_OVER_FIELD,
            "buttons nested three deep" to NESTED_THREE,
            "controls in a wrapper, close over it" to """
                {"type": "container", "items": [
                  ${item("center", "center", FULL, wrapper("wrapper",
                      item("center", "top", ROW, labelButton("field"), """{"top": 60}"""),
                      item("center", "top", ROW, labelButton("submit"), """{"top": 120}""")))},
                  $CLOSE
                ]}
            """
        )
    }
}
