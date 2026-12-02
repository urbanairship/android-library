/* Copyright Airship and Contributors */
package com.urbanairship.android.layout.view

import android.content.Context
import android.content.res.ColorStateList
import android.view.View
import android.widget.FrameLayout
import android.widget.FrameLayout.LayoutParams.MATCH_PARENT
import android.widget.ImageView
import android.widget.ImageView.ScaleType.FIT_CENTER
import androidx.core.view.doOnAttach
import com.urbanairship.Airship
import com.urbanairship.UALog
import com.urbanairship.android.layout.environment.ViewEnvironment
import com.urbanairship.android.layout.info.StackItemInfo
import com.urbanairship.android.layout.model.ItemProperties
import com.urbanairship.android.layout.property.Image
import com.urbanairship.android.layout.property.MediaFit
import com.urbanairship.android.layout.property.SelectorEnvironment
import com.urbanairship.android.layout.util.ThomasImageSizeResolver
import com.urbanairship.android.layout.widget.CropImageView
import com.urbanairship.images.ImageRequestOptions

/**
 * Splits a stack's items for drawing, so that all of them draw in order with index 0 at the bottom.
 *
 * The last icon or image is drawn by the view's own image, and every other item is a child view of
 * its own, above the view's own background and inside its border.
 *
 * @property main The last icon or image item.
 * @property below The items before [main], bottom first.
 * @property above The items after [main], bottom first.
 */
internal data class StackItemPlan(
    val main: StackItemInfo?,
    val below: List<StackItemInfo>,
    val above: List<StackItemInfo>,
) {
    internal companion object {
        fun of(items: List<StackItemInfo>): StackItemPlan {
            val mainIndex = items.indexOfLast {
                it is StackItemInfo.IconItem || it is StackItemInfo.ImageItem
            }
            if (mainIndex < 0) {
                return StackItemPlan(null, items, emptyList())
            }
            return StackItemPlan(
                main = items[mainIndex],
                below = items.subList(0, mainIndex),
                above = items.drop(mainIndex + 1),
            )
        }
    }
}

/**
 * Draws a stack's [StackItemPlan.below] and [StackItemPlan.above] items as children of [host], on
 * either side of the host's own image view. None of them takes taps or accessibility focus.
 *
 * @param host The stack view, whose children this manages.
 * @param viewEnvironment The environment its images are cached in.
 * @param itemProperties The host's size, used to size image requests.
 */
internal class StackItemLayers(
    private val host: FrameLayout,
    private val viewEnvironment: ViewEnvironment,
    private val itemProperties: ItemProperties?,
) {
    private val context: Context = host.context
    private val layers = mutableListOf<View>()
    private val unloadedImages = mutableListOf<() -> Unit>()

    /** The child index the host's own image view goes at, above the layers drawn below it. */
    var mainIndex: Int = 0
        private set

    /**
     * Replaces every layer with [plan]'s.
     *
     * @param plan The items to draw.
     */
    fun render(plan: StackItemPlan) {
        layers.forEach(host::removeView)
        layers.clear()
        unloadedImages.clear()

        plan.below.forEachIndexed { index, item ->
            val view = makeLayer(item)
            layers.add(view)
            host.addView(view, index)
        }
        mainIndex = plan.below.size
        plan.above.forEach { item ->
            val view = makeLayer(item)
            layers.add(view)
            host.addView(view)
        }
    }

    /** Loads the images that couldn't load while the host was hidden. */
    fun onVisible() {
        val pending = unloadedImages.toList()
        unloadedImages.clear()
        pending.forEach { it() }
    }

    private fun makeLayer(item: StackItemInfo): View = when (item) {
        is StackItemInfo.ShapeItem -> ShapeLayerView(context).apply {
            background = item.shape.getDrawable(context)
        }
        is StackItemInfo.IconItem -> ImageView(context).apply {
            val icon = item.icon as Image.Icon
            scaleType = FIT_CENTER
            setImageDrawable(icon.getDrawable(context, true))
            imageTintList = ColorStateList.valueOf(icon.tint.resolve(context))
        }
        is StackItemInfo.ImageItem -> makeImageLayer(item)
    }.apply {
        layoutParams = FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)
        isClickable = false
        isFocusable = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun makeImageLayer(item: StackItemInfo.ImageItem): CropImageView {
        val imageView = CropImageView(context).apply {
            adjustViewBounds = true
            setPadding(0, 0, 0, 0)
            contentScale = item.scale
        }
        val resolvedUrl = item.resolveUrl(SelectorEnvironment.from(context))
        val cached = viewEnvironment.imageCache()?.get(resolvedUrl)
        val url = cached?.path ?: resolvedUrl

        imageView.doOnAttach {
            if (item.mediaFit == MediaFit.FIT_CROP) {
                imageView.setParentLayoutParams(host.layoutParams)
                imageView.setImagePosition(item.cropPosition)
            } else {
                imageView.scaleType = item.mediaFit.scaleType
            }

            fun load() {
                Airship.imageLoader.load(
                    context,
                    imageView,
                    ImageRequestOptions.newBuilder(url)
                        .setImageSizeResolver(ThomasImageSizeResolver(itemProperties?.size, cached?.size))
                        .setImageLoadedCallback { success ->
                            if (!success && imageView.parent == host) {
                                UALog.w { "Failed to load image: $url" }
                                unloadedImages.add(::load)
                            }
                        }
                        .build()
                )
            }
            load()
        }
        return imageView
    }
}

/** A shape layer that fills the stack without asking it for any size of its own. */
private class ShapeLayerView(context: Context) : View(context) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // Unlike a plain View, which takes all the room an auto-sized stack offers it.
        setMeasuredDimension(exactSizeOrZero(widthMeasureSpec), exactSizeOrZero(heightMeasureSpec))
    }

    private fun exactSizeOrZero(spec: Int): Int =
        if (MeasureSpec.getMode(spec) == MeasureSpec.EXACTLY) MeasureSpec.getSize(spec) else 0
}
