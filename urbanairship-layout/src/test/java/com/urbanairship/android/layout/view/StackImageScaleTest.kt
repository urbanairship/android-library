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
import android.view.ViewGroup.LayoutParams
import android.widget.ImageView
import com.urbanairship.Airship
import com.urbanairship.android.layout.environment.ModelEnvironment
import com.urbanairship.android.layout.environment.ViewEnvironment
import com.urbanairship.android.layout.info.StackImageButtonInfo
import com.urbanairship.android.layout.info.StackImageViewInfo
import com.urbanairship.android.layout.model.ModelProperties
import com.urbanairship.android.layout.model.StackImageButtonModel
import com.urbanairship.android.layout.model.StackImageViewModel
import com.urbanairship.android.layout.util.TestActivityRule
import com.urbanairship.images.ImageLoader
import com.urbanairship.images.ImageRequestOptions
import com.urbanairship.json.JsonValue
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode

/** An `image_url` stack item is drawn at its `scale` of the item's box, centred. */
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
public class StackImageScaleTest {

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
        every { Airship.imageLoader } returns SolidRedImageLoader(width = 10, height = 10)
    }

    @After
    public fun tearDown() {
        unmockkObject(Airship)
    }

    @Test
    public fun testStackImageViewDrawsTheImageAtItsScale() {
        val view = render(stackImageView(imageItem(scale = 0.5)))

        assertEquals(Color.TRANSPARENT, view.pixel(INSIDE_BOX_OUTSIDE_HALF, INSIDE_BOX_OUTSIDE_HALF))
        assertEquals(Color.RED, view.pixel(BOX / 2, BOX / 2))
    }

    @Test
    public fun testStackImageViewFillsTheBoxWithoutAScale() {
        val view = render(stackImageView(imageItem(scale = null)))

        assertEquals(Color.RED, view.pixel(INSIDE_BOX_OUTSIDE_HALF, INSIDE_BOX_OUTSIDE_HALF))
    }

    @Test
    public fun testStackImageButtonDrawsTheImageAtItsScale() {
        val view = render(stackImageButton(imageItem(scale = 0.5)))

        assertEquals(Color.TRANSPARENT, view.pixel(INSIDE_BOX_OUTSIDE_HALF, INSIDE_BOX_OUTSIDE_HALF))
        assertEquals(Color.RED, view.pixel(BOX / 2, BOX / 2))
    }

    @Test
    public fun testStackImageButtonFillsTheBoxWithoutAScale() {
        val view = render(stackImageButton(imageItem(scale = null)))

        assertEquals(Color.RED, view.pixel(INSIDE_BOX_OUTSIDE_HALF, INSIDE_BOX_OUTSIDE_HALF))
    }

    @Test
    public fun testStackImageViewClipsACroppedImageToItsScaledBox() {
        every { Airship.imageLoader } returns SolidRedImageLoader(width = 20, height = 10)
        val view = render(stackImageView(imageItem(scale = 0.5, mediaFit = "center_crop")))

        assertEquals(Color.TRANSPARENT, view.pixel(INSIDE_BOX_OUTSIDE_HALF, BOX / 2))
        assertEquals(Color.RED, view.pixel(BOX / 2, BOX / 2))
    }

    @Test
    public fun testStackImageButtonClipsACroppedImageToItsScaledBox() {
        every { Airship.imageLoader } returns SolidRedImageLoader(width = 20, height = 10)
        val view = render(stackImageButton(imageItem(scale = 0.5)))

        assertEquals(Color.TRANSPARENT, view.pixel(INSIDE_BOX_OUTSIDE_HALF, BOX / 2))
        assertEquals(Color.RED, view.pixel(BOX / 2, BOX / 2))
    }

    private fun stackImageView(item: String): View {
        val info = StackImageViewInfo(
            JsonValue.parseString(
                """{ "type": "stack_image_view", "identifier": "stack", "items": [ $item ] }"""
            ).requireMap()
        )
        val model = StackImageViewModel(info, mockk<ModelEnvironment>(relaxed = true), ModelProperties(pagerPageId = null))
        return StackImageView(context, model, viewEnvironment, itemProperties = null)
    }

    private fun stackImageButton(item: String): View {
        val info = StackImageButtonInfo(
            JsonValue.parseString(
                """
                {
                  "type": "stack_image_button",
                  "identifier": "button",
                  "tap_effect": { "type": "none" },
                  "items": [ $item ]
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
        return StackImageButtonView(context, model, viewEnvironment, itemProperties = null)
    }

    /**
     * Attaches [view] at [BOX] square, which loads its image, and lays it out.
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

    private class SolidRedImageLoader(private val width: Int, private val height: Int) : ImageLoader {
        override fun load(context: Context, imageView: ImageView, imageRequestOptions: ImageRequestOptions) {
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.RED)
            imageView.setImageDrawable(BitmapDrawable(context.resources, bitmap))
            imageRequestOptions.callback?.onImageLoaded(true)
        }
    }

    private companion object {
        private const val BOX = 100

        /** Inside the item's box but outside the centred half of it. */
        private const val INSIDE_BOX_OUTSIDE_HALF = 10

        private fun imageItem(scale: Double?, mediaFit: String = "fit_crop"): String = """
            {
              "type": "image_url",
              "url": "https://example.com/image.png",
              "media_fit": "$mediaFit"
              ${scale?.let { """, "scale": $it""" } ?: ""}
            }
        """
    }
}
