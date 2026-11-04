/* Copyright Airship and Contributors */

package com.urbanairship.android.layout.model

import com.urbanairship.UALog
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
     * @return The edit to apply, or `null` when there is nothing to do: the command is `refresh`,
     * the outcome has a bad value, or its kind of list is not editable.
     */
    fun resolve(outcome: Outcome.Subscriptions, snapshot: SubscriptionsSnapshot): SubscriptionsEdit? {
        val command = outcome.command
        val target = when (command) {
            Command.Refresh -> return null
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

        if (target.listType !in snapshot.editableTypes) {
            UALog.d { "Ignoring subscriptions outcome ${outcome.identifier}, ${target.listType} lists are not editable" }
            return null
        }

        val subscribe = when (command) {
            is Command.Subscribe -> true
            is Command.Unsubscribe -> false
            is Command.Toggle -> !isSubscribed(target, snapshot)
            // Already returned above.
            Command.Refresh -> return null
        }

        return when (target) {
            is Target.Channel -> SubscriptionsEdit.Channel(target.listId, subscribe)
            is Target.Contact -> SubscriptionsEdit.Contact(target.listId, target.scopes, subscribe)
        }
    }

    /** A contact list counts as subscribed only when every scope the outcome names is. */
    private fun isSubscribed(target: Target, snapshot: SubscriptionsSnapshot): Boolean = when (target) {
        is Target.Channel -> target.listId in snapshot.channelSubscriptions
        is Target.Contact -> {
            val subscribed = snapshot.contactSubscriptions[target.listId].orEmpty().map { it.toString() }
            target.scopes.all { it in subscribed }
        }
    }
}
