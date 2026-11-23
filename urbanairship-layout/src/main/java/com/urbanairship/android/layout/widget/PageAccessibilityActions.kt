/* Copyright Airship and Contributors */
package com.urbanairship.android.layout.widget

import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.descendants
import com.urbanairship.android.layout.info.AccessibilityAction
import com.urbanairship.util.stringResource
import java.util.WeakHashMap

/**
 * Adds a pager page's custom accessibility actions to every view in the page that a screen reader
 * stops on, so the actions menu lists them wherever focus is in the page.
 *
 * Only views that are focusable, clickable, long-clickable, screen-reader focusable or have text or
 * a content description get the actions, so the set of stops doesn't change. The pager and the
 * page itself are never made focusable to hold the actions instead, as that would add an empty
 * stop to every page.
 *
 * Actions stay on their page's views whether or not the page is showing: a screen reader can't
 * reach a page that isn't, and adding or removing an action on a live region makes it announce
 * itself.
 *
 * @param onActionPerformed called with the action a screen reader runs.
 */
internal class PageAccessibilityActions(
    private val onActionPerformed: (AccessibilityAction) -> Unit
) {

    private class Added(val actions: List<AccessibilityAction>, val ids: List<Int>)

    // Weak, so a page re-attached without a rebind keeps its record while discarded pages are freed.
    private val added = WeakHashMap<View, Added>()

    /**
     * Adds [actions] to each stop in [page], and removes the actions added earlier from the page's
     * views that are no longer stops.
     *
     * Views outside [page] and actions this class didn't add are left alone. Safe to call
     * repeatedly: views that still have [actions] are skipped, though every view's node is read.
     *
     * @param page the page's view.
     * @param actions the page's actions, or an empty list for none.
     */
    fun applyTo(page: View, actions: List<AccessibilityAction>) {
        val stops = if (actions.isEmpty()) {
            emptyMap()
        } else {
            (sequenceOf(page) + ((page as? ViewGroup)?.descendants ?: emptySequence()))
                .mapNotNull { view -> view.screenReaderStopInfo()?.let { view to it } }
                .toMap()
        }

        added.keys.filter { it.isInside(page) && it !in stops }.forEach(::removeFrom)
        stops.forEach { (view, info) ->
            val current = added[view]
            if (current?.actions == actions && info.hasActions(current.ids)) return@forEach
            removeFrom(view)
            addTo(view, actions)
        }
    }

    private fun addTo(view: View, actions: List<AccessibilityAction>) {
        val ids = actions.mapNotNull { action ->
            ViewCompat.addAccessibilityAction(view, action.label(view)) { _, _ ->
                onActionPerformed(action)
                true
            }.takeIf { it != View.NO_ID }
        }
        added[view] = Added(actions, ids)
    }

    private fun removeFrom(view: View) {
        added.remove(view)?.ids?.forEach { ViewCompat.removeAccessibilityAction(view, it) }
    }

    private fun View.isInside(page: View): Boolean {
        var view: View? = this
        while (view != null) {
            if (view === page) return true
            view = view.parent as? View
        }
        return false
    }

    // Another pager's page actions with the same label share an id, and removing theirs removes ours.
    private fun AccessibilityNodeInfo.hasActions(ids: List<Int>): Boolean =
        ids.all { id -> actionList.any { it.id == id } }

    private fun AccessibilityAction.label(view: View): String =
        localizedContentDescription?.ref?.stringResource(view.context)
            ?: localizedContentDescription?.fallback
            ?: "Unknown"

    /**
     * Returns this view's node if a screen reader would stop on it, or `null` otherwise.
     *
     * Hidden views are included, so a state rule that shows one doesn't leave it without the actions.
     *
     * @return the node, read through the view's accessibility delegate, or `null`.
     */
    private fun View.screenReaderStopInfo(): AccessibilityNodeInfo? {
        if (!isImportantForAccessibility) return null
        // A web view answers through its node provider, which can return no node.
        val info: AccessibilityNodeInfo = createAccessibilityNodeInfo() ?: return null
        val isStop = info.isFocusable || info.isClickable || info.isLongClickable ||
            AccessibilityNodeInfoCompat.wrap(info).isScreenReaderFocusable ||
            !info.text.isNullOrEmpty() || !info.contentDescription.isNullOrEmpty()
        return info.takeIf { isStop }
    }
}
