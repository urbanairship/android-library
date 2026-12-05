/* Copyright Airship and Contributors */
package com.urbanairship.android.layout.property

import androidx.core.graphics.Insets
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.urbanairship.android.layout.property.SafeAreaMode.IGNORE
import com.urbanairship.android.layout.property.SafeAreaMode.CASCADE
import com.urbanairship.android.layout.property.SafeAreaMode.RESPECT
import com.urbanairship.json.JsonValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
public class SafeAreaInsetsTest {

    private fun json(value: String) = JsonValue.parseString(value)

    private val insets = Insets.of(20, 50, 10, 34)

    @Test
    public fun testAllAppliesItsModeToEveryEdge() {
        for (mode in SafeAreaMode.entries) {
            val parsed = SafeAreaInsets.fromJson(json("""{"type": "all", "mode": "${mode.value}"}"""))

            assertEquals(SafeAreaInsets.Edges(mode, mode, mode, mode), parsed)
        }
    }

    @Test
    public fun testAllWithoutAModeRespects() {
        assertEquals(SafeAreaInsets.Edges(), SafeAreaInsets.fromJson(json("""{"type": "all"}""")))
    }

    @Test
    public fun testPerEdgeTakesEachEdge() {
        val parsed = SafeAreaInsets.fromJson(json("""{"type": "per_edge", "top": "cascade", "bottom": "respect", "start": "respect", "end": "ignore"}"""))

        assertEquals(SafeAreaInsets.Edges(top = CASCADE, bottom = RESPECT, start = RESPECT, end = IGNORE), parsed)
    }

    @Test
    public fun testParsesAuto() {
        assertSame(SafeAreaInsets.Auto, SafeAreaInsets.fromJson(json("""{"type": "auto"}""")))
    }

    @Test
    public fun testTheBooleanPassesOnOrRespectsAllFourEdges() {
        assertEquals(SafeAreaInsets.Edges(CASCADE, CASCADE, CASCADE, CASCADE), SafeAreaInsets.of(true))
        assertEquals(SafeAreaInsets.Edges(), SafeAreaInsets.of(false))
        assertTrue(SafeAreaInsets.of(true).extendsUnderAnyEdge)
        assertFalse(SafeAreaInsets.of(false).extendsUnderAnyEdge)
    }

    @Test
    public fun testStartAndEndSwapSidesRightToLeft() {
        val edges = SafeAreaInsets.Edges(start = CASCADE)

        assertEquals(Insets.of(20, 0, 0, 0), edges.cascadedOf(insets, isRtl = false))
        assertEquals(Insets.of(0, 0, 10, 0), edges.cascadedOf(insets, isRtl = true))
        assertEquals(Insets.of(20, 50, 0, 34), edges.respectedOf(insets, isRtl = true))
    }

    @Test
    public fun testParsesSizeRelativeTo() {
        assertEquals(SizeRelativeTo.WINDOW, SizeRelativeTo.fromJson(json("""{"type": "window"}""")))
        assertEquals(SizeRelativeTo.SAFE_AREA, SizeRelativeTo.fromJson(json("""{"type": "safe_area"}""")))
        assertNull(SizeRelativeTo.fromJson(null))
    }

    private fun modal(fields: String): ModalPlacement = ModalPlacement.fromJson(json("{$fields}"))

    private fun banner(fields: String): BannerPlacement = BannerPlacement.fromJson(json("{$fields}"))

    private val fullscreen = """"size": {"width": "100%", "height": "100%"}"""
    private val card = """"size": {"width": "90%", "height": "auto"}"""

    @Test
    public fun testABooleanPlacementIsSizedAgainstTheRegionItNames() {
        assertEquals(PlacementSafeArea(SizeRelativeTo.WINDOW, SafeAreaInsets.of(true)), modal("$card, \"ignore_safe_area\": true").safeArea)
        assertEquals(PlacementSafeArea(SizeRelativeTo.SAFE_AREA, SafeAreaInsets.of(false)), modal("$card, \"ignore_safe_area\": false").safeArea)
        assertEquals(PlacementSafeArea(SizeRelativeTo.SAFE_AREA, SafeAreaInsets.of(false)), modal(card).safeArea)
    }

    @Test
    public fun testSafeAreaInsetsWinOverTheBoolean() {
        val placement = modal("""$card, "ignore_safe_area": true, "safe_area_insets": {"type": "per_edge", "top": "ignore", "bottom": "respect", "start": "respect", "end": "respect"}""")

        assertEquals(SafeAreaInsets.Edges(top = IGNORE), placement.safeArea.modes)
        assertEquals("the region still follows the boolean", SizeRelativeTo.WINDOW, placement.safeArea.sizeRelativeTo)
    }

    @Test
    public fun testSizeRelativeToWinsOverTheBoolean() {
        assertEquals(SizeRelativeTo.SAFE_AREA, modal("""$card, "ignore_safe_area": true, "size_relative_to": {"type": "safe_area"}""").safeArea.sizeRelativeTo)
        assertEquals(SizeRelativeTo.WINDOW, modal("""$card, "size_relative_to": {"type": "window"}""").safeArea.sizeRelativeTo)
    }

    @Test
    public fun testAutoOnAFullscreenModalReachesEveryEdge() {
        val safeArea = modal("""$fullscreen, "safe_area_insets": {"type": "auto"}, "size_relative_to": {"type": "window"}""").safeArea

        assertEquals(SafeAreaInsets.Edges(CASCADE, CASCADE, CASCADE, CASCADE), safeArea.modes)
        assertEquals(insets, safeArea.handed(insets, Insets.NONE, isRtl = false, frameDistance = null))
    }

    @Test
    public fun testAutoInTheSafeAreaRegionHandsNothingEvenWhereItReaches() {
        val safeArea = modal("""$fullscreen, "safe_area_insets": {"type": "auto"}""").safeArea

        assertEquals(SafeAreaInsets.Edges(CASCADE, CASCADE, CASCADE, CASCADE), safeArea.modes)
        assertEquals(Insets.NONE, safeArea.handed(insets, Insets.NONE, isRtl = false, frameDistance = null))
    }

    @Test
    public fun testAutoOnACentredCardRespectsOnlyTheFreeEdgesOfItsAutoHeight() {
        val safeArea = modal("""$card, "safe_area_insets": {"type": "auto"}, "size_relative_to": {"type": "window"}""").safeArea

        assertEquals(SafeAreaInsets.Edges(start = CASCADE, end = CASCADE), safeArea.modes)
        assertEquals(Insets.NONE, safeArea.handed(insets, Insets.NONE, isRtl = false, frameDistance = null))
    }

    @Test
    public fun testAutoHandsHowFarTheLaidOutFrameReachesIntoEachInset() {
        val safeArea = modal(""""size": {"width": "90%", "height": "99%"}, "safe_area_insets": {"type": "auto"},
            "size_relative_to": {"type": "window"}""").safeArea

        assertEquals(SafeAreaInsets.Edges(CASCADE, CASCADE, CASCADE, CASCADE), safeArea.modes)
        assertEquals(
            Insets.of(5, 46, 0, 30),
            safeArea.handed(insets, Insets.NONE, isRtl = false, frameDistance = Insets.of(15, 4, 15, 4))
        )
    }

    @Test
    public fun testAutoHandsNothingFromAFrameClearOfTheInsets() {
        val safeArea = modal(""""size": {"width": "50%", "height": "50%"}, "safe_area_insets": {"type": "auto"},
            "size_relative_to": {"type": "window"}""").safeArea

        assertEquals(
            Insets.NONE,
            safeArea.handed(insets, Insets.NONE, isRtl = false, frameDistance = Insets.of(75, 200, 75, 200))
        )
    }

    @Test
    public fun testAutoHandsNoMoreThanTheInsetFromAFramePastTheEdge() {
        val safeArea = modal("""$card, "position": {"horizontal": "center", "vertical": "top"},
            "safe_area_insets": {"type": "auto"}, "size_relative_to": {"type": "window"}""").safeArea

        assertEquals(
            Insets.of(20, 50, 10, 0),
            safeArea.handed(insets, Insets.NONE, isRtl = false, frameDistance = Insets.of(-5, -30, -5, -30))
        )
    }

    @Test
    public fun testAutoOnATopPinnedModalHandsTheTopOnly() {
        val safeArea = modal("""$card, "position": {"horizontal": "center", "vertical": "top"},
            "safe_area_insets": {"type": "auto"}, "size_relative_to": {"type": "window"}""").safeArea

        assertEquals(SafeAreaInsets.Edges(top = CASCADE, start = CASCADE, end = CASCADE), safeArea.modes)
        assertEquals(Insets.of(0, 50, 0, 0), safeArea.handed(insets, Insets.NONE, isRtl = false, frameDistance = null))
    }

    @Test
    public fun testAutoOnAFullWidthTopBannerReachesTheTopAndBothSides() {
        val safeArea = banner(""""size": {"width": "100%", "height": "auto"},
            "position": {"horizontal": "center", "vertical": "top"},
            "safe_area_insets": {"type": "auto"}, "size_relative_to": {"type": "window"}""").safeArea

        assertEquals(SafeAreaInsets.Edges(top = CASCADE, start = CASCADE, end = CASCADE), safeArea.modes)
    }

    @Test
    public fun testAutoOnABottomAnchoredAutoHeightModalReachesTheBottomOnly() {
        val safeArea = modal(""""size": {"width": "80%", "height": "auto"},
            "position": {"horizontal": "center", "vertical": "bottom"},
            "safe_area_insets": {"type": "auto"}, "size_relative_to": {"type": "window"}""").safeArea

        assertEquals(SafeAreaInsets.Edges(bottom = CASCADE, start = CASCADE, end = CASCADE), safeArea.modes)
        assertEquals(Insets.of(0, 0, 0, 34), safeArea.handed(insets, Insets.NONE, isRtl = false, frameDistance = null))
    }

    @Test
    public fun testAutoSubtractsTheMarginFromWhatAnEdgeHandsDown() {
        val safeArea = modal("""$fullscreen, "safe_area_insets": {"type": "auto"}, "size_relative_to": {"type": "window"}""").safeArea

        assertEquals(
            Insets.of(0, 30, 10, 34),
            safeArea.handed(insets, marginPx = Insets.of(25, 20, 0, 0), isRtl = false, frameDistance = null)
        )
    }

    @Test
    public fun testExplicitCascadeHandsWhatTheRegionDoesNotClearWhateverTheMargin() {
        val inWindow = modal("""$fullscreen, "safe_area_insets": {"type": "all", "mode": "cascade"},
            "size_relative_to": {"type": "window"}""").safeArea
        val inSafeArea = modal("""$fullscreen, "safe_area_insets": {"type": "all", "mode": "cascade"},
            "size_relative_to": {"type": "safe_area"}""").safeArea

        assertEquals(insets, inWindow.handed(insets, marginPx = Insets.of(25, 20, 0, 0), isRtl = false, frameDistance = null))
        assertEquals(Insets.NONE, inSafeArea.handed(insets, marginPx = Insets.NONE, isRtl = false, frameDistance = null))
    }

    @Test
    public fun testAutoBeforeLayoutNeverFillsAnAxisWithALowerMaxOrAnAspectRatio() {
        val capped = modal(""""size": {"width": "100%", "height": "100%", "max_width": "80%"},
            "safe_area_insets": {"type": "auto"},
            "size_relative_to": {"type": "window"}""").safeArea
        val ratio = modal(""""size": {"width": "100%", "height": "100%", "aspect_ratio": 1},
            "safe_area_insets": {"type": "auto"},
            "size_relative_to": {"type": "window"}""").safeArea
        val atLeastFull = modal(""""size": {"width": "100%", "height": "100%", "max_width": "100%"},
            "safe_area_insets": {"type": "auto"},
            "size_relative_to": {"type": "window"}""").safeArea

        fun handed(safeArea: PlacementSafeArea) =
            safeArea.handed(insets, Insets.NONE, isRtl = false, frameDistance = null)
        assertEquals(Insets.of(0, 50, 0, 34), handed(capped))
        assertEquals(Insets.NONE, handed(ratio))
        assertEquals(insets, handed(atLeastFull))
    }

    @Test
    public fun testAutoMapsAnAnchoredStartToTheRightRightToLeft() {
        val safeArea = modal(""""size": {"width": "50%", "height": "50%"},
            "position": {"horizontal": "start", "vertical": "center"},
            "safe_area_insets": {"type": "auto"}, "size_relative_to": {"type": "window"}""").safeArea

        assertEquals(Insets.of(20, 0, 0, 0), safeArea.handed(insets, Insets.NONE, isRtl = false, frameDistance = null))
        assertEquals(Insets.of(0, 0, 10, 0), safeArea.handed(insets, Insets.NONE, isRtl = true, frameDistance = null))
    }
}
