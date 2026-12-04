/* Copyright Airship and Contributors */
package com.urbanairship.android.layout.view

import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.FrameLayout
import android.widget.FrameLayout.LayoutParams.MATCH_PARENT
import androidx.annotation.VisibleForTesting
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import com.urbanairship.android.layout.environment.ThomasState
import com.urbanairship.android.layout.environment.ViewEnvironment
import com.urbanairship.android.layout.info.ButtonLayoutInfo
import com.urbanairship.android.layout.model.Background
import com.urbanairship.android.layout.model.ButtonLayoutModel
import com.urbanairship.android.layout.model.ButtonModel
import com.urbanairship.android.layout.model.ItemProperties
import com.urbanairship.android.layout.property.Background as BackgroundLayer
import com.urbanairship.android.layout.property.TapEffect
import com.urbanairship.android.layout.util.LayoutUtils
import com.urbanairship.android.layout.util.cancelClickIfReleasedOnClickableDescendant
import com.urbanairship.android.layout.util.debouncedClicks
import com.urbanairship.android.layout.util.isWithinBounds
import com.urbanairship.android.layout.util.isWithinClickableDescendantOf
import com.urbanairship.android.layout.util.ifNotEmpty
import com.urbanairship.android.layout.util.isActionDown
import com.urbanairship.android.layout.util.isActionUp
import com.urbanairship.android.layout.widget.ShadowPassThrough
import com.urbanairship.android.layout.widget.BackgroundsPainter
import com.urbanairship.android.layout.widget.backgroundsBoxHeight
import com.urbanairship.android.layout.widget.backgroundsBoxWidth
import com.urbanairship.android.layout.widget.paintBackgroundsBox
import com.urbanairship.android.layout.widget.drawInsideStroke
import com.urbanairship.android.layout.widget.Clippable
import com.urbanairship.android.layout.widget.ClippableViewDelegate
import com.urbanairship.android.layout.widget.VideoBackgroundChildren
import com.urbanairship.android.layout.widget.ShrinkableView
import com.urbanairship.android.layout.widget.shrinksAlong
import com.urbanairship.android.layout.widget.TappableView
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/** Custom `FrameLayout` that allows for a "button" to be created from arbitrary content. */
internal class ButtonLayoutView(
    context: Context,
    val model: ButtonLayoutModel,
    viewEnvironment: ViewEnvironment,
    val itemProperties: ItemProperties?
) : FrameLayout(context), BaseView, TappableView, ShadowPassThrough, ShrinkableView, Clippable {

    private val isButtonForAccessibility: Boolean
        get() = when (model.viewInfo.accessibilityRole) {
            ButtonLayoutInfo.AccessibilityRole.Button -> true
            ButtonLayoutInfo.AccessibilityRole.Container -> false
            null -> true /// defaults to button
        }

    private val view = model.view.createView(context, viewEnvironment, itemProperties)

    override val shadowContent: View get() = view

    /**
     * Whether this is a container with no description, which a screen reader passes over for the
     * controls inside. With no screen reader running it stays focusable, as a D-pad has no other way to press it.
     */
    private var yieldsFocusToScreenReader = false

    private val accessibilityManager: AccessibilityManager?
        get() = ContextCompat.getSystemService(context, AccessibilityManager::class.java)

    private val touchExplorationListener =
        AccessibilityManager.TouchExplorationStateChangeListener { enabled -> isFocusable = !enabled }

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
        LayoutUtils.applyButtonLayoutModel(this, model)

        addView(view, MATCH_PARENT, MATCH_PARENT)

        if (isButtonForAccessibility) {
            this.isClickable = true
            this.isFocusable = true
            // Generated from what the button wraps unless it names its own; see [refreshDescription].
            contentDescription = model.contentDescription(context)?.ifEmpty { null }
                ?: generatedButtonDescription(view).ifEmpty { null }
            // To make it a single unit, the child view MUST be hidden from accessibility.
            view.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        } else if (model.viewInfo.contentDescription != null || model.viewInfo.localizedContentDescription != null) {
            // We are a container with a set content description instead of generated, expose it
            this.isClickable = true
            this.isFocusable = true
            model.contentDescription(context)?.ifNotEmpty {
                this.contentDescription = it
            }

            // As a group, the children inside can still be individually focusable.
            // We leave the child view's accessibility as default (AUTO).
            view.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_AUTO
        } else {
            this.isClickable = false
            this.isFocusable = !context.isTouchExplorationEnabled
            yieldsFocusToScreenReader = true

            // Hide the parent and allow focus to pass through to its children.
            this.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        val baseBackground = this.background
        model.listener = object : ButtonModel.Listener {
            // An image layer resolves its own `view_overrides` against this; a video layer is
            // its own `MediaModel` and gets the state through that.
            override fun onStateUpdated(state: ThomasState) {
                backgroundsPainter.state = state
                // Posted, so the views inside have taken this state before they're read.
                if (generatesDescription) post { refreshDescription() }
            }

            override fun setVisibility(visible: Boolean) {
                this@ButtonLayoutView.isVisible = visible
            }
            override fun setEnabled(enabled: Boolean) {
                this@ButtonLayoutView.isEnabled = enabled
            }
            override fun dismissSoftKeyboard() {
                LayoutUtils.dismissSoftKeyboard(this@ButtonLayoutView)
            }
            override fun setBackground(old: Background?, new: Background) {
                LayoutUtils.updateBackground(this@ButtonLayoutView, baseBackground, old, new)
            }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!yieldsFocusToScreenReader) return
        isFocusable = !context.isTouchExplorationEnabled
        accessibilityManager?.addTouchExplorationStateChangeListener(touchExplorationListener)
    }

    override fun onDetachedFromWindow() {
        accessibilityManager?.removeTouchExplorationStateChangeListener(touchExplorationListener)
        super.onDetachedFromWindow()
    }

    /** True while a press that began within this view (and not on a clickable descendant) is in progress. */
    private var pressStartedWithinSelf = false

    /**
     * Listen for touch events and perform a click on this view only when the press both starts and
     * ends within this view and not on a clickable descendant of it.
     */
    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        if (!isButtonForAccessibility && context.isTouchExplorationEnabled) {
            return false
        }

        when {
            event.isActionDown ->
                pressStartedWithinSelf = event.isWithinBounds(this) && !event.isWithinClickableDescendantOf(view)

            event.isActionUp && pressStartedWithinSelf &&
                    event.isWithinBounds(this) && !event.isWithinClickableDescendantOf(view) -> {
                when (model.viewInfo.tapEffect) {
                    TapEffect.Default -> triggerDefaultAnimation()
                    TapEffect.None -> Unit
                }

                performClick()
            }
        }

        // We're just snooping, so always let the event pass through.
        return false
    }

    override fun onTouchEvent(event: MotionEvent): Boolean =
        cancelClickIfReleasedOnClickableDescendant(event, view) { super.onTouchEvent(it) }

    override fun taps(): Flow<Unit> = debouncedClicks()

    override fun getAccessibilityClassName(): CharSequence {
        return if (isButtonForAccessibility) {
            Button::class.java.name
        } else {
            FrameLayout::class.java.name
        }
    }

    /** Button layouts may be shrunk if they contain a media view. */
    override fun isShrinkable(): Boolean = model.isShrinkable

    override fun isShrinkable(horizontal: Boolean): Boolean = model.isShrinkable && view.shrinksAlong(horizontal)

    /** Whether Up and Down searches place this button on its top edge, so focus can pass between it and what it wraps. */
    @VisibleForTesting
    internal var placesFocusOnTopEdge = true

    /** The direction of the focus search under way. Between searches it keeps the last search's direction. */
    private var searchDirection = 0

    // FocusFinder hands every view the direction here before it reads any view's focused rect.
    override fun addFocusables(views: ArrayList<View>, direction: Int, focusableMode: Int) {
        searchDirection = direction
        super.addFocusables(views, direction, focusableMode)
    }

    // FocusFinder only moves to a rect past the focused one's edge, so a line across the top edge is
    // what lets Up and Down pass between this button and what it wraps. Left and Right need the bounds.
    override fun getFocusedRect(r: Rect) {
        val vertical = searchDirection == FOCUS_UP || searchDirection == FOCUS_DOWN
        if (placesFocusOnTopEdge && vertical && isFocusable && wrapsFocusableView()) {
            // Straddles the edge: a line wholly above it lies inside a control touching this one from above.
            r.set(0, -1, width, 1)
        } else {
            super.getFocusedRect(r)
        }
    }

    private fun wrapsFocusableView(): Boolean =
        ArrayList<View>().also { view.addFocusables(it, searchDirection) }.isNotEmpty()

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        videoBackgrounds.placeInto(
            backgroundsPainter, backgroundsBoxWidth, backgroundsBoxHeight, paddingLeft, paddingTop
        )
        // A grid only knows its reading order once it has placed its items.
        if (generatesDescription) refreshDescription()
    }

    /** Whether the button reads its description from what it wraps, rather than naming one. */
    private val generatesDescription: Boolean
        get() = isButtonForAccessibility &&
            model.viewInfo.contentDescription == null && model.viewInfo.localizedContentDescription == null

    /** Sets the description from the views inside as they stand now, if it changed. */
    private fun refreshDescription() {
        val description = generatedButtonDescription(view).ifEmpty { null }
        if (description != contentDescription?.toString()) contentDescription = description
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
        // Children stop inside the stroke, so a rounded one isn't painted over at the corners.
        drawInsideStroke(canvas) {
            paintBackgroundsBox(canvas) { w, h -> backgroundsPainter.drawLayersBefore(canvas, w, h) }
            super.dispatchDraw(canvas)
        }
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

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        if (!isButtonForAccessibility) {
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)
        }
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        if (action == AccessibilityNodeInfo.ACTION_CLICK && !isButtonForAccessibility) {
            // Replicate the behavior from onInterceptTouchEvent for a11y clicks.
            when (model.viewInfo.tapEffect) {
                TapEffect.Default -> triggerDefaultAnimation()
                TapEffect.None -> Unit
            }
            performClick()
            return true
        }
        return super.performAccessibilityAction(action, arguments)
    }

    private fun triggerDefaultAnimation(event: MotionEvent? = null) {
        model.viewScope.launch {
            showRipple(event)
            delay(rippleAnimationDuration)
            clearRipple()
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
}

internal val Context.isTouchExplorationEnabled: Boolean
    get() {
        return ContextCompat.getSystemService(this, AccessibilityManager::class.java)?.isTouchExplorationEnabled
            ?: false

}
