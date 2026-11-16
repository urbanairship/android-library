/* Copyright Airship and Contributors */

package com.urbanairship.android.layout.model

import com.urbanairship.UALog
import com.urbanairship.android.layout.environment.ListState
import com.urbanairship.android.layout.environment.SubscriptionsEdit
import com.urbanairship.android.layout.environment.SubscriptionsSnapshot
import com.urbanairship.android.layout.property.Outcome
import com.urbanairship.android.layout.property.Outcome.Subscriptions.Command
import com.urbanairship.android.layout.property.Outcome.Subscriptions.Target

/** Turns a `subscriptions` outcome into the edit it asks for. */
internal object SubscriptionsOutcomeResolver {

    /**
     * Resolves `subscribe`, `unsubscribe` and `toggle` against what the user is subscribed to.
     *
     * An edit acts only on a kind that is loaded: while it is loading, or in error (including
     * `privacy_disabled`), the outcome is ignored, not queued. The caller has checked that the
     * controller itself is loaded.
     *
     * Scope names are not checked here. A contact edit with an unknown scope resolves like any
     * other, and the provider ignores the whole edit when it applies it.
     *
     * @return The edit to apply, or `null` when there is nothing to do: the command is `refresh`,
     * the outcome has a bad value, or its kind of list is not loaded.
     */
    fun resolve(outcome: Outcome.Subscriptions, snapshot: SubscriptionsSnapshot): SubscriptionsEdit? {
        val command = outcome.command
        val target = when (command) {
            is Command.Refresh -> return null
            is Command.Subscribe -> command.target
            is Command.Unsubscribe -> command.target
            is Command.Toggle -> command.target
        }

        if (target.listId.isEmpty()) {
            UALog.w { "Ignoring malformed subscriptions outcome ${outcome.identifier}, the list id is empty" }
            return null
        }

        if (target is Target.Contact && target.scopes.isEmpty()) {
            UALog.w { "Ignoring malformed subscriptions outcome ${outcome.identifier}, the contact list has no scopes" }
            return null
        }

        if (!snapshot.isLoaded(target.listType)) {
            UALog.d { "Ignoring subscriptions outcome ${outcome.identifier}, ${target.listType} lists are not loaded" }
            return null
        }

        val subscribe = when (command) {
            is Command.Subscribe -> true
            is Command.Unsubscribe -> false
            is Command.Toggle -> !isSubscribed(target, snapshot)
            // Already returned above.
            is Command.Refresh -> return null
        }

        return when (target) {
            is Target.Channel -> SubscriptionsEdit.Channel(target.listId, subscribe)
            is Target.Contact -> SubscriptionsEdit.Contact(target.listId, target.scopes, subscribe)
        }
    }

    /**
     * Whether the user is subscribed, from the target kind's own lists. A contact list counts as
     * subscribed only when every scope the outcome names is.
     */
    private fun isSubscribed(target: Target, snapshot: SubscriptionsSnapshot): Boolean = when (target) {
        is Target.Channel -> target.listId in ((snapshot.channel as? ListState.Loaded)?.lists.orEmpty())
        is Target.Contact -> {
            val lists = (snapshot.contact as? ListState.Loaded)?.lists.orEmpty()
            val subscribed = lists[target.listId].orEmpty().map { it.toString() }
            target.scopes.all { it in subscribed }
        }
    }
}
