/* Copyright Airship and Contributors */
package com.urbanairship.android.layout.view

import android.graphics.Rect
import android.view.FocusFinder
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.HorizontalScrollView
import android.widget.ScrollView
import androidx.core.widget.NestedScrollView
import androidx.recyclerview.widget.RecyclerView
import com.urbanairship.android.layout.info.ViewGroupInfo
import com.urbanairship.android.layout.info.ViewInfo
import com.urbanairship.android.layout.property.ViewType
import com.urbanairship.android.layout.ui.ThomasBannerView
import com.urbanairship.android.layout.ui.ThomasEmbeddedView
import kotlin.math.hypot

/** Picks the container item a D-pad press moves focus to, matching iOS's tvOS `ContainerFocusRouting`. */
internal object ContainerFocusRouting {

    /**
     * Returns the item focus should move to from an item that other items overlap.
     *
     * Frames that only share an edge don't overlap. Of two equally near items, the later one wins,
     * since it's drawn on top.
     *
     * @param from The focused item's index.
     * @param direction One of [View.FOCUS_UP], [View.FOCUS_DOWN], [View.FOCUS_LEFT] or [View.FOCUS_RIGHT].
     * @param frames Each item's frame in a shared coordinate space, keyed by item index.
     * @return The nearest other item whose frame intersects the focused item's and whose centre lies
     * in [direction] from it, or null when there is none.
     */
    fun target(from: Int, direction: Int, frames: Map<Int, Rect>): Int? {
        val origin = frames[from] ?: return null
        return frames
            .filter { (index, frame) ->
                index != from && !frame.isEmpty && Rect.intersects(frame, origin) && frame.liesBeyond(origin, direction)
            }
            .entries
            .minWithOrNull(compareBy<Map.Entry<Int, Rect>> { it.value.centreDistance(origin) }.thenByDescending { it.key })
            ?.key
    }
}

/** Returns the focus direction for a D-pad arrow key, or null for any other key. */
internal fun KeyEvent.arrowDirection(): Int? = when (keyCode) {
    KeyEvent.KEYCODE_DPAD_UP -> View.FOCUS_UP
    KeyEvent.KEYCODE_DPAD_DOWN -> View.FOCUS_DOWN
    KeyEvent.KEYCODE_DPAD_LEFT -> View.FOCUS_LEFT
    KeyEvent.KEYCODE_DPAD_RIGHT -> View.FOCUS_RIGHT
    else -> null
}

/**
 * Whether this view, or anything it hosts, is or may come to hold a control the D-pad can focus.
 * Media isn't one.
 */
internal val ViewInfo.containsFocusableControl: Boolean
    get() = type in FOCUSABLE_CONTROLS || type in HOSTS_OF_UNKNOWN_CONTENT ||
        (this as? ViewGroupInfo<*>)?.children?.any { it.info.containsFocusableControl } == true

// What these show is fetched, or built by the app, after the layout is read.
private val HOSTS_OF_UNKNOWN_CONTENT = setOf(ViewType.ASYNC_VIEW_CONTROLLER, ViewType.CUSTOM_VIEW)

private val FOCUSABLE_CONTROLS = setOf(
    ViewType.LABEL_BUTTON, ViewType.IMAGE_BUTTON, ViewType.STACK_IMAGE_BUTTON, ViewType.BUTTON_LAYOUT,
    ViewType.CHECKBOX, ViewType.RADIO_INPUT, ViewType.TEXT_INPUT, ViewType.SCORE, ViewType.TOGGLE,
    ViewType.BASIC_TOGGLE_LAYOUT, ViewType.CHECKBOX_TOGGLE_LAYOUT, ViewType.RADIO_INPUT_TOGGLE_LAYOUT,
    ViewType.SCORE_TOGGLE_LAYOUT
)

/**
 * Moves focus into the nearest item of [frames] that overlaps the focused item and lies in the
 * pressed direction, for an arrow key the views below left unhandled.
 *
 * A press the window's search can follow to another control in the same scene is left to the
 * window, as is one with no item to route to; a route does win over a move out of the scene. Only
 * controls on screen are routed to, so a route never scrolls a scroll view to one out of sight.
 * Focus enters at the target's control nearest the focused view, among those centred beyond it in
 * the pressed direction.
 *
 * @param event The key event.
 * @param frames The frames of the items that hold a focusable control, in drawing order.
 * @return `true` if focus moved.
 */
internal fun ViewGroup.routeContainerFocus(event: KeyEvent, frames: List<ViewGroup>): Boolean {
    if (event.action != KeyEvent.ACTION_DOWN || !event.hasNoModifiers() || isInTouchMode || frames.size < 2) return false
    val direction = event.arrowDirection() ?: return false
    val focused = findFocus() ?: return false
    val from = frames.indexOfFirst { it.isAncestorOf(focused) }
    if (from < 0) return false
    // Routing over a move within the scene can cut off the only way to a control, such as play to mute over a page.
    if (FocusFinder.getInstance().findNextFocus(sceneRoot(), focused, direction) != null) return false

    val origin = boundsOf(focused)
    val entries = frames.mapIndexedNotNull { index, frame ->
        if (index == from) return@mapIndexedNotNull index to emptyList<Pair<View, Rect>>()
        entryCandidates(frame, direction, origin).takeIf { it.isNotEmpty() }?.let { index to it }
    }.toMap()
    val bounds = entries.keys.associateWith { boundsOf(frames[it]) }
    val target = ContainerFocusRouting.target(from, direction, bounds) ?: return false

    val entry = entries.getValue(target).minBy { (_, bounds) -> bounds.centreDistance(origin) }.first
    return entry.requestFocus(direction) && frames[target].isAncestorOf(findFocus())
}

/**
 * Returns the controls in [frame] focus can move to from [origin], with their bounds: shown, on
 * screen, not scrolling with the arrows themselves, and centred beyond [origin]'s centre in [direction].
 */
private fun ViewGroup.entryCandidates(frame: ViewGroup, direction: Int, origin: Rect): List<Pair<View, Rect>> =
    ArrayList<View>()
        .also { frame.addFocusables(it, direction) }
        .filter { it.isShown && !it.takesArrowKeys() && it.getGlobalVisibleRect(Rect()) }
        .map { it to focusedRectOf(it) }
        // Entering behind the focused view lets holding the key bounce between two controls.
        .filter { (_, bounds) -> bounds.liesBeyond(origin, direction) }

/** Whether this rect's centre is strictly past [origin]'s in [direction]. The window's own search compares edges. */
private fun Rect.liesBeyond(origin: Rect, direction: Int): Boolean = when (direction) {
    View.FOCUS_UP -> exactCenterY() < origin.exactCenterY()
    View.FOCUS_DOWN -> exactCenterY() > origin.exactCenterY()
    View.FOCUS_LEFT -> exactCenterX() < origin.exactCenterX()
    View.FOCUS_RIGHT -> exactCenterX() > origin.exactCenterX()
    else -> false
}

/** Scroll views, web views and the pager's recycler view take arrows to scroll, play or page. */
private fun View.takesArrowKeys(): Boolean =
    this is RecyclerView || this is ScrollView || this is HorizontalScrollView ||
        this is NestedScrollView || this is WebView

/** Returns the modal, banner or embedded view this view is in, or its topmost ancestor outside one. */
private fun ViewGroup.sceneRoot(): ViewGroup {
    var root: ViewGroup = this
    while (root !is ModalView && root !is ThomasBannerView && root !is ThomasEmbeddedView) {
        root = root.parent as? ViewGroup ?: break
    }
    return root
}

private fun ViewGroup.isAncestorOf(view: View?): Boolean {
    var parent = view?.parent
    while (parent != null) {
        if (parent === this) return true
        parent = parent.parent
    }
    return false
}

private fun ViewGroup.boundsOf(view: View): Rect =
    Rect().also {
        view.getDrawingRect(it)
        offsetDescendantRectToMyCoords(view, it)
    }

/** Returns where the window's focus search places [view], which for a button wrapping controls is its top edge. */
private fun ViewGroup.focusedRectOf(view: View): Rect =
    Rect().also {
        view.getFocusedRect(it)
        offsetDescendantRectToMyCoords(view, it)
    }

private fun Rect.centreDistance(other: Rect): Double = hypot(
    (exactCenterX() - other.exactCenterX()).toDouble(),
    (exactCenterY() - other.exactCenterY()).toDouble()
)
