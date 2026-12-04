/* Copyright Airship and Contributors */
package com.urbanairship.android.layout.view

import android.app.Activity
import android.content.pm.ApplicationInfo
import android.graphics.Rect
import android.os.Build
import android.os.Looper
import android.view.DisplayCutout
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.EditText
import android.widget.FrameLayout
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.urbanairship.android.layout.BannerPresentation
import com.urbanairship.android.layout.ModalPresentation
import com.urbanairship.android.layout.environment.LayoutState
import com.urbanairship.android.layout.environment.ModelEnvironment
import com.urbanairship.android.layout.environment.ViewEnvironment
import com.urbanairship.android.layout.info.LayoutInfo
import com.urbanairship.android.layout.property.safeAreaInsets
import com.urbanairship.android.layout.ui.LayoutViewModel
import com.urbanairship.android.layout.ui.ThomasBannerView
import com.urbanairship.android.layout.util.ResourceUtils
import com.urbanairship.android.layout.util.TestActivityRule
import com.urbanairship.android.layout.util.WindowPixels
import com.urbanairship.android.layout.widget.ConstrainedFrameLayout
import com.urbanairship.json.JsonValue
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkObject
import io.mockk.unmockkStatic
import java.time.Duration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor

/**
 * Checks where modal and banner placements put their frame, and what they hand their scene, against
 * the safe-area conformance cases iOS and web run too.
 *
 * Rects are `(x, y, width, height)` in window pixels at density 1; insets are `(left, top, right, bottom)`.
 * Each case prints a `CONFORMANCE` line with what it measured, so a run can be diffed across platforms.
 * The keyboard cases also run at SDK 34, where the IME arrives in dispatched insets as well as the root's.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = PORTRAIT_QUALIFIERS)
public class SafeAreaConformanceTest {

    @get:Rule
    internal val activities = TestActivityRule()

    /** A window and the insets a device reports for it. */
    private data class Window(val width: Int, val height: Int, val bars: Insets, val cutout: Insets = Insets.NONE) {
        val safeArea: Insets get() = Insets.max(bars, cutout)
    }

    /** How the IME reaches a banner. */
    private enum class KeyboardPath {
        /** The host dispatches insets that carry the IME. */
        DISPATCHED,

        /** Only the root insets see the IME, as under `adjustPan` below API 30; a global layout re-applies them. */
        ROOT_ONLY,

        /** The IME is already up when the banner attaches, and nothing dispatches once it is laid out. */
        ATTACHED_WHILE_UP,

        /** The IME is dispatched, then dispatched away again. */
        SHOWN_THEN_HIDDEN
    }

    private class Measured(val frame: Rect, val handed: Insets, val itemOffset: Insets?)

    private val testDispatcher = StandardTestDispatcher()
    private val testScope = TestScope(testDispatcher)
    private val viewEnv: ViewEnvironment = mockk(relaxed = true) {
        every { isIgnoringSafeAreas } returns false
        every { imageCache() } returns null
    }

    private var window = PORTRAIT
    private var rootInsets: WindowInsetsCompat? = null

    @Before
    public fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher(testDispatcher.scheduler))
        mockkObject(ResourceUtils)
        every { ResourceUtils.getWindowPixels(any(), any()) } answers { WindowPixels.of(window.width, window.height, window.safeArea) }
        // A banner reads its insets and the IME from the root insets, whatever was dispatched.
        mockkStatic(ViewCompat::class)
        every { ViewCompat.getRootWindowInsets(any()) } answers { rootInsets }
    }

    @After
    public fun tearDown() {
        unmockkStatic(ViewCompat::class)
        unmockkObject(ResourceUtils)
        Dispatchers.resetMain()
    }

    // Modals

    @Test
    public fun testTheBooleanFalseKeepsAModalInTheSafeArea() {
        checkModal("M1", """$FULL, $CENTRE, "ignore_safe_area": false""", rect(20, 50, 370, 716), Insets.NONE)
    }

    @Test
    public fun testTheBooleanTrueFillsTheWindowAndHandsEveryInset() {
        checkModal("M2", """$FULL, $CENTRE, "ignore_safe_area": true""", rect(0, 0, 400, 800), PORTRAIT.bars)
    }

    @Test
    public fun testAutoOnAFullscreenModalHandsEveryInset() {
        checkModal("M3", """$FULL, $CENTRE, $IN_WINDOW, $AUTO""", rect(0, 0, 400, 800), PORTRAIT.bars)
    }

    @Test
    public fun testAutoOnACentredCardHandsNothing() {
        checkModal("M4", """"size": {"width": "80%", "height": "50%"}, $CENTRE, $IN_WINDOW, $AUTO""", rect(40, 200, 320, 400), Insets.NONE)
    }

    @Test
    public fun testRespectMovesInOnlyTheSideThatCrossesAnInset() {
        checkModal(
            "M5", """"size": {"width": "90%", "height": "90%"}, $CENTRE, $IN_WINDOW, ${all("respect")}""",
            rect(20, 50, 360, 710), Insets.NONE
        )
    }

    @Test
    public fun testMixedModesHandOnlyTheCascadedEdge() {
        checkModal(
            "M6", """$FULL, $CENTRE, $IN_WINDOW, ${perEdge(top = "cascade", bottom = "respect", start = "ignore", end = "respect")}""",
            rect(0, 0, 390, 766), Insets.of(0, 50, 0, 0)
        )
    }

    @Test
    public fun testExplicitCascadeHandsEveryInsetEvenOnEdgesTheFrameDoesNotReach() {
        checkModal("M7", """"size": {"width": "80%", "height": "50%"}, $CENTRE, $IN_WINDOW, ${all("cascade")}""", rect(40, 200, 320, 400), PORTRAIT.bars)
    }

    @Test
    public fun testCascadeInTheSafeAreaHandsNothing() {
        checkModal("M8", """$FULL, $CENTRE, $IN_SAFE_AREA, ${all("cascade")}""", rect(20, 50, 370, 716), Insets.NONE)
    }

    @Test
    public fun testAutoHandsOnlyTheInsetPastTheMargin() {
        checkModal("M9", """$FULL, $CENTRE, $IN_WINDOW, $AUTO, ${margin(top = 10)}""", rect(0, 10, 400, 790), Insets.of(20, 40, 10, 34))
    }

    @Test
    public fun testAMinimumNeverPushesTheFrameIntoARespectedInset() {
        checkModal(
            "M10", """"size": {"width": "80%", "height": "10%", "min_height": "100%"}, $CENTRE, $IN_WINDOW, ${all("respect")}""",
            rect(40, 50, 320, 716), Insets.NONE
        )
    }

    @Test
    public fun testAPercentageMinimumLeavesOutTheMargins() {
        checkModal(
            "M14", """"size": {"width": "100%", "height": "10%", "min_height": "50%"}, $CENTRE, $IN_WINDOW, ${all("ignore")}, ${margin(top = 20, bottom = 20)}""",
            rect(0, 220, 400, 360), Insets.NONE
        )
    }

    @Test
    public fun testAPercentageMaximumLeavesOutTheMargins() {
        checkModal(
            "M15", """"size": {"width": "100%", "height": 300, "max_height": "25%"}, $CENTRE, $IN_WINDOW, ${all("ignore")}, ${margin(top = 20, bottom = 20)}""",
            rect(0, 320, 400, 160), Insets.NONE
        )
    }

    @Test
    public fun testAPercentageMinimumWidthLeavesOutTheMargins() {
        checkModal(
            "M16", """"size": {"width": "10%", "height": 200, "min_width": "50%"}, $CENTRE, $IN_WINDOW, ${all("ignore")}, ${margin(start = 30, end = 10)}""",
            rect(130, 300, 160, 200), Insets.NONE
        )
    }

    @Test
    public fun testAHuggingFrameHandsItsContentTheMinimumLessTheMargins() {
        checkFilledFrame(
            "M17", """"size": {"width": "100%", "height": "auto", "min_height": "50%"}, $CENTRE, $IN_WINDOW, ${all("ignore")}, ${margin(top = 20, bottom = 20)}""",
            rect(0, 220, 400, 360)
        )
    }

    @Test
    public fun testAPercentageMaximumOnAnExactWidthHandsItsContentTheWholeFrame() {
        checkFilledFrame(
            "M20", """"size": {"width": "100%", "height": "auto", "max_width": "50%"}, $CENTRE, $IN_WINDOW, ${all("ignore")}, ${margin(start = 20, end = 20)}""",
            rect(120, 350, 160, 100)
        )
    }

    @Test
    public fun testARatioFramesPercentageWidthLeavesOutTheMargins() {
        checkModal(
            "M18", """"size": {"width": "100%", "height": "auto", "aspect_ratio": 1}, $CENTRE, $IN_WINDOW, ${all("ignore")}, ${margin(start = 20, end = 20)}""",
            rect(20, 220, 360, 360), Insets.NONE
        )
    }

    @Test
    public fun testAPercentageMaximumOnAnExactWidthLeavesOutTheMarginsOnce() {
        checkModal(
            "M19", """"size": {"width": "90%", "height": "auto", "max_width": "100%"}, $CENTRE, $IN_WINDOW, ${all("ignore")}, ${margin(start = 20, end = 20)}""",
            rect(40, 350, 320, 100), Insets.NONE, BLUE_FILL
        )
    }

    @Test
    public fun testAutoOnABottomSheetHandsTheEdgesItReaches() {
        val view = container(item(height = "200", safeArea = """{"type": "all", "mode": "ignore"}"""))
        checkModal(
            "M11", """"size": {"width": "100%", "height": "auto"}, $BOTTOM_CENTRE, $IN_WINDOW, $AUTO""",
            rect(0, 600, 400, 200), Insets.of(20, 0, 10, 34), view
        )
    }

    @Test
    @Config(qualifiers = TALL_QUALIFIERS)
    public fun testAnAutoHeightSheetTallerThanTheWindowKeepsItsBottomBarInsideTheFrame() {
        window = TALL
        val scene = javaClass.classLoader!!.getResource("modal-safe-area-auto-height.yml").readText()
        val layout = LayoutInfo(JsonValue.wrap(Yaml(SafeConstructor(LoaderOptions())).load<Map<String, Any>>(scene)).requireMap())
        val (host, modal, handed) = modal(layout, insets(TALL))
        val frame = rectIn(host, modal.frameView)
        val bar = rectIn(host, modal.descendants().filterIsInstance<LinearLayoutView>().first().let { it.getChildAt(it.childCount - 1) })
        report("M12", "frame=${frame.box()} handed=${handed.box()} bar=${bar.box()}")

        assertEquals(
            "M12",
            "frame=${rect(0, 62, 402, 812).box()} bar=${rect(0, 808, 402, 32).box()} handed=${Insets.of(0, 0, 0, 34).box()}",
            "frame=${frame.box()} bar=${bar.box()} handed=${handed.box()}"
        )
    }

    @Test
    @Config(qualifiers = LANDSCAPE_QUALIFIERS)
    public fun testTheBooleanFalseKeepsAModalClearOfTheCutout() {
        window = LANDSCAPE
        checkModal("L1", """$FULL, $CENTRE, "ignore_safe_area": false""", rect(48, 0, 752, 379), Insets.NONE)
    }

    @Test
    @Config(qualifiers = LANDSCAPE_QUALIFIERS)
    public fun testRespectMovesInOnlyTheSideThatCrossesTheCutout() {
        window = LANDSCAPE
        checkModal(
            "L5", """"size": {"width": "50%", "height": "50%"}, "position": {"horizontal": "start", "vertical": "top"}, $IN_WINDOW, ${all("respect")}""",
            rect(48, 0, 352, 200), Insets.NONE
        )
    }

    @Test
    @Config(qualifiers = SHORT_QUALIFIERS)
    public fun testARatioFrameIsFittedToAShortWindowLessTheMargins() {
        window = SHORT
        checkModal(
            "L6", """"size": {"width": "100%", "height": "auto", "aspect_ratio": 1}, $CENTRE, $IN_WINDOW, ${all("ignore")}, ${margin(start = 20, end = 20)}""",
            rect(20, 10, 360, 360), Insets.NONE
        )
    }

    // Container items, inside a modal that hands every inset unless the case says otherwise

    @Test
    public fun testARespectingItemClearsTheHandedInsets() {
        checkItems("I1", HANDS_EVERY_INSET, container(item(safeArea = RESPECT)), rect(20, 50, 370, 716))
    }

    @Test
    public fun testACascadingItemPassesTheInsetsToItsChildren() {
        checkItems(
            "I2", HANDS_EVERY_INSET, container(item(safeArea = """{"type": "all", "mode": "cascade"}""", view = container(item(safeArea = RESPECT)))),
            rect(0, 0, 400, 800), rect(20, 50, 370, 716)
        )
    }

    @Test
    public fun testAnIgnoringItemHandsItsChildrenNothing() {
        checkItems(
            "I3", HANDS_EVERY_INSET, container(item(safeArea = """{"type": "all", "mode": "ignore"}""", view = container(item(safeArea = RESPECT)))),
            rect(0, 0, 400, 800), rect(0, 0, 400, 800)
        )
    }

    @Test
    public fun testARespectingItemInARespectingModalIsNotInsetTwice() {
        checkItems("I4", """$FULL, $CENTRE, "ignore_safe_area": false""", container(item(safeArea = RESPECT)), rect(20, 50, 370, 716))
    }

    @Test
    public fun testAnItemRespectsOnlyItsRespectedEdges() {
        val topOnly = """{"type": "per_edge", "top": "respect", "bottom": "ignore", "start": "ignore", "end": "ignore"}"""
        checkItems("I5", HANDS_EVERY_INSET, container(item(safeArea = topOnly)), rect(0, 50, 400, 750))
    }

    @Test
    public fun testALinearLayoutHandsItsItemsNothing() {
        val view = """{"type": "linear_layout", "direction": "vertical", "items": [
            {"size": {"width": "100%", "height": "100%"}, "view": ${container(item(safeArea = RESPECT))}}]}"""
        checkItems("I6", HANDS_EVERY_INSET, view, rect(0, 0, 400, 800))
    }

    // Banners, 100 tall, pinned to the top or bottom of a host that fills the window

    @Test
    public fun testTheBooleanFalseKeepsATopBannerInTheSafeArea() {
        checkBanner("B1", """"ignore_safe_area": false""", "top", rect(20, 50, 370, 100), Insets.NONE)
    }

    @Test
    public fun testTheBooleanTruePutsATopBannerAtTheWindowEdgeAndHandsEveryInset() {
        checkBanner("B2", """"ignore_safe_area": true""", "top", rect(0, 0, 400, 100), PORTRAIT.bars)
    }

    @Test
    public fun testARespectedEdgeInTheWindowKeepsTheLargerOfInsetAndMargin() {
        checkBanner("B3", """$IN_WINDOW, ${all("respect")}, $SIDE_MARGINS""", "top", rect(30, 50, 360, 100), Insets.NONE)
    }

    @Test
    public fun testAMarginInTheSafeAreaIsAddedToTheInset() {
        checkBanner("B4", """$IN_SAFE_AREA, ${all("respect")}, $SIDE_MARGINS""", "top", rect(50, 60, 335, 100), Insets.NONE)
    }

    @Test
    public fun testANarrowSafeAreaBannerIsCentredOnTheWindow() {
        checkBanner("B5", """"ignore_safe_area": false""", "bottom", rect(52, 666, 296, 100), Insets.NONE, width = "80%")
    }

    @Test
    public fun testAutoOnABottomBannerHandsTheEdgesItReaches() {
        checkBanner("B6", """$IN_WINDOW, $AUTO""", "bottom", rect(0, 700, 400, 100), Insets.of(20, 0, 10, 34))
    }

    @Test
    public fun testAutoOnABottomBannerHandsTheBottomInsetPastItsMargin() {
        checkBanner("B7", """$IN_WINDOW, $AUTO, ${margin(bottom = 16)}""", "bottom", rect(0, 684, 400, 100), Insets.of(20, 0, 10, 18))
    }

    @Test
    public fun testMarginsCountTowardTheInsetOnTheirPhysicalSideRightToLeft() {
        checkBanner("B8", """$IN_WINDOW, ${all("respect")}, $SIDE_MARGINS""", "top", rect(20, 50, 350, 100), Insets.NONE, rtl = true)
    }

    @Test
    @Config(sdk = [28, 34])
    public fun testABottomMarginSitsAboveTheKeyboard() {
        for (path in KEYBOARD_PATHS) {
            checkBanner(
                "B9", """"ignore_safe_area": false, ${margin(bottom = 16)}""", "bottom", rect(20, 384, 370, 100), Insets.NONE,
                ime = 300, path = path
            )
        }
    }

    @Test
    public fun testABannerThatDoesNotFillTheWidthKeepsClearOfNeitherSide() {
        checkBanner("B10", """$IN_WINDOW, ${all("respect")}""", "bottom", rect(8, 666, 384, 100), Insets.NONE, width = "96%")
    }

    @Test
    public fun testAutoOnANarrowTopBannerHandsTheTopOnly() {
        checkBanner("B11", """$IN_WINDOW, $AUTO""", "top", rect(40, 0, 320, 100), Insets.of(0, 50, 0, 0), width = "80%")
    }

    @Test
    public fun testACentredModalCentresBetweenUnequalMargins() {
        checkModal(
            "M13", """"size": {"width": "80%", "height": 200}, $CENTRE, $IN_WINDOW, ${all("ignore")}, $START_MARGIN""",
            rect(70, 300, 290, 200), Insets.NONE
        )
    }

    @Test
    public fun testACentredBannerCentresBetweenUnequalMargins() {
        checkBanner("B12", """$IN_WINDOW, $AUTO, $START_MARGIN""", "top", rect(70, 0, 290, 100), Insets.of(0, 50, 0, 0), width = "80%")
    }

    @Test
    public fun testACentredBannerCentresBetweenUnequalMarginsRightToLeft() {
        checkBanner("B13", """$IN_WINDOW, $AUTO, $START_MARGIN""", "top", rect(40, 0, 290, 100), Insets.of(0, 50, 0, 0), width = "80%", rtl = true)
    }

    @Test
    @Config(qualifiers = LANDSCAPE_QUALIFIERS)
    public fun testTheBooleanFalseKeepsABottomBannerClearOfTheCutout() {
        window = LANDSCAPE
        checkBanner("L2", """"ignore_safe_area": false""", "bottom", rect(48, 279, 752, 100), Insets.NONE)
    }

    @Test
    @Config(qualifiers = LANDSCAPE_QUALIFIERS)
    public fun testAutoHandsTheCutoutToABottomBanner() {
        window = LANDSCAPE
        checkBanner("L3", """$IN_WINDOW, $AUTO""", "bottom", rect(0, 300, 800, 100), Insets.of(48, 0, 0, 21))
    }

    @Test
    @Config(qualifiers = LANDSCAPE_QUALIFIERS)
    public fun testAutoHandsTheCutoutOnItsPhysicalSideRightToLeft() {
        window = LANDSCAPE
        checkBanner("L4", """$IN_WINDOW, $AUTO""", "bottom", rect(0, 300, 800, 100), Insets.of(48, 0, 0, 21), rtl = true)
    }

    // Keyboard

    @Test
    @Config(sdk = [28, 34])
    public fun testACascadingBottomBannerHandsNoBottomInsetAboveTheKeyboard() {
        for (path in KEYBOARD_PATHS) {
            checkBanner("K1", """"ignore_safe_area": true""", "bottom", rect(0, 400, 400, 100), Insets.of(20, 50, 10, 0), INPUT, ime = 300, path = path)
        }
    }

    @Test
    @Config(sdk = [28, 34])
    public fun testAutoOnABottomBannerHandsNoBottomInsetAboveTheKeyboard() {
        for (path in KEYBOARD_PATHS) {
            checkBanner("K2", """$IN_WINDOW, $AUTO""", "bottom", rect(0, 400, 400, 100), Insets.of(20, 0, 10, 0), INPUT, ime = 300, path = path)
        }
    }

    @Test
    @Config(sdk = [28, 34])
    public fun testAKeyboardShorterThanTheBottomInsetLeavesTheInsetInCharge() {
        for (path in KEYBOARD_PATHS) {
            checkBanner("K3", """$IN_WINDOW, ${all("respect")}""", "bottom", rect(20, 666, 370, 100), Insets.NONE, INPUT, ime = 20, path = path)
        }
    }

    @Test
    @Config(sdk = [28, 34])
    public fun testABottomBannerClearsTheKeyboardWhateverItsBottomMode() {
        for (path in KEYBOARD_PATHS) {
            checkBanner("K4", """$IN_WINDOW, ${all("ignore")}""", "bottom", rect(0, 400, 400, 100), Insets.NONE, INPUT, ime = 300, path = path)
        }
    }

    @Test
    @Config(sdk = [28, 34])
    public fun testATopBannerIgnoresTheKeyboard() {
        for (path in KEYBOARD_PATHS) {
            checkBanner("K5", """"ignore_safe_area": false""", "top", rect(20, 50, 370, 100), Insets.NONE, INPUT, ime = 300, path = path)
        }
    }

    @Test
    @Config(sdk = [28, 34])
    public fun testABottomBannerReturnsWhenTheKeyboardHides() {
        checkBanner(
            "K7", """"ignore_safe_area": false""", "bottom", rect(20, 666, 370, 100), Insets.NONE, INPUT,
            ime = 300, path = KeyboardPath.SHOWN_THEN_HIDDEN
        )
    }

    @Test
    @Config(sdk = [28, 34])
    public fun testAutoHandsTheBottomInsetBackWhenTheKeyboardHides() {
        checkBanner(
            "K11", """$IN_WINDOW, $AUTO""", "bottom", rect(0, 700, 400, 100), Insets.of(20, 0, 10, 34), INPUT,
            ime = 300, path = KeyboardPath.SHOWN_THEN_HIDDEN
        )
    }

    @Test
    @Config(sdk = [28, 34])
    public fun testABottomBannerAttachedOverTheKeyboardSitsAboveItOnceLaidOut() {
        checkBanner(
            "K8", """"ignore_safe_area": false""", "bottom", rect(20, 400, 370, 100), Insets.NONE, INPUT,
            ime = 300, path = KeyboardPath.ATTACHED_WHILE_UP
        )
    }

    @Test
    @Config(sdk = [28, 34])
    public fun testABottomBannerInAHostThatEndsAtTheKeyboardSitsOnIt() {
        checkBanner(
            "KR-300", """"ignore_safe_area": false""", "bottom", rect(20, 400, 370, 100), Insets.NONE, INPUT,
            ime = 300, hostBottomInset = 300
        )
    }

    @Test
    @Config(sdk = [28, 34])
    public fun testABottomBannerInAHostThatEndsPartWayDownTheKeyboardClearsOnlyThePartItOverlaps() {
        checkBanner(
            "KR-100", """"ignore_safe_area": false""", "bottom", rect(20, 400, 370, 100), Insets.NONE, INPUT,
            ime = 300, hostBottomInset = 100
        )
    }

    @Test
    public fun testAFocusedInputAtTheBottomOfAModalStaysAboveTheKeyboard() {
        val view = form(container(item(height = "48", vertical = "bottom", view = TEXT_INPUT)))
        val (host, modal, handed) = modal(modalScene("""$FULL, $CENTRE, "ignore_safe_area": false""", view), insets(PORTRAIT, ime = 300))
        val input = rectIn(host, modal.descendants().filterIsInstance<EditText>().single())
        report("K9", "frame=${rectIn(host, modal.frameView).box()} handed=${handed.box()} input=${input.box()}")

        assertTrue("K9: the input ${input.box()} is above the keyboard", input.bottom <= PORTRAIT.height - 300)
    }

    // Percentages and margins inside each kind of parent, in a window that hands nothing

    @Test
    public fun testAContainerItemTakesItsMarginsOutOfItsShareOnBothAxes() {
        checkEmptyViews("I7", """{"type": "container", "items": [{"position": {"horizontal": "center", "vertical": "center"}, "size": {"width": "50%", "height": "50%"}, "margin": {"top": 10, "bottom": 10, "start": 20, "end": 10}, "view": {"type": "empty_view", "background_color": {"default": {"type": "hex", "hex": "#0000FF", "alpha": 1}}}}]}""", rect(120, 210, 170, 380))
    }

    @Test
    public fun testTwo50LinearItemsWithMarginsFillTheirRowExactly() {
        checkEmptyViews("I8", """{"type": "linear_layout", "direction": "horizontal", "items": [{"size": {"width": "50%", "height": "100%"}, "margin": {"start": 10, "end": 10}, "view": {"type": "empty_view", "background_color": {"default": {"type": "hex", "hex": "#FF0000", "alpha": 1}}}}, {"size": {"width": "50%", "height": "100%"}, "margin": {"start": 10, "end": 10}, "view": {"type": "empty_view", "background_color": {"default": {"type": "hex", "hex": "#0000FF", "alpha": 1}}}}]}""", rect(10, 0, 180, 800), rect(210, 0, 180, 800))
    }

    @Test
    public fun testAGridItemTakesItsMarginsOutOfItsShareOfTheCell() {
        checkEmptyViews("I9", """{"type": "container", "items": [{"position": {"horizontal": "start", "vertical": "top"}, "size": {"width": "100%", "height": "auto"}, "view": {"type": "grid_layout", "identifier": "grid", "config": {"columns": {"type": "fixed", "count": 2}}, "items": [{"size": {"width": "100%", "height": 40}, "margin": {"start": 20, "end": 20}, "view": {"type": "empty_view", "background_color": {"default": {"type": "hex", "hex": "#FF0000", "alpha": 1}}}}, {"size": {"width": "50%", "height": 40}, "margin": {"start": 20, "end": 20}, "view": {"type": "empty_view", "background_color": {"default": {"type": "hex", "hex": "#0000FF", "alpha": 1}}}}]}}]}""", rect(20, 0, 160, 40), rect(270, 0, 60, 40))
    }



    @Test
    public fun testAContainerItemsPercentageHeightLeavesOutItsTopAndBottomMargins() {
        checkEmptyViews("I12", """{"type": "container", "items": [{"position": {"horizontal": "center", "vertical": "center"}, "size": {"width": "100%", "height": "50%"}, "margin": {"top": 30, "bottom": 10}, "view": {"type": "empty_view", "background_color": {"default": {"type": "hex", "hex": "#0000FF", "alpha": 1}}}}]}""", rect(0, 230, 400, 360))
    }

    // Harness

    private fun checkModal(id: String, placement: String, frame: Rect, handed: Insets, view: String = DEFAULT_VIEW) {
        val (host, modal, actualHanded) = modal(modalScene(placement, view), insets(window))
        val measured = Measured(rectIn(host, modal.frameView), actualHanded, itemOffset(host, modal.frameView, modal))
        assertCase(id, frame, handed, measured)
    }

    /** Asserts that a modal placed with [placement] lands on [frame] and that its [BLUE_FILL] content fills it. */
    private fun checkFilledFrame(id: String, placement: String, frame: Rect) {
        val (host, modal, _) = modal(modalScene(placement, BLUE_FILL), insets(window))
        val actual = rectIn(host, modal.frameView)
        val blue = rectIn(host, modal.descendants().filterIsInstance<ContainerLayoutView>().elementAt(1))
        report(id, "frame=${actual.box()} view=${blue.box()}")
        assertEquals(id, "frame=${frame.box()} view=${frame.box()}", "frame=${actual.box()} view=${blue.box()}")
    }

    /**
     * Asserts that the scene's empty views, in the order the scene declares them, land on [expected].
     *
     * The modal fills the window and hands nothing down, so only sizes and margins place them.
     */
    private fun checkEmptyViews(id: String, view: String, vararg expected: Rect) {
        val (host, modal, _) = modal(modalScene(BARE, view), insets(window))
        val views = modal.descendants().filterIsInstance<EmptyView>().map { rectIn(host, it) }.toList()
        report(id, views.joinToString(" ") { "view=${it.box()}" })
        assertEquals(id, expected.map { it.box() }, views.map { it.box() })
    }

    private fun checkItems(id: String, placement: String, view: String, vararg expected: Rect) {
        val (host, modal, _) = modal(modalScene(placement, view), insets(window))
        val items = modal.descendants().filterIsInstance<ContainerLayoutView>().take(expected.size).map { rectIn(host, it.getChildAt(0)) }.toList()
        report(id, items.joinToString(" ") { "item=${it.box()}" })
        assertEquals("$id: ${placement.trim()}", expected.map { it.box() }, items.map { it.box() })
    }

    /**
     * Asserts that a 100-tall banner placed with [fields] lands on [frame] and hands its scene [handed].
     *
     * The banner fills a host that is the window, pinned to its [vertical] edge. A host that resizes
     * for the IME ends [hostBottomInset] pixels above the window's bottom.
     *
     * @param id the case, which labels its output.
     * @param fields the placement's fields besides size and position.
     * @param vertical `top` or `bottom`.
     * @param frame the expected frame, in window pixels.
     * @param handed the expected insets dispatched to the frame.
     * @param view the scene.
     * @param width the placement's width.
     * @param rtl whether the host lays out right-to-left.
     * @param ime the IME's height from the window's bottom, or 0 for none.
     * @param path how the IME reaches the banner.
     * @param hostBottomInset how far above the window's bottom the host ends.
     */
    private fun checkBanner(
        id: String,
        fields: String,
        vertical: String,
        frame: Rect,
        handed: Insets,
        view: String = DEFAULT_VIEW,
        width: String = "100%",
        rtl: Boolean = false,
        ime: Int = 0,
        path: KeyboardPath = KeyboardPath.DISPATCHED,
        hostBottomInset: Int = 0
    ) {
        val scene = """{"version": 1, "presentation": {"type": "banner", "default_placement": {
            "size": {"width": "$width", "height": 100}, "position": {"horizontal": "center", "vertical": "$vertical"}, $fields}},
            "view": $view}"""
        val layout = LayoutInfo(JsonValue.parseString(scene).optMap())
        val withoutKeyboard = insets(window)
        val withKeyboard = if (ime > 0) insets(window, ime) else withoutKeyboard
        rootInsets = if (path == KeyboardPath.ROOT_ONLY) withoutKeyboard else withKeyboard

        val activity = activity()
        // A view only resolves a right-to-left direction in an app that declares RTL support.
        if (rtl) activity.applicationInfo.flags = activity.applicationInfo.flags or ApplicationInfo.FLAG_SUPPORTS_RTL
        val banner = ThomasBannerView(activity, LayoutViewModel().getOrCreateModel(layout.view, environment()), layout.presentation as BannerPresentation, viewEnv)
        val frameView = banner.descendants().filterIsInstance<ConstrainedFrameLayout>().first()
        var actualHanded = Insets.NONE
        ViewCompat.setOnApplyWindowInsetsListener(frameView) { _, received -> received.also { actualHanded = it.safeAreaInsets() } }
        val host = FrameLayout(activity).apply {
            if (rtl) layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(0, 0, 0, hostBottomInset)
            val gravity = if (vertical == "bottom") Gravity.BOTTOM else Gravity.TOP
            addView(banner, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, gravity))
        }
        activity.setContentView(host, ViewGroup.LayoutParams(window.width, window.height))
        settle()

        when (path) {
            KeyboardPath.DISPATCHED -> ViewCompat.dispatchApplyWindowInsets(banner, withKeyboard)
            KeyboardPath.ROOT_ONLY -> {
                ViewCompat.dispatchApplyWindowInsets(banner, withoutKeyboard)
                settle()
                rootInsets = withKeyboard
                banner.viewTreeObserver.dispatchOnGlobalLayout()
            }
            KeyboardPath.ATTACHED_WHILE_UP -> Unit
            KeyboardPath.SHOWN_THEN_HIDDEN -> {
                ViewCompat.dispatchApplyWindowInsets(banner, withKeyboard)
                settle()
                rootInsets = withoutKeyboard
                ViewCompat.dispatchApplyWindowInsets(banner, withoutKeyboard)
            }
        }
        settle()

        val label = if (ime > 0) "$id $path" else id
        assertCase(label, frame, handed, Measured(rectIn(host, frameView), actualHanded, itemOffset(host, frameView, banner)))
    }

    private fun assertCase(id: String, frame: Rect, handed: Insets, measured: Measured) {
        val actual = "frame=${measured.frame.box()} handed=${measured.handed.box()}"
        report(id, "$actual itemOffset=${measured.itemOffset?.box()}")
        assertEquals(id, "frame=${frame.box()} handed=${handed.box()}", actual)
    }

    private fun report(id: String, measured: String) {
        println("CONFORMANCE sdk=${Build.VERSION.SDK_INT} $id | $measured")
    }

    /** Returns how far the first container item sits inside [frame]: what a respecting item was handed. */
    private fun itemOffset(host: View, frame: View, root: View): Insets? {
        val item = root.descendants().filterIsInstance<ContainerLayoutView>().firstOrNull()?.getChildAt(0) ?: return null
        val outer = rectIn(host, frame)
        val inner = rectIn(host, item)
        return Insets.of(inner.left - outer.left, inner.top - outer.top, outer.right - inner.right, outer.bottom - inner.bottom)
    }

    private fun modal(layout: LayoutInfo, received: WindowInsetsCompat): Triple<View, ModalView, Insets> {
        rootInsets = received
        val activity = activity()
        val modal = ModalView(activity, LayoutViewModel().getOrCreateModel(layout.view, environment()), layout.presentation as ModalPresentation, viewEnv)
        var handed = Insets.NONE
        ViewCompat.setOnApplyWindowInsetsListener(modal) { _, insets ->
            modal.applySafeArea(insets, fitsDecor = false).also { handed = it.safeAreaInsets() }
        }
        val host = FrameLayout(activity).apply { addView(modal, FrameLayout.LayoutParams(window.width, window.height)) }
        activity.setContentView(host, ViewGroup.LayoutParams(window.width, window.height))
        settle()
        ViewCompat.dispatchApplyWindowInsets(modal, received)
        settle()
        return Triple(host, modal, handed)
    }

    private fun modal(sceneJson: String, received: WindowInsetsCompat) =
        modal(LayoutInfo(JsonValue.parseString(sceneJson).optMap()), received)

    /**
     * Returns the insets a device dispatches, and reports as the root insets, for [window] with an IME [ime] pixels tall.
     *
     * Below API 30 androidx reads the IME as the system-window bottom past the root's stable bottom,
     * and `WindowInsetsCompat.Builder` keeps neither stable insets nor a cutout, so the platform
     * insets are built directly and made their own root.
     *
     * @param window the window and its bars and cutout.
     * @param ime the IME's height from the window's bottom, or 0 when it is hidden.
     * @return the insets.
     */
    @Suppress("DEPRECATION")
    private fun insets(window: Window, ime: Int = 0): WindowInsetsCompat {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.systemBars(), window.bars)
                .setInsets(WindowInsetsCompat.Type.displayCutout(), window.cutout)
                .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, ime))
                .build()
        }
        val bars = window.bars
        val systemWindow = Rect(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime))
        val stable = Rect(bars.left, bars.top, bars.right, bars.bottom)
        val cutout = window.cutout.takeIf { it != Insets.NONE }?.let {
            DisplayCutout(Rect(it.left, it.top, it.right, it.bottom), emptyList())
        }
        val platform = if (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q) {
            WindowInsets.Builder().setSystemWindowInsets(systemWindow.toInsets()).setStableInsets(stable.toInsets()).setDisplayCutout(cutout).build()
        } else {
            ReflectionHelpers.callConstructor(
                WindowInsets::class.java,
                ClassParameter.from(Rect::class.java, systemWindow),
                ClassParameter.from(Rect::class.java, Rect()),
                ClassParameter.from(Rect::class.java, stable),
                ClassParameter.from(Boolean::class.javaPrimitiveType, false),
                ClassParameter.from(Boolean::class.javaPrimitiveType, false),
                ClassParameter.from(DisplayCutout::class.java, cutout)
            )
        }
        return WindowInsetsCompat.toWindowInsetsCompat(platform).also {
            ReflectionHelpers.callInstanceMethod<Unit>(it, "setRootWindowInsets", ClassParameter.from(WindowInsetsCompat::class.java, it))
        }
    }

    private fun Rect.toInsets() = android.graphics.Insets.of(left, top, right, bottom)

    /** Returns a started activity without an action bar, so its content fills the window. */
    private fun activity(): Activity =
        activities.start { it.setTheme(android.R.style.Theme_Material_Light_NoActionBar) }

    private fun environment() = ModelEnvironment(
        layoutState = LayoutState.EMPTY,
        reporter = mockk(relaxUnitFun = true),
        actionsRunner = mockk(relaxUnitFun = true),
        displayTimer = mockk(relaxed = true),
        modelScope = testScope
    )

    private fun settle() {
        repeat(6) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            testDispatcher.scheduler.advanceUntilIdle()
        }
    }

    private fun View.descendants(): Sequence<View> = sequence {
        yield(this@descendants)
        if (this@descendants is ViewGroup) (0 until childCount).forEach { yieldAll(getChildAt(it).descendants()) }
    }

    private fun rectIn(host: View, view: View): Rect {
        val origin = IntArray(2).also(host::getLocationInWindow)
        val location = IntArray(2).also(view::getLocationInWindow)
        val x = location[0] - origin[0]
        val y = location[1] - origin[1]
        return Rect(x, y, x + view.width, y + view.height)
    }

    private fun rect(x: Int, y: Int, width: Int, height: Int) = Rect(x, y, x + width, y + height)
    private fun Rect.box() = "($left, $top, ${width()}, ${height()})"
    private fun Insets.box() = "($left, $top, $right, $bottom)"

    private fun modalScene(placement: String, view: String) =
        """{"version": 1, "presentation": {"type": "modal", "default_placement": {$placement}}, "view": $view}"""

    private fun container(vararg items: String) = """{"type": "container", "items": [${items.joinToString()}]}"""

    private fun item(
        height: String = "\"100%\"",
        vertical: String = "center",
        safeArea: String? = null,
        view: String = """{"type": "empty_view"}"""
    ) = """{"position": {"horizontal": "center", "vertical": "$vertical"}, "size": {"width": "100%", "height": $height},
        ${safeArea?.let { """"safe_area_insets": $it,""" } ?: ""} "view": $view}"""

    private fun form(view: String) = """{"type": "form_controller", "identifier": "form", "submit": "submit_event", "view": $view}"""

    private fun all(mode: String) = """"safe_area_insets": {"type": "all", "mode": "$mode"}"""

    private fun perEdge(top: String, bottom: String, start: String, end: String) =
        """"safe_area_insets": {"type": "per_edge", "top": "$top", "bottom": "$bottom", "start": "$start", "end": "$end"}"""

    private fun margin(top: Int = 0, bottom: Int = 0, start: Int = 0, end: Int = 0) =
        """"margin": {"top": $top, "bottom": $bottom, "start": $start, "end": $end}"""

    private companion object {
        val PORTRAIT = Window(400, 800, Insets.of(20, 50, 10, 34))
        val TALL = Window(402, 874, Insets.of(0, 62, 0, 34))
        val SHORT = Window(400, 380, Insets.NONE)
        val LANDSCAPE = Window(800, 400, Insets.of(0, 0, 0, 21), cutout = Insets.of(48, 0, 0, 0))

        val KEYBOARD_PATHS = listOf(KeyboardPath.DISPATCHED, KeyboardPath.ROOT_ONLY)

        const val FULL = """"size": {"width": "100%", "height": "100%"}"""
        const val CENTRE = """"position": {"horizontal": "center", "vertical": "center"}"""
        const val BOTTOM_CENTRE = """"position": {"horizontal": "center", "vertical": "bottom"}"""
        const val IN_WINDOW = """"size_relative_to": {"type": "window"}"""
        /** A blue container filling its frame around 100 points of content, so it is as tall as the frame's floor. */
        const val BLUE_FILL = """{"type": "container", "items": [{"position": {"horizontal": "center", "vertical": "center"}, "size": {"width": "100%", "height": "100%"},
            "view": {"type": "container", "background_color": {"default": {"type": "hex", "hex": "#0000FF", "alpha": 1}}, "items": [{"position": {"horizontal": "center", "vertical": "center"},
            "size": {"width": "100%", "height": 100}, "view": {"type": "empty_view"}}]}}]}"""
        const val BARE = """$FULL, $CENTRE, $IN_WINDOW, "safe_area_insets": {"type": "all", "mode": "ignore"}"""
        const val IN_SAFE_AREA = """"size_relative_to": {"type": "safe_area"}"""
        const val AUTO = """"safe_area_insets": {"type": "auto"}"""
        const val RESPECT = """{"type": "all", "mode": "respect"}"""
        const val SIDE_MARGINS = """"margin": {"top": 10, "bottom": 0, "start": 30, "end": 5}"""
        const val START_MARGIN = """"margin": {"top": 0, "bottom": 0, "start": 30, "end": 0}"""
        const val HANDS_EVERY_INSET = """$FULL, $CENTRE, "ignore_safe_area": true"""

        const val DEFAULT_VIEW = """{"type": "container", "items": [{"position": {"horizontal": "center", "vertical": "center"},
            "size": {"width": "100%", "height": "100%"}, "view": {"type": "empty_view"}}]}"""

        const val TEXT_INPUT = """{"type": "text_input", "identifier": "input", "input_type": "text",
            "text_appearance": {"font_size": 14, "color": {"default": {"type": "hex", "hex": "#000000", "alpha": 1}}}}"""

        const val INPUT = """{"type": "form_controller", "identifier": "form", "submit": "submit_event", "view":
            {"type": "container", "items": [{"position": {"horizontal": "center", "vertical": "center"},
            "size": {"width": "100%", "height": "100%"}, "view": $TEXT_INPUT}]}}"""
    }
}

private const val PORTRAIT_QUALIFIERS = "w400dp-h800dp-port-mdpi"
private const val TALL_QUALIFIERS = "w402dp-h874dp-port-mdpi"
private const val SHORT_QUALIFIERS = "w400dp-h380dp-land-mdpi"
private const val LANDSCAPE_QUALIFIERS = "w800dp-h400dp-land-mdpi"
