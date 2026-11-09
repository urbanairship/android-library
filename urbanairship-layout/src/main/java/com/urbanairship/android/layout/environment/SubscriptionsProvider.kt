/* Copyright Airship and Contributors */

package com.urbanairship.android.layout.environment

import com.urbanairship.contacts.Scope
import com.urbanairship.json.JsonException
import com.urbanairship.json.JsonValue
import kotlinx.coroutines.flow.Flow

/** The kind of subscription list. */
internal enum class SubscriptionsListType(val jsonValue: String) {
    CHANNEL("channel"),
    CONTACT("contact");

    companion object {
        @Throws(JsonException::class)
        fun from(value: JsonValue): SubscriptionsListType {
            val content = value.requireString()
            return entries.firstOrNull { it.jsonValue == content }
                ?: throw JsonException("Unknown subscription type: '$content'")
        }
    }
}

/** Everything the user is subscribed to, and what they are allowed to change. */
internal data class SubscriptionsSnapshot(
    val channelSubscriptions: Set<String> = emptySet(),
    val contactSubscriptions: Map<String, Set<Scope>> = emptyMap(),
    /**
     * The kinds of list the privacy settings let the user change, less [refreshableTypes]. An edit
     * to any other kind is not applied.
     */
    val editableTypes: Set<SubscriptionsListType> = SubscriptionsListType.entries.toSet(),
    /**
     * The kinds of list that failed to load, so their subscriptions above are empty and unknown,
     * and that loading again could recover. A kind in here is not in [editableTypes].
     */
    val refreshableTypes: Set<SubscriptionsListType> = emptySet()
)

/** A subscribe or unsubscribe of one subscription list. */
internal sealed class SubscriptionsEdit {
    abstract val listType: SubscriptionsListType

    data class Channel(
        val listId: String,
        val subscribe: Boolean
    ) : SubscriptionsEdit() {
        override val listType = SubscriptionsListType.CHANNEL
    }

    /** [scopes] are the scope names from the scene. The provider maps them and skips unknown ones. */
    data class Contact(
        val listId: String,
        val scopes: Set<String>,
        val subscribe: Boolean
    ) : SubscriptionsEdit() {
        override val listType = SubscriptionsListType.CONTACT
    }
}

/** Why subscriptions could not be loaded. */
internal enum class SubscriptionsError(val jsonValue: String) {
    /** The SDK is not ready. */
    UNAVAILABLE("unavailable"),

    /** Anything else, such as a network failure. */
    FAILED("failed")
}

/** Why a [SubscriptionsProvider.updates] result is a failure. */
internal class SubscriptionsException(
    val error: SubscriptionsError,
    cause: Throwable? = null
) : Exception("Unable to load subscriptions: $error", cause)

/**
 * The privacy settings subscriptions depend on.
 *
 * Changing, and reading, channel lists needs tags and attributes. Contact lists need tags and
 * attributes and contacts.
 */
internal data class SubscriptionsPrivacy(
    val tagsAndAttributes: Boolean,
    val contacts: Boolean
) {
    /** The kinds of list the settings allow the SDK to read and change. */
    val allowedTypes: Set<SubscriptionsListType>
        get() = buildSet {
            if (tagsAndAttributes) add(SubscriptionsListType.CHANNEL)
            if (tagsAndAttributes && contacts) add(SubscriptionsListType.CONTACT)
        }
}

/** Supplies the user's subscription lists to scenes and applies subscription edits on their behalf. */
internal interface SubscriptionsProvider {

    /**
     * Snapshots of the user's subscriptions: the first once they have loaded, then a new one each
     * time they or the privacy settings change.
     *
     * A result that can't be a snapshot is a failure carrying a [SubscriptionsException], and the
     * collector stops there. Any other failure counts as [SubscriptionsError.FAILED].
     */
    fun updates(): Flow<Result<SubscriptionsSnapshot>>

    /**
     * Applies an already validated edit. Fire-and-forget: the effect is seen as a new snapshot on
     * [updates].
     */
    fun apply(edit: SubscriptionsEdit)
}
