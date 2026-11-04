/* Copyright Airship and Contributors */

package com.urbanairship.android.layout.environment

import com.urbanairship.Airship
import com.urbanairship.PrivacyManager
import com.urbanairship.UALog
import com.urbanairship.contacts.Scope
import com.urbanairship.json.JsonException
import com.urbanairship.json.JsonValue
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart

/**
 * The provider a scene gets by default. Reads the channel and contact subscription lists through
 * `Airship.channel` and `Airship.contact`, so no remote data is read.
 *
 * What it reaches in the SDK is passed in, so tests can replace it.
 */
internal class DefaultSubscriptionsProvider(
    private val isFlying: () -> Boolean = { Airship.isFlying },
    /** The current privacy settings first, then every change. */
    private val privacy: () -> Flow<SubscriptionsPrivacy> = ::airshipPrivacy,
    private val channelLists: () -> Flow<Result<Set<String>>> = { Airship.channel.subscriptions },
    private val contactLists: () -> Flow<Result<Map<String, Set<Scope>>>> = { Airship.contact.subscriptionListsFlow },
    private val editChannel: (SubscriptionsEdit.Channel) -> Unit = ::editAirshipChannel,
    private val editContact: (SubscriptionsEdit.Contact) -> Unit = ::editAirshipContact
) : SubscriptionsProvider {

    override fun updates(): Flow<Result<SubscriptionsSnapshot>> {
        if (!isFlying()) {
            return flowOf(Result.failure(SubscriptionsException(SubscriptionsError.UNAVAILABLE)))
        }

        // Both lists are always read. The core flows return a failed result rather than throwing,
        // including when the privacy settings do not allow reading, so what a failure means is
        // decided here from the settings.
        return combine(privacy(), channelLists(), contactLists()) { privacy, channel, contact ->
            val allowed = privacy.allowedTypes

            val channelLists = readList(SubscriptionsListType.CHANNEL in allowed, channel, emptySet())
                ?: return@combine failed(channel)
            val contactLists = readList(SubscriptionsListType.CONTACT in allowed, contact, emptyMap())
                ?: return@combine failed(contact)

            Result.success(
                SubscriptionsSnapshot(
                    channelSubscriptions = channelLists,
                    contactSubscriptions = contactLists,
                    editableTypes = allowed
                )
            )
        }
    }

    override fun apply(edit: SubscriptionsEdit) {
        when (edit) {
            is SubscriptionsEdit.Channel -> editChannel(edit)
            is SubscriptionsEdit.Contact -> editContact(edit)
        }
    }
}

/**
 * The lists in [result] when the settings allow reading them, and [whenNotAllowed] when they do
 * not, since a result then says nothing about the user's subscriptions. `null` when they are
 * allowed and could not be read.
 */
private fun <T> readList(allowed: Boolean, result: Result<T>, whenNotAllowed: T): T? =
    if (allowed) result.getOrNull() else whenNotAllowed

private fun failed(result: Result<*>): Result<SubscriptionsSnapshot> =
    Result.failure(SubscriptionsException(SubscriptionsError.FAILED, result.exceptionOrNull()))

private fun airshipPrivacy(): Flow<SubscriptionsPrivacy> {
    val manager = Airship.privacyManager

    fun read() = SubscriptionsPrivacy(
        tagsAndAttributes = manager.isEnabled(PrivacyManager.Feature.TAGS_AND_ATTRIBUTES),
        contacts = manager.isEnabled(PrivacyManager.Feature.CONTACTS)
    )

    // `Feature` can't be inspected outside core, so a change is only a cue to read the settings again.
    return manager.featureUpdates
        .map { read() }
        .onStart { emit(read()) }
        .distinctUntilChanged()
}

private fun editAirshipChannel(edit: SubscriptionsEdit.Channel) {
    Airship.channel.editSubscriptionLists {
        if (edit.subscribe) subscribe(edit.listId) else unsubscribe(edit.listId)
    }
}

private fun editAirshipContact(edit: SubscriptionsEdit.Contact) {
    val scopes = edit.scopes.mapNotNull { name ->
        try {
            Scope.fromJson(JsonValue.wrap(name))
        } catch (_: JsonException) {
            UALog.w { "Ignoring unrecognized scope '$name' for subscription list ${edit.listId}" }
            null
        }
    }

    if (scopes.isEmpty()) return

    Airship.contact.editSubscriptionLists {
        scopes.forEach { scope ->
            if (edit.subscribe) subscribe(edit.listId, scope) else unsubscribe(edit.listId, scope)
        }
    }
}
