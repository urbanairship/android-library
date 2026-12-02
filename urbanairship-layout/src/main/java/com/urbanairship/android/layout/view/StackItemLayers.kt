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
 * How a stack's items are split for drawing: a leading shape becomes the view's own background, the
 * last icon or image is drawn by the view's own image, and every other item is a child view of its
 * own, so all of them are drawn in order with index 0 at the bottom.
 *
 * @property base The first item, when it's a shape.
 * @property main The last icon or image item.
 * @property below The items between [base] and [main], bottom first.
 * @property above The items after [main], bottom first.
 */
internal data class StackItemPlan(
    val base: StackItemInfo.ShapeItem?,
    val main: StackItemInfo?,
    val below: List<StackItemInfo>,
    val above: List<StackItemInfo>,
) {
    internal companion object {
        fun of(items: List<StackItemInfo>): StackItemPlan {
            val base = items.firstOrNull() as? StackItemInfo.ShapeItem
            val start = if (base == null) 0 else 1
            val mainIndex = items.indexOfLast {
                it is StackItemInfo.IconItem || it is StackItemInfo.ImageItem
            }
            if (mainIndex < start) {
                return StackItemPlan(base, null, items.drop(start), emptyList())
            }
            return StackItemPlan(
                base = base,
                main = items[mainIndex],
                below = items.subList(start, mainIndex),
                above = items.drop(mainIndex + 1),
            )
        }
    }
}

/**
 * Draws a stack's [StackItemPlan.below] and [StackItemPlan.above] items as children of [host], on
 * either side of the host's own image view. None of them takes taps or accessibility focus.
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
        is StackItemInfo.ShapeItem -> View(context).apply {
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
                            if (!success) {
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
