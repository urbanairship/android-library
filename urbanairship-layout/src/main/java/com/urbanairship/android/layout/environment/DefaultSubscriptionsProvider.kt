/* Copyright Airship and Contributors */

package com.urbanairship.android.layout.environment

import com.urbanairship.Airship
import com.urbanairship.AirshipDispatchers
import com.urbanairship.PrivacyManager
import com.urbanairship.UALog
import com.urbanairship.contacts.Scope
import com.urbanairship.json.JsonException
import com.urbanairship.json.JsonValue
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch

/**
 * The provider a scene gets by default.
 *
 * Each [updates] call is a session with a state per kind of list. The kinds are read, fail, wait for
 * the privacy settings and are read again on their own, so one kind failing or taking long does not
 * hold the other back.
 *
 * The core flows already merge the edits the SDK has accepted, so an edit reaches a loaded kind as
 * a new emission, and a read that starts after an edit includes it.
 */
internal class DefaultSubscriptionsProvider(
    private val isFlying: () -> Boolean = { Airship.isFlying },
    /** The current privacy settings first, then every change. */
    private val privacy: () -> Flow<SubscriptionsPrivacy> = ::airshipPrivacy,
    /** Follows the channel lists, edits included. Used once a kind has loaded. */
    private val channelLists: () -> Flow<Result<Set<String>>> = { Airship.channel.subscriptions },
    /** Follows the contact lists, edits included. Used once a kind has loaded. */
    private val contactLists: () -> Flow<Result<Map<String, Set<Scope>>>> = { Airship.contact.subscriptionListsFlow },
    /** Reads the channel lists. */
    private val fetchChannel: suspend () -> Result<Set<String>> = { Airship.channel.fetchSubscriptionLists() },
    /** Reads the contact lists. It waits for a stable contact ID, and may ignore cancellation. */
    private val fetchContact: suspend () -> Result<Map<String, Set<Scope>>> = { Airship.contact.fetchSubscriptionLists() },
    /**
     * The refresh token first, then every change. A token different from the one the session
     * started with reads the contact lists again. A `null` token counts as a token. The default is
     * the contact's named user ID, since another named user has other contact lists.
     */
    private val refreshToken: () -> Flow<String?> = { Airship.contact.namedUserIdFlow },
    /** The limit of a read, the same for both kinds. */
    private val loadTimeout: Duration = LOAD_TIMEOUT,
    /**
     * Where reads run. It is not the session's scope, so a read that ignores cancellation cannot
     * keep a cancelled session alive.
     */
    private val readScope: CoroutineScope = CoroutineScope(SupervisorJob() + AirshipDispatchers.IO),
    private val editChannel: (SubscriptionsEdit.Channel) -> Unit = ::editAirshipChannel,
    private val editContact: (SubscriptionsEdit.Contact) -> Unit = ::editAirshipContact
) : SubscriptionsProvider {

    override fun updates(): SubscriptionsUpdates = Session()

    override fun apply(edit: SubscriptionsEdit) {
        when (edit) {
            is SubscriptionsEdit.Channel -> editChannel(edit)
            is SubscriptionsEdit.Contact -> editContact(edit)
        }
    }

    /**
     * One session. Its [Machine] is created with it and never replaced, and it can be collected
     * once: a second collection fails, rather than two collectors sharing one machine.
     */
    private inner class Session : SubscriptionsUpdates {

        private val machine = Machine()
        private val collected = AtomicBoolean(false)

        override val snapshots: Flow<Result<SubscriptionsSnapshot>> = flow {
            check(collected.compareAndSet(false, true)) {
                "A subscriptions session can be collected only once. Call updates() for another."
            }

            if (!isFlying()) {
                emit(Result.failure(SubscriptionsException(SubscriptionsError.UNAVAILABLE)))
                return@flow
            }

            val first = machine.start()
            try {
                // The first snapshot goes out before anything can change it.
                emit(Result.success(first))

                coroutineScope {
                    machine.follow(this)
                    for (snapshot in machine.output) {
                        emit(Result.success(snapshot))
                    }
                }
            } finally {
                machine.stop()
            }
        }

        override fun refresh(types: Set<SubscriptionsListType>) = machine.refresh(types)
    }

    /**
     * The state of both kinds. Every change to it (privacy, token, refresh, a read ending, a loaded
     * kind changing) runs under one lock and never suspends. A read and the following of a loaded
     * kind carry the generation they started in, and a result from an older one is dropped.
     * [output] keeps only the latest snapshot a slow collector has not taken.
     */
    private inner class Machine {

        private val lock = Any()
        private var phase = Phase.NEW
        private var last: SubscriptionsSnapshot? = null

        val output = Channel<SubscriptionsSnapshot>(Channel.CONFLATED)

        private val channel = Kind(SubscriptionsListType.CHANNEL, fetchChannel, channelLists)
        private val contact = Kind(SubscriptionsListType.CONTACT, fetchContact, contactLists)

        private var privacyKnown = false
        private var tokenKnown = false
        private var token: String? = null

        /** Starts the session, and returns its first snapshot, with both kinds loading. */
        fun start(): SubscriptionsSnapshot = synchronized(lock) {
            check(phase == Phase.NEW) { "A subscriptions session can be started only once." }
            phase = Phase.RUNNING
            snapshot().also { last = it }
        }

        /** Follows the privacy settings and the token for as long as [scope] lives. */
        fun follow(scope: CoroutineScope) {
            scope.launch { privacy().collect { update { onPrivacy(it) } } }
            scope.launch { refreshToken().collect { update { onToken(it) } } }
        }

        /** Does nothing unless the session is running, and before the privacy settings are known. */
        fun refresh(types: Set<SubscriptionsListType>) = update { onRefresh(types) }

        fun stop() = synchronized(lock) {
            phase = Phase.STOPPED
            channel.invalidate()
            contact.invalidate()
            output.close()
        }

        /** Runs [change] while the session is running, then publishes the snapshot if it changed. */
        private inline fun update(change: () -> Unit) {
            synchronized(lock) {
                if (phase != Phase.RUNNING) return

                change()

                val next = snapshot()
                if (next != last) {
                    last = next
                    output.trySend(next)
                }
            }
        }

        private fun snapshot() = SubscriptionsSnapshot(channel.state, contact.state)

        private fun onPrivacy(privacy: SubscriptionsPrivacy) {
            privacyKnown = true
            val allowed = privacy.allowedTypes
            listOf(channel, contact).forEach { kind ->
                val allow = kind.type in allowed
                if (allow == kind.allowed) return@forEach

                kind.allowed = allow
                if (allow) kind.load() else kind.disable()
            }
        }

        /** The first token is the baseline. Another one reads the contact lists again. */
        private fun onToken(newToken: String?) {
            if (!tokenKnown) {
                tokenKnown = true
                token = newToken
                return
            }

            if (newToken == token) return
            token = newToken

            // While contacts are not allowed nothing is read. Turning them on reads them then.
            if (contact.allowed == true) contact.load()
        }

        private fun onRefresh(types: Set<SubscriptionsListType>) {
            if (!privacyKnown) return

            types.forEach { type ->
                val kind = when (type) {
                    SubscriptionsListType.CHANNEL -> channel
                    SubscriptionsListType.CONTACT -> contact
                }

                when {
                    kind.allowed != true -> Unit
                    kind.state is ListState.Loading -> Unit
                    else -> kind.load()
                }
            }
        }

        private inner class Kind<T : Any>(
            val type: SubscriptionsListType,
            private val fetch: suspend () -> Result<T>,
            private val follow: () -> Flow<Result<T>>
        ) {
            var state: ListState<T> = ListState.Loading
                private set

            /** `null` until the privacy settings are known. */
            var allowed: Boolean? = null

            private var generation = 0
            private var job: Job? = null

            /** Reads the lists, replacing a read in flight. The lists are unknown until it ends. */
            fun load() {
                val current = invalidate()
                state = ListState.Loading

                job = readScope.launch {
                    val result = race { fetch() }
                    update { onRead(current, result) }
                }
            }

            /** Blocks the kind: a read in flight is dropped. */
            fun disable(reason: DisableReason = DisableReason.PRIVACY_DISABLED) {
                invalidate()

                val error = when(reason) {
                    DisableReason.PRIVACY_DISABLED -> SubscriptionsListError.PRIVACY_DISABLED
                }

                state = ListState.Error(error)
            }

            fun invalidate(): Int {
                job?.cancel()
                job = null
                return ++generation
            }

            /** [result] is `null` when the read ran out of time. */
            private fun onRead(read: Int, result: Result<T>?) {
                if (read != generation) return

                val lists = result?.getOrNull()
                if (lists == null) {
                    UALog.w(result?.exceptionOrNull()) { "Failed to load the $type subscription lists" }
                    state = ListState.Error(SubscriptionsListError.FAILED)
                    return
                }

                state = ListState.Loaded(lists)
                job = readScope.launch {
                    try {
                        follow().collect { next ->
                            next.fold(
                                onSuccess = { changed -> update { onChanged(read, changed) } },
                                onFailure = { error -> update { onFollowFailed(read, error) } }
                            )
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        update { onFollowFailed(read, e) }
                    }
                }
            }

            /** An edit or another change to loaded lists. In any other state it is dropped. */
            private fun onChanged(read: Int, lists: T) {
                if (read != generation || state !is ListState.Loaded) return
                state = ListState.Loaded(lists)
            }

            /**
             * Following a loaded kind failed: the core has no lists for what it now follows, such
             * as a new contact, so the ones held are unknown, not current. The kind is failed and
             * no longer followed, and only a refresh, a privacy change or a new token reads it.
             */
            private fun onFollowFailed(read: Int, error: Throwable) {
                if (read != generation || state !is ListState.Loaded) return

                UALog.w(error) { "Failed to follow the $type subscription lists" }
                invalidate()
                state = ListState.Error(SubscriptionsListError.FAILED)
            }
        }
    }

    /**
     * The result of [read], or `null` when it takes longer than [loadTimeout].
     *
     * It is a race against a timer, and the read is cancelled when the timer wins, but not waited
     * for, so a read that ignores cancellation does not hold the load up.
     */
    private suspend fun <T> CoroutineScope.race(read: suspend () -> Result<T>): Result<T>? {
        val done = CompletableDeferred<Result<T>?>()

        val reader = launch {
            try {
                done.complete(read())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                done.complete(Result.failure(e))
            }
        }
        val timer = launch {
            delay(loadTimeout)
            done.complete(null)
        }

        try {
            return done.await()
        } finally {
            reader.cancel()
            timer.cancel()
        }
    }

    /** Where a [Machine] is: not started, running, or stopped for good. */
    private enum class Phase { NEW, RUNNING, STOPPED }

    private enum class DisableReason {
        PRIVACY_DISABLED
    }

    private companion object {
        val LOAD_TIMEOUT = 30.seconds
    }
}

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
    val scopes = parseContactScopes(edit) ?: return

    Airship.contact.editSubscriptionLists {
        scopes.forEach { scope ->
            if (edit.subscribe) subscribe(edit.listId, scope) else unsubscribe(edit.listId, scope)
        }
    }
}

/**
 * The scopes [edit] names, or `null` when the edit must be ignored.
 *
 * One scope the SDK doesn't recognize ignores the whole edit, on every platform. The rest are not
 * applied: the scene asked for all of them together, and a toggle decides from all of them.
 */
internal fun parseContactScopes(edit: SubscriptionsEdit.Contact): List<Scope>? {
    val unrecognized = mutableListOf<String>()
    val scopes = edit.scopes.mapNotNull { name ->
        try {
            Scope.fromJson(JsonValue.wrap(name))
        } catch (_: JsonException) {
            unrecognized += name
            null
        }
    }

    if (unrecognized.isNotEmpty()) {
        UALog.w {
            "Ignoring the subscription edit for list ${edit.listId}, " +
                "unrecognized scopes: ${unrecognized.joinToString()}"
        }
        return null
    }

    if (scopes.isEmpty()) {
        UALog.w { "Ignoring the subscription edit for list ${edit.listId}, it names no scopes" }
        return null
    }

    return scopes
}
