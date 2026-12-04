/* Copyright Airship and Contributors */
package com.urbanairship.android.layout.view

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams
import android.widget.ImageView
import com.urbanairship.Airship
import com.urbanairship.android.layout.environment.ModelEnvironment
import com.urbanairship.android.layout.environment.ViewEnvironment
import com.urbanairship.android.layout.info.StackImageButtonInfo
import com.urbanairship.android.layout.info.StackImageViewInfo
import com.urbanairship.android.layout.info.StackItemInfo
import com.urbanairship.android.layout.model.Background
import com.urbanairship.android.layout.model.ModelProperties
import com.urbanairship.android.layout.property.Color as ThomasColor
import com.urbanairship.android.layout.model.StackImageButtonModel
import com.urbanairship.android.layout.model.StackImageViewModel
import com.urbanairship.android.layout.util.TestActivityRule
import com.urbanairship.android.layout.widget.CropImageButton
import com.urbanairship.images.ImageLoader
import com.urbanairship.images.ImageRequestOptions
import com.urbanairship.json.JsonValue
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode

/** A stack draws every one of its items, in order, with the first at the bottom. */
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
public class StackItemLayersTest {

    @get:Rule
    internal val activities = TestActivityRule()

    private val activity: Activity = activities.start()
    private val context: Context = activity
    private val viewEnvironment: ViewEnvironment = mockk(relaxed = true) {
        every { imageCache() } returns null
    }

    @Before
    public fun setUp() {
        mockkObject(Airship)
        every { Airship.imageLoader } returns SolidRedImageLoader
    }

    @After
    public fun tearDown() {
        unmockkObject(Airship)
    }

    @Test
    public fun testPlanKeepsTheLastImageForTheViewItself() {
        val plan = StackItemPlan.of(items(GREEN_SHAPE, IMAGE, BLUE_HALF_SHAPE))

        assertTrue(plan.main is StackItemInfo.ImageItem)
        assertEquals(1, plan.below.size)
        assertEquals(1, plan.above.size)
    }

    @Test
    public fun testPlanOfShapesOnlyHasNoMainItem() {
        val plan = StackItemPlan.of(items(GREEN_SHAPE, BLUE_HALF_SHAPE))

        assertNull(plan.main)
        assertEquals(2, plan.below.size)
        assertTrue(plan.above.isEmpty())
    }

    @Test
    public fun testViewDrawsAShapeOverAnImage() {
        val view = render(stackImageView(IMAGE, BLUE_HALF_SHAPE))

        assertEquals(Color.RED, view.pixel(EDGE, EDGE))
        assertEquals(Color.BLUE, view.pixel(BOX / 2, BOX / 2))
    }

    @Test
    public fun testViewDrawsEveryShape() {
        val view = render(stackImageView(GREEN_SHAPE, BLUE_HALF_SHAPE))

        assertEquals(Color.GREEN, view.pixel(EDGE, EDGE))
        assertEquals(Color.BLUE, view.pixel(BOX / 2, BOX / 2))
    }

    @Test
    public fun testViewDrawsAnImageOverItsBaseShape() {
        val view = render(stackImageView(GREEN_SHAPE, HALF_IMAGE))

        assertEquals(Color.GREEN, view.pixel(EDGE, EDGE))
        assertEquals(Color.RED, view.pixel(BOX / 2, BOX / 2))
    }

    @Test
    public fun testButtonDrawsAShapeOverAnImage() {
        val view = render(stackImageButton(IMAGE, BLUE_HALF_SHAPE))

        assertEquals(Color.RED, view.pixel(EDGE, EDGE))
        assertEquals(Color.BLUE, view.pixel(BOX / 2, BOX / 2))
    }

    @Test
    public fun testButtonDrawsEveryShapeUnderItsTapTarget() {
        val view = render(stackImageButton(GREEN_SHAPE, BLUE_HALF_SHAPE))

        assertEquals(Color.GREEN, view.pixel(EDGE, EDGE))
        assertEquals(Color.BLUE, view.pixel(BOX / 2, BOX / 2))
        val group = view as ViewGroup
        assertTrue(group.getChildAt(group.childCount - 1) is CropImageButton)
    }

    @Test
    public fun testButtonDrawsAnImageOverItsBaseShape() {
        val view = render(stackImageButton(GREEN_SHAPE, HALF_IMAGE))

        assertEquals(Color.GREEN, view.pixel(EDGE, EDGE))
        assertEquals(Color.RED, view.pixel(BOX / 2, BOX / 2))
    }

    @Test
    public fun testViewDrawsItsLeadingShapeOverItsBackgroundColor() {
        val view = render(stackImageView(BLUE_HALF_SHAPE, background = YELLOW_BACKGROUND))

        assertEquals(Color.YELLOW, view.pixel(EDGE, EDGE))
        assertEquals(Color.BLUE, view.pixel(BOX / 2, BOX / 2))
    }

    @Test
    public fun testButtonDrawsItsLeadingShapeOverItsBackgroundColor() {
        val view = render(stackImageButton(BLUE_HALF_SHAPE, background = YELLOW_BACKGROUND))

        assertEquals(Color.YELLOW, view.pixel(EDGE, EDGE))
        assertEquals(Color.BLUE, view.pixel(BOX / 2, BOX / 2))
    }

    private fun items(vararg items: String): List<StackItemInfo> =
        JsonValue.parseString("[ ${items.joinToString()} ]").requireList().map {
            StackItemInfo.fromJson(it)
        }

    private fun stackImageView(vararg items: String, background: Background? = null): View {
        val info = StackImageViewInfo(
            JsonValue.parseString(
                """{ "type": "stack_image_view", "identifier": "stack", "items": [ ${items.joinToString()} ] }"""
            ).requireMap()
        )
        val model = StackImageViewModel(info, mockk<ModelEnvironment>(relaxed = true), ModelProperties(pagerPageId = null))
        return StackImageView(context, model, viewEnvironment, itemProperties = null).also {
            background?.let { model.listener!!.setBackground(null, it) }
        }
    }

    private fun stackImageButton(vararg items: String, background: Background? = null): View {
        val info = StackImageButtonInfo(
            JsonValue.parseString(
                """
                {
                  "type": "stack_image_button",
                  "identifier": "button",
                  "tap_effect": { "type": "none" },
                  "items": [ ${items.joinToString()} ]
                }
                """
            ).requireMap()
        )
        val model = StackImageButtonModel(
            info,
            formState = null,
            pagerState = null,
            environment = mockk(relaxed = true),
            properties = ModelProperties(pagerPageId = null)
        )
        return StackImageButtonView(context, model, viewEnvironment, itemProperties = null).also {
            background?.let { model.listener!!.setBackground(null, it) }
        }
    }

    /**
     * Attaches [view] at [BOX] square, which loads its images, and lays it out.
     *
     * @param view the stack to attach.
     * @return [view], laid out.
     */
    private fun render(view: View): View {
        activity.setContentView(view, LayoutParams(BOX, BOX))
        shadowOf(Looper.getMainLooper()).idle()
        view.measure(
            View.MeasureSpec.makeMeasureSpec(BOX, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(BOX, View.MeasureSpec.EXACTLY)
        )
        view.layout(0, 0, BOX, BOX)
        return view
    }

    private fun View.pixel(x: Int, y: Int): Int {
        val bitmap = Bitmap.createBitmap(BOX, BOX, Bitmap.Config.ARGB_8888)
        draw(Canvas(bitmap))
        return bitmap.getPixel(x, y)
    }

    private object SolidRedImageLoader : ImageLoader {
        override fun load(context: Context, imageView: ImageView, imageRequestOptions: ImageRequestOptions) {
            val bitmap = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.RED)
            imageView.setImageDrawable(BitmapDrawable(context.resources, bitmap))
            imageRequestOptions.callback?.onImageLoaded(true)
        }
    }

    private companion object {
        private const val BOX = 100

        /** Inside the box but outside its centred half. */
        private const val EDGE = 10

        private fun shape(hex: String, scale: Double): String = """
            {
              "type": "shape",
              "shape": {
                "type": "rectangle",
                "scale": $scale,
                "aspect_ratio": 1,
                "color": { "default": { "type": "hex", "hex": "$hex", "alpha": 1 } }
              }
            }
        """

        private val YELLOW_BACKGROUND = Background(
            color = ThomasColor.fromJson(
                JsonValue.parseString("""{ "default": { "type": "hex", "hex": "#FFFF00", "alpha": 1 } }""")
            ),
            border = null
        )

        private val GREEN_SHAPE = shape("#00FF00", 1.0)
        private val BLUE_HALF_SHAPE = shape("#0000FF", 0.5)

        private const val IMAGE = """
            { "type": "image_url", "url": "https://example.com/image.png", "media_fit": "fit_crop" }
        """

        private const val HALF_IMAGE = """
            { "type": "image_url", "url": "https://example.com/image.png", "media_fit": "fit_crop", "scale": 0.5 }
        """
    }
}
