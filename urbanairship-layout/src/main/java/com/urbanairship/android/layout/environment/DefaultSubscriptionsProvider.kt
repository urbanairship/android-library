/* Copyright Airship and Contributors */

package com.urbanairship.android.layout.environment

import com.urbanairship.Airship
import com.urbanairship.PrivacyManager
import com.urbanairship.UALog
import com.urbanairship.contacts.Scope
import com.urbanairship.json.JsonException
import com.urbanairship.json.JsonValue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The provider a scene gets by default.
 *
 * The core flows apply the edits the SDK has accepted, so edits reach the snapshot as new emissions
 * from them.
 */
internal class DefaultSubscriptionsProvider(
    private val isFlying: () -> Boolean = { Airship.isFlying },
    /** The current privacy settings first, then every change. */
    private val privacy: () -> Flow<SubscriptionsPrivacy> = ::airshipPrivacy,
    private val channelLists: () -> Flow<Result<Set<String>>> = { Airship.channel.subscriptions },
    private val contactLists: () -> Flow<Result<Map<String, Set<Scope>>>> = { Airship.contact.subscriptionListsFlow },
    /**
     * The refresh token first, then every change. A token different from the one the current
     * snapshot was loaded for reads everything again. A `null` token counts as a token. The
     * default is the contact's named user ID, since another named user has other contact lists.
     */
    private val refreshToken: () -> Flow<String?> = { Airship.contact.namedUserIdFlow },
    private val contactTimeout: Duration = CONTACT_TIMEOUT,
    private val editChannel: (SubscriptionsEdit.Channel) -> Unit = ::editAirshipChannel,
    private val editContact: (SubscriptionsEdit.Contact) -> Unit = ::editAirshipContact
) : SubscriptionsProvider {

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun updates(): Flow<Result<SubscriptionsSnapshot>> {
        if (!isFlying()) {
            return flowOf(Result.failure(SubscriptionsException(SubscriptionsError.UNAVAILABLE)))
        }

        // The token seen when the stream starts is the one the first snapshot is loaded for, so
        // nothing reads again at start, and the same token again does nothing. A newer token
        // cancels a read in flight and drops its result. The core flows already carry the edits
        // made meanwhile, and the privacy settings are followed inside each read.
        return refreshToken()
            .distinctUntilChanged()
            .flatMapLatest { snapshots() }
            // A snapshot read again that equals the last one is not news.
            .distinctUntilChanged()
    }

    override fun apply(edit: SubscriptionsEdit) {
        when (edit) {
            is SubscriptionsEdit.Channel -> editChannel(edit)
            is SubscriptionsEdit.Contact -> editContact(edit)
        }
    }

    private fun snapshots(): Flow<Result<SubscriptionsSnapshot>> {
        val privacy = privacy()

        // The core flows return a failed result rather than throwing, including when the privacy
        // settings do not allow reading, so what a failure means is decided here from the settings.
        // Contact lists are read only while the settings allow it. Turning that off and on again
        // reads them again.
        val contact = privacy
            .map { SubscriptionsListType.CONTACT in it.allowedTypes }
            .distinctUntilChanged()
            .flatMapLatest { allowed -> if (allowed) readContact() else flowOf(ContactState.NotRead) }

        return combine(privacy, channelLists(), contact) { privacy, channel, contact ->
            val allowed = privacy.allowedTypes

            // The privacy settings and the contact read each follow the settings on their own, so
            // one can be a step behind. The snapshot waits for the other to catch up.
            if ((contact is ContactState.NotRead) == (SubscriptionsListType.CONTACT in allowed)) {
                return@combine null
            }

            val channelLists = readList(SubscriptionsListType.CHANNEL in allowed, channel, emptySet())
                ?: return@combine failed(channel)

            val contactLists = (contact as? ContactState.Loaded)?.lists.orEmpty()
            val refreshable = if (contact is ContactState.Failed) {
                setOf(SubscriptionsListType.CONTACT)
            } else {
                emptySet()
            }

            Result.success(
                SubscriptionsSnapshot(
                    channelSubscriptions = channelLists,
                    contactSubscriptions = contactLists,
                    editableTypes = allowed - refreshable,
                    refreshableTypes = refreshable
                )
            )
        }.filterNotNull()
    }

    /**
     * The contact lists: [ContactState.Failed] when the first read fails or takes longer than
     * [contactTimeout], and then nothing more. Otherwise [ContactState.Loaded], and again for
     * every change.
     *
     * The wait for the first read is a race against a timer, and the read is cancelled when the
     * timer wins, so a read that never returns does not hold the load up.
     */
    private fun readContact(): Flow<ContactState> = flow {
        coroutineScope {
            val results = contactLists().produceIn(this)
            try {
                val first = withTimeoutOrNull(contactTimeout) { results.receiveCatching().getOrNull() }
                val lists = first?.getOrNull()
                if (lists == null) {
                    UALog.w(first?.exceptionOrNull()) { "Failed to load the contact subscription lists" }
                    emit(ContactState.Failed)
                    return@coroutineScope
                }

                emit(ContactState.Loaded(lists))
                for (result in results) {
                    result.onSuccess { emit(ContactState.Loaded(it)) }
                }
            } finally {
                results.cancel()
            }
        }
    }

    private sealed interface ContactState {
        /** Not read, because the privacy settings do not allow it. */
        data object NotRead : ContactState

        data class Loaded(val lists: Map<String, Set<Scope>>) : ContactState

        /** Could not be read, so the lists are unknown. */
        data object Failed : ContactState
    }

    private companion object {
        val CONTACT_TIMEOUT = 30.seconds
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
