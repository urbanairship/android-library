package com.urbanairship.android.layout.view

import android.content.Context
import android.graphics.Canvas
import android.graphics.drawable.RippleDrawable
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.CheckBox
import android.widget.Checkable
import android.widget.FrameLayout
import android.widget.RadioButton
import android.widget.ToggleButton
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.isVisible
import com.urbanairship.R
import com.urbanairship.android.layout.environment.ThomasState
import com.urbanairship.android.layout.environment.ViewEnvironment
import com.urbanairship.android.layout.model.Background
import com.urbanairship.android.layout.model.BaseModel
import com.urbanairship.android.layout.model.BaseToggleLayoutModel
import com.urbanairship.android.layout.model.ItemProperties
import com.urbanairship.android.layout.property.Background as BackgroundLayer
import com.urbanairship.android.layout.util.LayoutUtils
import com.urbanairship.android.layout.util.cancelClickIfReleasedOnClickableDescendant
import com.urbanairship.android.layout.util.debouncedClicks
import com.urbanairship.android.layout.util.ifNotEmpty
import com.urbanairship.android.layout.util.isActionDown
import com.urbanairship.android.layout.util.isActionUp
import com.urbanairship.android.layout.util.isWithinBounds
import com.urbanairship.android.layout.util.isWithinClickableDescendantOf
import com.urbanairship.android.layout.widget.ShadowPassThrough
import com.urbanairship.android.layout.widget.BackgroundsPainter
import com.urbanairship.android.layout.widget.backgroundsBoxHeight
import com.urbanairship.android.layout.widget.backgroundsBoxWidth
import com.urbanairship.android.layout.widget.paintBackgroundsBox
import com.urbanairship.android.layout.widget.Clippable
import com.urbanairship.android.layout.widget.ClippableViewDelegate
import com.urbanairship.android.layout.widget.VideoBackgroundChildren
import com.urbanairship.android.layout.widget.TappableView
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

internal class ToggleLayoutView<T: BaseToggleLayoutModel<*, *>>(
    context: Context,
    val model: T,
    viewEnvironment: ViewEnvironment,
    val itemProperties: ItemProperties?,
    val type: ToggleLayoutType
) : FrameLayout(context), BaseView, TappableView, ShadowPassThrough, Checkable, Clippable {

    enum class ToggleLayoutType {
        SCORE,
        RADIO,
        CHECKBOX,
        BASIC
    }

    private val view = model.view.createView(context, viewEnvironment, itemProperties)

    override val shadowContent: View get() = view

    private val rippleAnimationDuration =
        resources.getInteger(android.R.integer.config_shortAnimTime).milliseconds

    private val clippableViewDelegate: ClippableViewDelegate = ClippableViewDelegate()

    // Never touched by measure/layout above -- see `BackgroundsPainter`.
    private val backgroundsPainter = BackgroundsPainter(context, viewEnvironment) {
        // postInvalidate(), not invalidate() -- the image loader's onImageLoaded callback
        // is not guaranteed to run on the UI thread, and invalidate() silently no-ops when
        // called off it.
        postInvalidate()
    }

    private val videoBackgrounds = VideoBackgroundChildren(
        layers = model.viewInfo.backgrounds.orEmpty().map { it to null },
        models = model.videoBackgroundModels,
        context = context,
        viewEnvironment = viewEnvironment
    )

    init {
        backgroundsPainter.backgrounds = model.viewInfo.backgrounds
        backgroundsPainter.attachedViewBackgrounds = videoBackgrounds.paintedByView
        videoBackgrounds.addTo(this)
        isClickable = true
        isFocusable = true

        LayoutUtils.applyToggleLayoutRippleEffect(this, model.viewInfo)

        addView(view, MATCH_PARENT, MATCH_PARENT)
        view.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS

        ViewCompat.setAccessibilityDelegate(this, object : AccessibilityDelegateCompat() {
            override fun onInitializeAccessibilityNodeInfo(
                host: View,
                info: AccessibilityNodeInfoCompat
            ) {
                super.onInitializeAccessibilityNodeInfo(host, info)

                info.className = accessibilityClassName
                info.isCheckable = host.isEnabled
                model.contentDescription(host.context)?.ifNotEmpty { info.contentDescription = it }

                if (host.isEnabled) {
                    @Suppress("DEPRECATION")
                    info.isChecked = model.isOn.value
                }

                var useSelected = when(type) {
                    ToggleLayoutType.SCORE -> true
                    ToggleLayoutType.RADIO -> true
                    ToggleLayoutType.CHECKBOX -> false
                    ToggleLayoutType.BASIC -> false
                }
                if (useSelected) {
                    info.stateDescription = if (isChecked) {
                        host.context.getString(R.string.ua_selected)
                    } else {
                        host.context.getString(R.string.ua_not_selected)
                    }
                }
            }
        })

        model.viewScope.launch {
            model.isOn.collect { isChecked ->
                updateToggleVisualState(isChecked)
            }
        }

        val baseBackground = this.background
        model.listener = object : BaseModel.Listener {
            // An image layer resolves its own `view_overrides` against this; a video layer is
            // its own `MediaModel` and gets the state through that.
            override fun onStateUpdated(state: ThomasState) {
                backgroundsPainter.state = state
            }

            override fun setVisibility(visible: Boolean) {
                this@ToggleLayoutView.isVisible = visible
            }

            override fun setEnabled(enabled: Boolean) {
                this@ToggleLayoutView.isEnabled = enabled
            }

            override fun setBackground(old: Background?, new: Background) {
                LayoutUtils.updateBackground(this@ToggleLayoutView, baseBackground, old, new)
            }
        }
    }

    /** True while a press that began within this view (and not on a clickable descendant) is in progress. */
    private var pressStartedWithinSelf = false

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        when {
            event.isActionDown ->
                pressStartedWithinSelf = event.isWithinBounds(this) && !event.isWithinClickableDescendantOf(view)

            event.isActionUp && pressStartedWithinSelf &&
                    event.isWithinBounds(this) && !event.isWithinClickableDescendantOf(view) -> {
                triggerDefaultAnimation(event)
                performClick()
            }
        }
        return false
    }

    override fun onTouchEvent(event: MotionEvent): Boolean =
        cancelClickIfReleasedOnClickableDescendant(event, view) { super.onTouchEvent(it) }

    override fun performClick(): Boolean {
        super.performClick()
        when (type) {
            // Tapping a radio or score choice selects it; it never turns a selected one off.
            ToggleLayoutType.SCORE, ToggleLayoutType.RADIO -> model.setChecked(true)
            ToggleLayoutType.CHECKBOX, ToggleLayoutType.BASIC -> model.toggle()
        }
        return true
    }

    override fun taps(): Flow<Unit> = debouncedClicks()

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        videoBackgrounds.placeInto(
            backgroundsPainter, backgroundsBoxWidth, backgroundsBoxHeight, paddingLeft, paddingTop
        )
    }

    // A `backgrounds` layer fills the host's box corner to corner, so a rounded host has to clip
    // to its own radius or the layer squares those corners off again.
    override fun setClipPathBorderRadius(borderRadius: Float) {
        clippableViewDelegate.setClipPathBorderRadius(this, borderRadius)
    }

    override fun setClipPathBorderRadius(borderRadii: FloatArray?) {
        clippableViewDelegate.setClipPathBorderRadii(this, borderRadii)
    }

    override fun dispatchDraw(canvas: Canvas) {
        paintBackgroundsBox(canvas) { w, h -> backgroundsPainter.drawLayersBefore(canvas, w, h) }
        super.dispatchDraw(canvas)
    }

    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean {
        val result = super.drawChild(canvas, child, drawingTime)
        // Anything stacked above a layer drawn as a real view has to blend against that view's
        // live pixels, so it goes down here rather than before the children.
        val attachedIndex = videoBackgrounds.indexOf(child)
        if (attachedIndex >= 0) {
            paintBackgroundsBox(canvas) { w, h ->
                backgroundsPainter.drawLayersAfter(canvas, w, h, attachedIndex)
            }
        }
        return result
    }

    private fun updateToggleVisualState(isOn: Boolean) {
        if (isActivated == isOn) {
            return
        }

        isActivated = isOn
    }

    private fun triggerDefaultAnimation(event: MotionEvent? = null) {
        model.viewScope.launch {
            showRipple(event)
            delay(rippleAnimationDuration)
            clearRipple()
        }
    }

    override fun getAccessibilityClassName(): CharSequence {
        return when (type) {
            ToggleLayoutType.SCORE -> RadioButton::class.java.name
            ToggleLayoutType.RADIO -> RadioButton::class.java.name
            ToggleLayoutType.CHECKBOX -> CheckBox::class.java.name
            ToggleLayoutType.BASIC -> ToggleButton::class.java.name
        }
    }

    private fun showRipple(event: MotionEvent? = null) {
        val ripple = this.foreground ?: return
        if (ripple is RippleDrawable) {
            event?.let { ripple.setHotspot(it.x, it.y) }
        }
        this.isPressed = true
    }

    private fun clearRipple() {
        this.isPressed = false
    }

    override fun setChecked(checked: Boolean) {
        model.setChecked(checked)
    }

    override fun isChecked(): Boolean {
        return model.isOn.value
    }

    override fun toggle() {
        model.toggle()
    }
}
