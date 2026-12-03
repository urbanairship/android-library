/* Copyright Airship and Contributors */
package com.urbanairship.android.layout.view

import com.urbanairship.android.layout.property.SelectorEnvironment
import android.content.Context
import android.view.View
import android.widget.FrameLayout
import android.widget.FrameLayout.LayoutParams.MATCH_PARENT
import android.widget.ImageButton
import android.widget.ImageView.ScaleType.FIT_CENTER
import androidx.core.content.ContextCompat
import androidx.core.view.doOnAttach
import androidx.core.view.isVisible
import com.urbanairship.Airship
import com.urbanairship.UALog
import com.urbanairship.android.layout.R
import com.urbanairship.android.layout.environment.ThomasState
import com.urbanairship.android.layout.environment.ViewEnvironment
import com.urbanairship.android.layout.info.StackItemInfo
import com.urbanairship.android.layout.model.Background
import com.urbanairship.android.layout.model.BaseModel
import com.urbanairship.android.layout.model.ButtonModel
import com.urbanairship.android.layout.model.ImageButtonModel
import com.urbanairship.android.layout.model.ItemProperties
import com.urbanairship.android.layout.model.LabelModel
import com.urbanairship.android.layout.model.StackImageButtonModel
import com.urbanairship.android.layout.model.StackImageState
import com.urbanairship.android.layout.model.resolveState
import com.urbanairship.android.layout.property.CheckboxStyle
import com.urbanairship.android.layout.property.HorizontalPosition
import com.urbanairship.android.layout.property.Image
import com.urbanairship.android.layout.property.MediaFit
import com.urbanairship.android.layout.property.TapEffect
import com.urbanairship.android.layout.util.LayoutUtils
import com.urbanairship.android.layout.util.ResourceUtils
import com.urbanairship.android.layout.util.ResourceUtils.dpToPx
import com.urbanairship.android.layout.util.ThomasImageSizeResolver
import com.urbanairship.android.layout.util.debouncedClicks
import com.urbanairship.android.layout.util.ifNotEmpty
import com.urbanairship.android.layout.widget.CropImageButton
import com.urbanairship.android.layout.widget.ShapeButton
import com.urbanairship.android.layout.widget.TappableView
import com.urbanairship.images.ImageRequestOptions
import kotlinx.coroutines.flow.Flow

internal class StackImageButtonView(
    context: Context,
    private val model: StackImageButtonModel,
    private val viewEnvironment: ViewEnvironment,
    private val itemProperties: ItemProperties?,
) : FrameLayout(context), BaseView, TappableView, EnvironmentConditionsSensitive {

    private var visibilityChangeListener: BaseView.VisibilityChangeListener? = null

    private val layers = StackItemLayers(this, viewEnvironment, itemProperties)

    private var lastState: StackImageState? = null

    /** The state its items were last rendered for. */
    private var currentState: ThomasState? = null

    private val button: CropImageButton by lazy { makeImageButton(model) }

    init {
        updateButton(null)

        model.listener = object : ButtonModel.Listener {
            override fun setEnabled(enabled: Boolean) {
                if (button.isEnabled != enabled) {
                    button.isEnabled = enabled
                    this@StackImageButtonView.alpha = if (enabled) 1.0f else LayoutUtils.MATERIAL_ALPHA_DISABLED
                }
            }

            override fun onStateUpdated(state: ThomasState) {
                updateButton(state)
            }

            override fun setVisibility(visible: Boolean) {
                this@StackImageButtonView.isVisible = visible
            }

            override fun dismissSoftKeyboard() =
                LayoutUtils.dismissSoftKeyboard(this@StackImageButtonView)

            override fun setBackground(old: Background?, new: Background) {
                LayoutUtils.updateBackground(this@StackImageButtonView, old, new)
            }
        }
    }

    override fun taps(): Flow<Unit> = button.debouncedClicks()

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        visibilityChangeListener?.onVisibilityChanged(visibility)
        if (visibility == VISIBLE) layers.onVisible()
    }

    private fun makeImageButton(model: StackImageButtonModel): CropImageButton {
        return CropImageButton(context).apply {
            id = model.buttonViewId
            layoutParams = LayoutParams(MATCH_PARENT, MATCH_PARENT)
            adjustViewBounds = true

            // Clear any padding so that we can use the entire view area
            setPadding(0, 0, 0, 0)

            // Set the content description using resolved content description
            model.viewInfo.resolveState(null).resolveContentDescription(context)?.ifNotEmpty {
                contentDescription = it
            }
        }
    }

    /** Renders its items again, so their colors resolve for the new conditions. */
    override fun onEnvironmentConditionsChanged() {
        lastState = null
        updateButton(currentState)
    }

    private fun updateButton(state: ThomasState?) {
        currentState = state
        val resolvedState = model.viewInfo.resolveState(state)
        if (resolvedState == this.lastState) {
            return
        }

        // Only when the items change, so a description-only change doesn't reload every image layer.
        if (resolvedState.items != lastState?.items) {
            resolvedState.items?.let { renderItems(it) }
        }

        val newContentDescription = resolvedState.resolveContentDescription(context)
        if (newContentDescription != button.contentDescription) {
            button.contentDescription = newContentDescription
        }

        this.lastState = resolvedState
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
            else -> addEmptyButton()
        }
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

    /** Shows the button with nothing of its own to draw, so a stack of shapes still takes taps. */
    private fun addEmptyButton() {
        forgetImage()
        with(button) {
            setImageDrawable(null)
            imageTintList = null
        }
        applyIconRippleEffect(button, model.viewInfo.tapEffect)
        if (button.parent == null) {
            addView(button, layers.mainIndex)
        }
    }

    private fun createOrUpdateIcon(icon: Image.Icon) {
        forgetImage()
        with(button) {
            scaleType = FIT_CENTER
            contentScale = 1f
            setImageDrawable(icon.getDrawable(context, isEnabled))
            imageTintList =
                LayoutUtils.pressedColorStateList(icon.tint.resolve(context))
        }
        applyIconRippleEffect(button, model.viewInfo.tapEffect)
        if (button.parent == null) {
            addView(button, layers.mainIndex)
        }
    }

    private fun applyFit(item: StackItemInfo.ImageItem) {
        if (item.mediaFit == MediaFit.FIT_CROP) {
            button.setParentLayoutParams(layoutParams)
            button.setImagePosition(item.cropPosition)
        } else {
            button.scaleType = item.mediaFit.scaleType
        }
    }

    /** The URL [createOrUpdateImage] last loaded, so rendering again doesn't reload the same image. */
    private var loadedImageUrl: String? = null

    private fun createOrUpdateImage(item: StackItemInfo.ImageItem) {
        button.contentScale = item.scale
        val resolvedUrl = item.resolveUrl(SelectorEnvironment.from(context))
        if (resolvedUrl == loadedImageUrl) {
            // The same image can come back with a different fit or position.
            val generation = imageGeneration
            doOnAttach { if (generation == imageGeneration) applyFit(item) }
            return
        }
        // An icon left in place would show untinted at the image's scale until the image arrives.
        if (loadedImageUrl == null) button.setImageDrawable(null)
        forgetImage()
        loadedImageUrl = resolvedUrl
        val generation = imageGeneration
        button.imageTintList = null
        val cached = viewEnvironment.imageCache()?.get(resolvedUrl)
        val url = cached?.path ?: resolvedUrl

        doOnAttach {
            if (generation != imageGeneration) return@doOnAttach
            applyFit(item)

            applyImageRippleEffect(button, model.viewInfo.tapEffect, model.viewInfo.border?.radii { dpToPx(context, it) })

            if (button.parent == null) {
                addView(button, layers.mainIndex)
            }

            var isLoaded = false

            fun loadImage(url: String) = Airship.imageLoader.load(context,
                button,
                ImageRequestOptions.newBuilder(url)
                    .setImageSizeResolver(ThomasImageSizeResolver(itemProperties?.size, cached?.size))
                    .setImageLoadedCallback { success ->
                        if (generation != imageGeneration) {
                            // Posted: Glide sets the stale drawable after this callback returns.
                            post { redrawOverStaleLoad(resolvedUrl) }
                        } else if (success) {
                            isLoaded = true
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

    private fun applyImageRippleEffect(view: ImageButton, tapEffect: TapEffect, radii: FloatArray?) {
        when (tapEffect) {
            is TapEffect.Default ->
                LayoutUtils.applyImageButtonRippleAndTint(view, radii)
            is TapEffect.None ->
                view.background = null
        }
    }

    private fun applyIconRippleEffect(view: ImageButton, tapEffect: TapEffect) {
        view.background = when (tapEffect) {
            is TapEffect.Default ->
                ContextCompat.getDrawable(context, R.drawable.ua_layout_imagebutton_ripple)
            is TapEffect.None -> null
        }
    }
}
