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
import com.urbanairship.android.layout.environment.State
import com.urbanairship.android.layout.environment.ThomasCapabilities
import com.urbanairship.android.layout.environment.ThomasState
import com.urbanairship.android.layout.environment.ViewEnvironment
import com.urbanairship.android.layout.info.StackImageButtonInfo
import com.urbanairship.android.layout.info.StackImageViewInfo
import com.urbanairship.android.layout.model.Background
import com.urbanairship.android.layout.model.BaseModel
import com.urbanairship.android.layout.model.ModelProperties
import com.urbanairship.android.layout.model.StackImageButtonModel
import com.urbanairship.android.layout.model.StackImageViewModel
import com.urbanairship.android.layout.property.Color as ThomasColor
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

/** A stack view shows exactly its current items, over its own background, whatever they replaced. */
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
public class StackImageItemsChangeTest {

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
    public fun testViewBackgroundSurvivesStateUpdates() {
        val (view, listener) = stackImageView(items = rect(BLUE, scale = 0.5), override = rect(GREEN, scale = 0.5))
        listener.setBackground(null, YELLOW_BACKGROUND)

        listener.onStateUpdated(stateWhere(ON to "no"))
        assertEquals(Color.YELLOW, view.pixel(CORNER, CORNER))

        listener.onStateUpdated(stateWhere(ON to "yes"))
        assertEquals(Color.YELLOW, view.pixel(CORNER, CORNER))
    }

    @Test
    public fun testViewDropsItsBaseShapeWhenAnOverrideHasNone() {
        val (view, listener) = stackImageView(items = rect(BLUE), override = "")

        listener.onStateUpdated(stateWhere(ON to "yes"))
        assertEquals(Color.TRANSPARENT, view.pixel(CENTER, CENTER))
    }

    @Test
    public fun testViewDropsItsBaseShapeButKeepsItsBackground() {
        val (view, listener) = stackImageView(items = rect(BLUE), override = "")
        listener.setBackground(null, YELLOW_BACKGROUND)

        listener.onStateUpdated(stateWhere(ON to "yes"))
        assertEquals(Color.YELLOW, view.pixel(CENTER, CENTER))
    }

    @Test
    public fun testViewRemovesItsImageWhenAnOverrideHasNone() {
        val (view, listener) = stackImageView(items = IMAGE, override = rect(GREEN))

        listener.onStateUpdated(stateWhere(ON to "yes"))
        assertEquals(Color.GREEN, view.pixel(CENTER, CENTER))
    }

    @Test
    public fun testButtonClearsItsImageWhenAnOverrideHasNone() {
        val (view, listener) = stackImageButton(items = IMAGE, override = rect(GREEN))

        listener.onStateUpdated(stateWhere(ON to "yes"))
        assertEquals(Color.GREEN, view.pixel(CENTER, CENTER))
    }

    @Test
    public fun testViewDrawsAnImageUntintedAfterAnIcon() {
        val (view, listener) = stackImageView(items = ICON, override = IMAGE)

        listener.onStateUpdated(stateWhere(ON to "yes"))
        assertEquals(Color.RED, view.pixel(CENTER, CENTER))
    }

    @Test
    public fun testButtonDrawsAnImageUntintedAfterAnIcon() {
        val (view, listener) = stackImageButton(items = ICON, override = IMAGE)

        listener.onStateUpdated(stateWhere(ON to "yes"))
        assertEquals(Color.RED, view.pixel(CENTER, CENTER))
    }

    @Test
    public fun testViewReloadsAnImageAfterAnIconReplacedIt() {
        val (view, listener) = stackImageView(items = IMAGE, override = ICON)

        listener.onStateUpdated(stateWhere(ON to "yes"))
        listener.onStateUpdated(stateWhere(ON to "no"))
        assertEquals(Color.RED, view.pixel(CENTER, CENTER))
    }

    @Test
    public fun testButtonReloadsAnImageAfterAnIconReplacedIt() {
        val (view, listener) = stackImageButton(items = IMAGE, override = ICON)

        listener.onStateUpdated(stateWhere(ON to "yes"))
        listener.onStateUpdated(stateWhere(ON to "no"))
        assertEquals(Color.RED, view.pixel(CENTER, CENTER))
    }

    @Test
    public fun testViewKeepsAnIconWhenAStaleImageArrivesAfterIt() {
        every { Airship.imageLoader } returns GlideOrderImageLoader
        val (view, listener) = stackImageView(items = IMAGE, override = ICON)

        listener.onStateUpdated(stateWhere(ON to "yes"))
        GlideOrderImageLoader.finish()
        assertEquals(Color.TRANSPARENT, view.pixel(CENTER, CORNER))
    }

    @Test
    public fun testButtonStaysEmptyWhenAStaleImageArrivesAfterIt() {
        every { Airship.imageLoader } returns GlideOrderImageLoader
        val (view, listener) = stackImageButton(items = IMAGE, override = rect(GREEN))

        listener.onStateUpdated(stateWhere(ON to "yes"))
        GlideOrderImageLoader.finish()
        assertEquals(Color.GREEN, view.pixel(CENTER, CENTER))
    }

    @Test
    public fun testViewKeepsItsImageLayersWhenOnlyTheDescriptionChanges() {
        val loads = CountingImageLoader()
        every { Airship.imageLoader } returns loads
        val (view, listener) = stackImageView(items = "$IMAGE, $ICON", override = null)
        view.pixel(CENTER, CENTER)
        val before = loads.count

        listener.onStateUpdated(stateWhere(ON to "yes"))
        view.pixel(CENTER, CENTER)
        assertEquals(before, loads.count)
    }

    @Test
    public fun testButtonKeepsItsImageLayersWhenOnlyTheDescriptionChanges() {
        val loads = CountingImageLoader()
        every { Airship.imageLoader } returns loads
        val (view, listener) = stackImageButton(items = "$IMAGE, $ICON", override = null)
        view.pixel(CENTER, CENTER)
        val before = loads.count

        listener.onStateUpdated(stateWhere(ON to "yes"))
        view.pixel(CENTER, CENTER)
        assertEquals(before, loads.count)
    }

    @Test
    public fun testViewRefitsTheSameImageWhenAnOverrideChangesItsFit() {
        every { Airship.imageLoader } returns WideRedImageLoader
        val (view, listener) = stackImageView(items = IMAGE, override = IMAGE_CENTER_INSIDE)
        assertEquals(Color.RED, view.pixel(CENTER, CORNER))

        listener.onStateUpdated(stateWhere(ON to "yes"))
        assertEquals(Color.TRANSPARENT, view.pixel(CENTER, CORNER))
    }

    @Test
    public fun testButtonRefitsTheSameImageWhenAnOverrideChangesItsFit() {
        every { Airship.imageLoader } returns WideRedImageLoader
        val (view, listener) = stackImageButton(items = IMAGE, override = IMAGE_CENTER_INSIDE)
        assertEquals(Color.RED, view.pixel(CENTER, CORNER))

        listener.onStateUpdated(stateWhere(ON to "yes"))
        assertEquals(Color.TRANSPARENT, view.pixel(CENTER, CORNER))
    }

    @Test
    public fun testViewShowsTheNewImageWhenAnUncancelledOldLoadLandsLast() {
        val loader = UncancelledImageLoader()
        every { Airship.imageLoader } returns loader
        val (view, listener) = stackImageView(items = IMAGE, override = OTHER_IMAGE)

        listener.onStateUpdated(stateWhere(ON to "yes"))
        loader.finish(OTHER_URL)
        loader.finish(IMAGE_URL)
        loader.finish(OTHER_URL)
        assertEquals(Color.GREEN, view.pixel(CENTER, CENTER))
    }

    @Test
    public fun testButtonShowsTheNewImageWhenAnUncancelledOldLoadLandsLast() {
        val loader = UncancelledImageLoader()
        every { Airship.imageLoader } returns loader
        val (view, listener) = stackImageButton(items = IMAGE, override = OTHER_IMAGE)

        listener.onStateUpdated(stateWhere(ON to "yes"))
        loader.finish(OTHER_URL)
        loader.finish(IMAGE_URL)
        loader.finish(OTHER_URL)
        assertEquals(Color.GREEN, view.pixel(CENTER, CENTER))
    }

    @Test
    public fun testAShapeAddsNoHeightToAnAutoSizedView() {
        val imageOnly = autoHeight(stackImageView(items = IMAGE, override = null).first)
        val shapeAndImage = autoHeight(stackImageView(items = "${rect(BLUE)}, $IMAGE", override = null).first)

        assertEquals(imageOnly, shapeAndImage)
    }

    @Test
    public fun testAShapeAddsNoHeightToAnAutoSizedButton() {
        val imageOnly = autoHeight(stackImageButton(items = IMAGE, override = null).first)
        val shapeAndImage = autoHeight(stackImageButton(items = "${rect(BLUE)}, $IMAGE", override = null).first)

        assertEquals(imageOnly, shapeAndImage)
    }

    private fun stackImageView(items: String, override: String?): Pair<View, BaseModel.Listener> {
        val info = StackImageViewInfo(JsonValue.parseString(json("stack_image_view", items, override)).requireMap())
        val model = StackImageViewModel(info, mockk(relaxed = true), ModelProperties(pagerPageId = null))
        val view = render(StackImageView(context, model, viewEnvironment, itemProperties = null))
        return view to model.listener!!
    }

    private fun stackImageButton(items: String, override: String?): Pair<View, BaseModel.Listener> {
        val info = StackImageButtonInfo(JsonValue.parseString(json("stack_image_button", items, override)).requireMap())
        val model = StackImageButtonModel(
            info,
            formState = null,
            pagerState = null,
            environment = mockk(relaxed = true),
            properties = ModelProperties(pagerPageId = null)
        )
        val view = render(StackImageButtonView(context, model, viewEnvironment, itemProperties = null))
        return view to model.listener!!
    }

    /**
     * A stack whose [override] items, or with none only its description, apply when [ON] is "yes".
     *
     * @param type the view type.
     * @param items the declared items, as JSON.
     * @param override the override items, as JSON, or null to override only the description.
     * @return the view, as JSON.
     */
    private fun json(type: String, items: String, override: String?): String {
        val key = if (override == null) "content_description" else "items"
        val value = if (override == null) "\"on\"" else "[ $override ]"
        return """
            {
              "type": "$type",
              "identifier": "stack",
              "tap_effect": { "type": "none" },
              "content_description": "off",
              "items": [ $items ],
              "view_overrides": {
                "$key": [{
                  "when_state_matches": { "scope": ["$ON"], "value": { "equals": "yes" } },
                  "value": $value
                }]
              }
            }
        """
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
        relayout(view)
        return view
    }

    /**
     * Returns the height [view] takes when offered up to [BOX] tall at [BOX] wide.
     *
     * @param view the stack to measure.
     * @return its measured height.
     */
    private fun autoHeight(view: View): Int {
        view.measure(
            View.MeasureSpec.makeMeasureSpec(BOX, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(BOX * 5, View.MeasureSpec.AT_MOST)
        )
        return view.measuredHeight
    }

    private fun relayout(view: View) {
        view.measure(
            View.MeasureSpec.makeMeasureSpec(BOX, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(BOX, View.MeasureSpec.EXACTLY)
        )
        view.layout(0, 0, BOX, BOX)
    }

    private fun View.pixel(x: Int, y: Int): Int {
        shadowOf(Looper.getMainLooper()).idle()
        relayout(this)
        val bitmap = Bitmap.createBitmap(BOX, BOX, Bitmap.Config.ARGB_8888)
        draw(Canvas(bitmap))
        return bitmap.getPixel(x, y)
    }

    /**
     * A state whose layout scope holds [entry], which is what an override matches against.
     *
     * @param entry the key and value to hold.
     * @return the state.
     */
    private fun stateWhere(entry: Pair<String, String>): ThomasState = ThomasState(
        layout = State.Layout(identifier = "test-layout").apply {
            state = mapOf(entry.first to JsonValue.wrap(entry.second))
        },
        form = null,
        pager = null,
        video = null,
        asyncView = null,
        capabilities = ThomasCapabilities.NONE
    )

    /** Holds each load until [finish], then reports it before setting the image, as Glide does. */
    private object GlideOrderImageLoader : ImageLoader {
        private val pending = mutableListOf<Pair<ImageView, ImageRequestOptions>>()

        override fun load(context: Context, imageView: ImageView, imageRequestOptions: ImageRequestOptions) {
            pending.add(imageView to imageRequestOptions)
        }

        fun finish() {
            val loads = pending.toList()
            pending.clear()
            loads.forEach { (imageView, options) ->
                options.callback?.onImageLoaded(true)
                val bitmap = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(Color.RED)
                imageView.setImageDrawable(BitmapDrawable(imageView.resources, bitmap))
            }
        }
    }

    private class CountingImageLoader : ImageLoader {
        var count = 0

        override fun load(context: Context, imageView: ImageView, imageRequestOptions: ImageRequestOptions) {
            count++
            SolidRedImageLoader.load(context, imageView, imageRequestOptions)
        }
    }

    /** A red image twice as wide as it is tall, so a fit that letterboxes leaves the top clear. */
    private object WideRedImageLoader : ImageLoader {
        override fun load(context: Context, imageView: ImageView, imageRequestOptions: ImageRequestOptions) {
            val bitmap = Bitmap.createBitmap(20, 10, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.RED)
            imageView.setImageDrawable(BitmapDrawable(context.resources, bitmap))
            imageRequestOptions.callback?.onImageLoaded(true)
        }
    }

    /**
     * Holds loads until [finish] and never cancels one, drawing [OTHER_URL] green and anything else red.
     */
    private class UncancelledImageLoader : ImageLoader {
        private val pending = mutableListOf<Pair<ImageView, ImageRequestOptions>>()

        override fun load(context: Context, imageView: ImageView, imageRequestOptions: ImageRequestOptions) {
            pending.add(imageView to imageRequestOptions)
        }

        /**
         * Reports, then draws, the oldest pending load of [url], as Glide does.
         *
         * @param url the URL whose load finishes.
         */
        fun finish(url: String) {
            val index = pending.indexOfFirst { it.second.url == url }
            if (index < 0) return
            val (imageView, options) = pending.removeAt(index)
            options.callback?.onImageLoaded(true)
            val bitmap = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(if (url == OTHER_URL) Color.GREEN else Color.RED)
            imageView.setImageDrawable(BitmapDrawable(imageView.resources, bitmap))
            shadowOf(Looper.getMainLooper()).idle()
        }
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
        private const val CENTER = BOX / 2

        /** Inside the box, outside a centred half-size shape. */
        private const val CORNER = 5
        private const val ON = "on"
        private const val BLUE = "#0000FF"
        private const val GREEN = "#00FF00"

        private val YELLOW_BACKGROUND = Background(
            color = ThomasColor.fromJson(
                JsonValue.parseString("""{ "default": { "type": "hex", "hex": "#FFFF00", "alpha": 1 } }""")
            ),
            border = null
        )

        private const val IMAGE_URL = "https://example.com/image.png"
        private const val OTHER_URL = "https://example.com/other.png"

        private const val IMAGE = """
            { "type": "image_url", "url": "$IMAGE_URL", "media_fit": "center_crop" }
        """

        /** A second image, at another URL. */
        private const val OTHER_IMAGE = """
            { "type": "image_url", "url": "$OTHER_URL", "media_fit": "center_crop" }
        """

        /** [IMAGE] again, letterboxed instead of cropped. */
        private const val IMAGE_CENTER_INSIDE = """
            { "type": "image_url", "url": "https://example.com/image.png", "media_fit": "center_inside" }
        """

        /** A blue cross through the centre of the box. */
        private const val ICON = """
            {
              "type": "icon",
              "icon": {
                "type": "icon",
                "icon": "close",
                "scale": 1,
                "color": { "default": { "type": "hex", "hex": "#0000FF", "alpha": 1 } }
              }
            }
        """

        private fun rect(hex: String, scale: Double = 1.0) = """
            {
              "type": "shape",
              "shape": {
                "type": "rectangle",
                "scale": $scale,
                "color": { "default": { "type": "hex", "hex": "$hex", "alpha": 1 } }
              }
            }
        """
    }
}
