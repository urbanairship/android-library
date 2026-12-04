/* Copyright Airship and Contributors */
package com.urbanairship.android.layout.view

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Rect
import android.view.View
import android.view.View.MeasureSpec
import androidx.test.core.app.ApplicationProvider
import com.urbanairship.android.layout.property.Border
import com.urbanairship.android.layout.util.LayoutUtils
import com.urbanairship.json.JsonValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import kotlin.math.hypot
import com.urbanairship.android.layout.property.Color as ThomasColor

@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
public class BorderBackgroundTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    public fun testAViewsFillStopsInsideItsStroke() {
        val view = View(context)
        LayoutUtils.applyBorderAndBackground(view, null, border(), thomasColor("#FFFF00", 1.0))

        assertStrokeOverNothing(draw(view))
    }

    @Test
    public fun testAnOpaqueStrokeLeavesNoGapAroundTheFill() {
        val view = View(context)
        LayoutUtils.applyBorderAndBackground(view, null, border(strokeAlpha = 255), thomasColor("#FFFFFF", 1.0))
        val pixels = draw(view)

        val centre = BOX / 2f
        for (x in 0 until BOX) for (y in 0 until BOX) {
            if (hypot(x + 0.5f - centre, y + 0.5f - centre) < centre - 1) {
                assertEquals("pixel ($x, $y)", 255, Color.alpha(pixels.getPixel(x, y)))
            }
        }
    }

    @Test
    public fun testABorderedViewsOutlineIsRounded() {
        val view = View(context)
        LayoutUtils.applyBorderAndBackground(view, null, border(), thomasColor("#FFFF00", 1.0))
        draw(view)

        val outline = Outline()
        view.outlineProvider.getOutline(view, outline)
        assertTrue(outline.getRect(Rect()))
        assertEquals(BOX / 2f, outline.radius, 0.5f)
        assertEquals(1f, outline.alpha, 0f)
    }

    @Test
    public fun testADisabledVideosStrokeLeavesTheVideoUntinted() {
        val view = View(context)
        LayoutUtils.applyMediaVideoBorderAndBackground(view, null, border(), null)
        view.isEnabled = false
        draw(view)

        val overVideo = Bitmap.createBitmap(BOX, BOX, Bitmap.Config.ARGB_8888)
        view.foreground.draw(Canvas(overVideo))
        assertEquals(0, Color.alpha(overVideo.getPixel(BOX / 2, BOX / 2)))
    }

    @Test
    public fun testDrawableAlphaScalesTheStrokesOwnAlpha() {
        val view = View(context)
        LayoutUtils.applyBorderAndBackground(view, null, border(), thomasColor("#FFFF00", 1.0))
        view.background.alpha = 128

        assertEquals(STROKE_ALPHA / 2f, Color.alpha(draw(view).getPixel(STROKE / 2, BOX / 2)).toFloat(), 1f)
    }

    /** The translucent stroke is drawn over nothing rather than over the fill, which shows inside it. */
    private fun assertStrokeOverNothing(pixels: Bitmap) {
        assertEquals(STROKE_ALPHA.toFloat(), Color.alpha(pixels.getPixel(STROKE / 2, BOX / 2)).toFloat(), 1f)
        assertEquals(Color.YELLOW, pixels.getPixel(BOX / 2, BOX / 2))
    }

    private fun draw(view: View): Bitmap {
        view.measure(
            MeasureSpec.makeMeasureSpec(BOX, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(BOX, MeasureSpec.EXACTLY)
        )
        view.layout(0, 0, BOX, BOX)
        return Bitmap.createBitmap(BOX, BOX, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
    }

    private fun border(strokeAlpha: Int = STROKE_ALPHA) =
        Border(radius = BOX / 2, strokeWidth = STROKE, strokeColor = thomasColor("#FF0000", strokeAlpha / 255.0))

    private fun thomasColor(hex: String, alpha: Double): ThomasColor = ThomasColor.fromJson(
        JsonValue.parseString("""{ "default": { "hex": "$hex", "alpha": $alpha } }""")
    )

    private companion object {
        private const val BOX = 100
        private const val STROKE = 10
        private const val STROKE_ALPHA = 128
    }
}
