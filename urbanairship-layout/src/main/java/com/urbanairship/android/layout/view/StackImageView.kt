/* Copyright Airship and Contributors */
package com.urbanairship.android.layout.view

import com.urbanairship.android.layout.property.SelectorEnvironment
import android.content.Context
import android.view.View
import android.widget.FrameLayout
import android.widget.FrameLayout.LayoutParams.MATCH_PARENT
import android.widget.ImageView.ScaleType.FIT_CENTER
import androidx.core.view.doOnAttach
import androidx.core.view.isVisible
import com.urbanairship.Airship
import com.urbanairship.UALog
import com.urbanairship.android.layout.environment.ThomasState
import com.urbanairship.android.layout.environment.ViewEnvironment
import com.urbanairship.android.layout.info.StackItemInfo
import com.urbanairship.android.layout.model.Background
import com.urbanairship.android.layout.model.BaseModel
import com.urbanairship.android.layout.model.ItemProperties
import com.urbanairship.android.layout.model.StackImageState
import com.urbanairship.android.layout.model.StackImageViewModel
import com.urbanairship.android.layout.model.resolveState
import com.urbanairship.android.layout.property.Image
import com.urbanairship.android.layout.property.MediaFit
import com.urbanairship.android.layout.util.LayoutUtils
import com.urbanairship.android.layout.util.ResourceUtils
import com.urbanairship.android.layout.util.ThomasImageSizeResolver
import com.urbanairship.android.layout.util.ifNotEmpty
import com.urbanairship.android.layout.widget.CropImageView
import com.urbanairship.images.ImageRequestOptions

/**
 * Non-interactive visual counterpart to [StackImageButtonView].
 * Used for decorative elements, like a banner nub.
 */
internal class StackImageView(
    context: Context,
    private val model: StackImageViewModel,
    private val viewEnvironment: ViewEnvironment,
    private val itemProperties: ItemProperties?,
) : FrameLayout(context), BaseView, EnvironmentConditionsSensitive {

    private var visibilityChangeListener: BaseView.VisibilityChangeListener? = null

    private val layers = StackItemLayers(this, viewEnvironment, itemProperties)

    private val imageView: CropImageView by lazy { makeImageView() }

    private var lastState: StackImageState? = null

    /** The state its items were last rendered for. */
    private var currentState: ThomasState? = null

    init {
        model.contentDescription(context).ifNotEmpty { contentDescription = it }

        if (model.viewInfo.accessibilityHidden == true) {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        update(null)

        model.listener = object : BaseModel.Listener {
            override fun setEnabled(enabled: Boolean) {
                this@StackImageView.isEnabled = enabled
            }

            override fun onStateUpdated(state: ThomasState) = update(state)

            override fun setVisibility(visible: Boolean) {
                this@StackImageView.isVisible = visible
            }

            override fun setBackground(old: Background?, new: Background) {
                LayoutUtils.updateBackground(this@StackImageView, old, new)
            }
        }
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        visibilityChangeListener?.onVisibilityChanged(visibility)
        if (visibility == VISIBLE) layers.onVisible()
    }

    private fun makeImageView(): CropImageView {
        return CropImageView(context).apply {
            layoutParams = LayoutParams(MATCH_PARENT, MATCH_PARENT)
            adjustViewBounds = true
            isClickable = false

            // Clear any padding so that we can use the entire view area
            setPadding(0, 0, 0, 0)
        }
    }

    override fun onEnvironmentConditionsChanged() {
        lastState = null
        update(currentState)
    }

    private fun update(state: ThomasState?) {
        currentState = state
        val resolved = model.viewInfo.resolveState(state)
        if (resolved == lastState) return

        // Only when the items change, so a description-only change doesn't reload every image layer.
        if (resolved.items != lastState?.items) {
            resolved.items?.let { renderItems(it) }
        }

        val description = resolved.resolveContentDescription(context)
        if (description != contentDescription) {
            contentDescription = description
        }

        lastState = resolved
    }

    private fun renderItems(items: List<StackItemInfo>) {
        val plan = StackItemPlan.of(items)
        layers.render(plan)
        renderMain(plan.main)
    }

    /** The item [renderMain] last drew, which a stale image load is replaced with. */
    private var main: StackItemInfo? = null

    private fun renderMain(item: StackItemInfo?) {
        main = item
        when (item) {
            is StackItemInfo.IconItem -> createOrUpdateIcon(item.icon as Image.Icon)
            is StackItemInfo.ImageItem -> createOrUpdateImage(item)
            else -> removeImageView()
        }
    }

    private fun removeImageView() {
        forgetImage()
        imageView.setImageDrawable(null)
        removeView(imageView)
    }

    /**
     * Draws [main] again over a stale load's image, reloading it when it is a different image.
     *
     * A loader that doesn't cancel the earlier request lands the stale image on the same view.
     *
     * @param staleUrl the URL the stale load fetched.
     */
    private fun redrawOverStaleLoad(staleUrl: String) {
        val current = main
        if (current is StackItemInfo.ImageItem) {
            if (current.resolveUrl(SelectorEnvironment.from(context)) == staleUrl) return
            forgetImage()
        }
        renderMain(current)
    }

    /** Bumped whenever the image to show changes, so a load for an earlier one can tell it's stale. */
    private var imageGeneration = 0

    private fun forgetImage() {
        loadedImageUrl = null
        imageGeneration++
    }

    private fun createOrUpdateIcon(icon: Image.Icon) {
        forgetImage()
        with(imageView) {
            scaleType = FIT_CENTER
            contentScale = 1f
            setImageDrawable(icon.getDrawable(context, isEnabled))
            imageTintList = LayoutUtils.pressedColorStateList(icon.tint.resolve(context))
        }
        if (imageView.parent == null) {
            addView(imageView, layers.mainIndex)
        }
    }

    private fun applyFit(item: StackItemInfo.ImageItem) {
        if (item.mediaFit == MediaFit.FIT_CROP) {
            imageView.setParentLayoutParams(layoutParams)
            imageView.setImagePosition(item.cropPosition)
        } else {
            imageView.scaleType = item.mediaFit.scaleType
        }
    }

    /** The URL [createOrUpdateImage] last loaded, so rendering again doesn't reload the same image. */
    private var loadedImageUrl: String? = null

    private fun createOrUpdateImage(item: StackItemInfo.ImageItem) {
        imageView.contentScale = item.scale
        val resolvedUrl = item.resolveUrl(SelectorEnvironment.from(context))
        if (resolvedUrl == loadedImageUrl) {
            // The same image can come back with a different fit or position.
            val generation = imageGeneration
            doOnAttach { if (generation == imageGeneration) applyFit(item) }
            return
        }
        // An icon left in place would show untinted at the image's scale until the image arrives.
        if (loadedImageUrl == null) imageView.setImageDrawable(null)
        forgetImage()
        loadedImageUrl = resolvedUrl
        val generation = imageGeneration
        imageView.imageTintList = null
        val cached = viewEnvironment.imageCache()?.get(resolvedUrl)
        val url = cached?.path ?: resolvedUrl

        doOnAttach {
            if (generation != imageGeneration) return@doOnAttach
            applyFit(item)

            if (imageView.parent == null) {
                addView(imageView, layers.mainIndex)
            }

            var isLoaded = false

            fun loadImage(url: String) = Airship.imageLoader.load(context,
                imageView,
                ImageRequestOptions.newBuilder(url)
                    .setImageSizeResolver(ThomasImageSizeResolver(itemProperties?.size, cached?.size))
                    .setImageLoadedCallback { success ->
                        if (generation != imageGeneration) {
                            // Posted: Glide sets the stale drawable after this callback returns.
                            post { redrawOverStaleLoad(resolvedUrl) }
                        } else if (success) {
                            isLoaded = true
                        } else {
                            UALog.w { "Failed to load image: $url" }
                        }
                    }
                    .build()
            )

            loadImage(url)

            // Listen for visibility changes to load images for default GONE views,
            // once they become visible and have a measured size.
            visibilityChangeListener = object : BaseView.VisibilityChangeListener {
                override fun onVisibilityChanged(visibility: Int) {
                    if (visibility == VISIBLE && !isLoaded && generation == imageGeneration) {
                        loadImage(url)
                    }
                }
            }
        }
    }
}
