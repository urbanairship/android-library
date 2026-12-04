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

/** Why one kind of list is not available. */
internal enum class SubscriptionsListError(val jsonValue: String) {
    /** The read failed or took too long. Reading again can recover it. */
    FAILED("failed"),

    /** A privacy feature the kind needs is off. Nothing is read, and turning the feature on recovers it. */
    PRIVACY_DISABLED("privacy_disabled")
}

/** What is known of one kind of list. */
internal sealed interface ListState<out T> {
    /** Not read yet, or being read again. The lists are unknown, not empty. */
    data object Loading : ListState<Nothing>

    data class Loaded<T>(val lists: T) : ListState<T>

    data class Error(val error: SubscriptionsListError) : ListState<Nothing>
}

/**
 * The state of each kind of list. The kinds load, fail and are blocked by privacy on their own, and
 * a kind can be edited only while it is [ListState.Loaded].
 */
internal data class SubscriptionsSnapshot(
    val channel: ListState<Set<String>> = ListState.Loading,
    val contact: ListState<Map<String, Set<Scope>>> = ListState.Loading
) {
    fun isLoaded(type: SubscriptionsListType): Boolean = when (type) {
        SubscriptionsListType.CHANNEL -> channel is ListState.Loaded
        SubscriptionsListType.CONTACT -> contact is ListState.Loaded
    }
}

/** A subscribe or unsubscribe of one subscription list. */
internal sealed class SubscriptionsEdit {
    abstract val listType: SubscriptionsListType

    data class Channel(
        val listId: String,
        val subscribe: Boolean
    ) : SubscriptionsEdit() {
        override val listType = SubscriptionsListType.CHANNEL
    }

    /**
     * [scopes] are the scope names from the scene. The provider maps them, and ignores the whole
     * edit if any of them is unknown, rather than applying the rest.
     */
    data class Contact(
        val listId: String,
        val scopes: Set<String>,
        val subscribe: Boolean
    ) : SubscriptionsEdit() {
        override val listType = SubscriptionsListType.CONTACT
    }
}

/** Why the stream of subscriptions stopped. A kind of list that cannot be read is a [SubscriptionsListError] instead. */
internal enum class SubscriptionsError(val jsonValue: String) {
    /** The SDK is not ready. */
    UNAVAILABLE("unavailable"),

    /** The stream ended or threw something unexpected. */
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
     * Starts a session. Controllers do not share one, so a refresh in one does not reach another.
     */
    fun updates(): SubscriptionsUpdates

    /**
     * Applies an edit the scene asked for. Fire-and-forget: the effect is seen as a new snapshot on
     * every session.
     *
     * A contact edit that names a scope the SDK doesn't recognize is ignored as a whole, and
     * logged. Nothing is applied for the scopes that are recognized.
     */
    fun apply(edit: SubscriptionsEdit)
}

/**
 * One session of a [SubscriptionsProvider]. It is collected once: a second collection of
 * [snapshots] throws an [IllegalStateException]. Call [SubscriptionsProvider.updates] for another.
 */
internal interface SubscriptionsUpdates {

    /**
     * Snapshots of the user's subscriptions: the first right away, with both kinds loading, then a
     * new one each time a kind changes. A collector that is slow to take one gets the latest.
     *
     * A kind that cannot be read is in the snapshot, not an error of the stream. The stream ends
     * only with a failure carrying a [SubscriptionsException], or when the collector cancels. Any
     * other failure counts as [SubscriptionsError.FAILED].
     */
    val snapshots: Flow<Result<SubscriptionsSnapshot>>

    /**
     * Reads [types] again. Fire-and-forget: the effect is seen as a new snapshot. It leaves alone a
     * kind that is already loading or blocked by privacy, and does nothing before the privacy
     * settings are known or while nothing collects [snapshots].
     */
    fun refresh(types: Set<SubscriptionsListType>)
}
