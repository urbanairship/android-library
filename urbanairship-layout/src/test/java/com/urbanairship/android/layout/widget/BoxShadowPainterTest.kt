/* Copyright Airship and Contributors */
package com.urbanairship.android.layout.widget

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.test.core.app.ApplicationProvider
import com.urbanairship.android.layout.property.Border
import com.urbanairship.android.layout.property.Color
import com.urbanairship.android.layout.property.Shadow
import com.urbanairship.json.JsonValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** How a view's `box_shadow` lands on its container's canvas. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "mdpi")
public class BoxShadowPainterTest {

    private val black = Color.fromJson(JsonValue.parseString("""{ "default": { "hex": "#000000", "alpha": 1 } }"""))

    @Test
    public fun negativeSpreadLargerThanTheViewDrawsNothing() {
        val canvas = draw(BoxShadow(radius = -20f, offsetY = 30f), viewSize = 10)
        assertEquals(0, canvas.alphaAt(55, 85))
    }

    @Test
    public fun negativeSpreadShrinksTheShadow() {
        val canvas = draw(BoxShadow(radius = -5f, offsetY = 60f), viewSize = 40)
        // The view spans 50..90, so with the spread its shadow spans 55..85 across.
        assertNotEquals(0, canvas.alphaAt(70, 130))
        assertEquals(0, canvas.alphaAt(52, 130))
    }

    @Test
    public fun negativeSpreadOnRoundedCornersDrawsWithoutCrashing() {
        val border = Border.fromJson(JsonValue.parseString("""{ "radius": 4 }"""))
        val canvas = draw(BoxShadow(radius = -10f, blurRadius = 4f, offsetY = 60f), viewSize = 40, border)
        assertNotEquals(0, canvas.alphaAt(70, 130))
    }

    private fun BoxShadow(
        radius: Float,
        blurRadius: Float = 0f,
        offsetY: Float = 0f
    ) = Shadow.BoxShadow(color = black, radius = radius, blurRadius = blurRadius, offsetY = offsetY)

    /** Lays out a [viewSize] square view at (50, 50) and draws its shadow onto a 200px canvas. */
    private fun draw(shadow: Shadow.BoxShadow, viewSize: Int, border: Border? = null): Bitmap {
        val view = View(ApplicationProvider.getApplicationContext())
        view.layout(50, 50, 50 + viewSize, 50 + viewSize)
        BoxShadowPainter.apply(view, shadow, border)

        val bitmap = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888)
        BoxShadowPainter.drawBehind(Canvas(bitmap), view)
        return bitmap
    }

    private fun Bitmap.alphaAt(x: Int, y: Int): Int = android.graphics.Color.alpha(getPixel(x, y))
}
