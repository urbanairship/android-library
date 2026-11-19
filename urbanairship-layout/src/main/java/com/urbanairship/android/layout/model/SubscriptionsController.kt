/* Copyright Airship and Contributors */

package com.urbanairship.android.layout.model

import android.content.Context
import android.view.View
import com.urbanairship.UALog
import com.urbanairship.android.layout.environment.LayoutEvent
import com.urbanairship.android.layout.environment.ModelEnvironment
import com.urbanairship.android.layout.environment.SharedState
import com.urbanairship.android.layout.environment.State
import com.urbanairship.android.layout.environment.SubscriptionsError
import com.urbanairship.android.layout.environment.SubscriptionsException
import com.urbanairship.android.layout.environment.SubscriptionsListType
import com.urbanairship.android.layout.environment.SubscriptionsUpdates
import com.urbanairship.android.layout.environment.ViewEnvironment
import com.urbanairship.android.layout.info.SubscriptionsControllerInfo
import com.urbanairship.android.layout.property.Direction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

/**
 * Loads the user's subscription lists and publishes them, as `$subscriptions.current`, for the
 * views inside it.
 *
 * Loading starts when the view is created. It does nothing while a stream is active, so a view
 * that is created again, such as a pager page returning, does not start a second one. A stream
 * that threw, or ended, is no longer active, so it can be started again.
 *
 * A `refresh` outcome that names this controller acts on the status: in `error` it starts a new
 * stream, whatever kinds it names; in `loading` it does nothing, since the first load is in
 * flight; in `loaded` it asks this controller's own session to read the kinds again.
 *
 * Inside async content, the controller lives only as long as that content's scope owner. Once
 * [isParentReleased] turns `true` it cancels its stream and stops answering refreshes, and from
 * then on it neither loads nor refreshes, so it can't touch a state a newer build shares with it.
 */
internal class SubscriptionsController(
    viewInfo: SubscriptionsControllerInfo,
    val view: AnyModel,
    private val subscriptionsState: SharedState<State.Subscriptions>,
    /** Whether the async content this controller is in was replaced, or `null` in the static tree. */
    private val isParentReleased: StateFlow<Boolean>? = null,
    environment: ModelEnvironment,
    properties: ModelProperties
) : BaseModel<View, SubscriptionsControllerInfo, BaseModel.Listener>(
    viewInfo = viewInfo,
    environment = environment,
    properties = properties
) {

    private val identifier = viewInfo.identifier
    private var stream: Job? = null
    private val eventsListener: Job

    /** The session of the active stream. A refresh reaches only this controller's. */
    private var session: SubscriptionsUpdates? = null

    init {
        eventsListener = environment.layoutEvents
            .filterIsInstance<LayoutEvent.SubscriptionsRefresh>()
            .filter { it.identifier == identifier }
            .onEach { refresh(it.types) }
            .launchIn(modelScope)

        isParentReleased?.let { released ->
            modelScope.launch {
                released.first { it }
                release()
            }
        }
    }

    /** Read at the moment of use, since [release] runs a dispatch after the owner is released. */
    private val isReleased: Boolean
        get() = isParentReleased?.value == true

    private fun release() {
        eventsListener.cancel()
        stream?.cancel()
        stream = null
        session = null
    }

    /** Wraps a view without resizing it, so what it wraps answers for it. */
    override fun establishesLength(direction: Direction): Boolean =
        view.establishesLength(direction)

    override fun onCreateView(
        context: Context,
        viewEnvironment: ViewEnvironment,
        itemProperties: ItemProperties?
    ): View {
        load()
        return view.createView(context, viewEnvironment, itemProperties)
    }

    /**
     * What a `refresh` outcome does. [types] is `null` for every kind of list.
     */
    fun refresh(types: Set<SubscriptionsListType>?) {
        if (isReleased) return

        when (subscriptionsState.changes.value) {
            is State.Subscriptions.Error -> load()
            is State.Subscriptions.Loading ->
                UALog.v { "Ignoring subscriptions refresh, the first load is in flight" }
            is State.Subscriptions.Loaded -> {
                val requested = types ?: SubscriptionsListType.entries.toSet()
                if (requested.isEmpty()) {
                    UALog.d { "Ignoring subscriptions refresh, it names no kind of list" }
                    return
                }
                session?.refresh(requested)
            }
        }
    }

    /** Starts loading unless a stream is already active, including a first load still in flight. */
    fun load() {
        // Before anything is written: a released controller must not touch a state it shares.
        if (isReleased) return
        if (stream?.isActive == true) return

        subscriptionsState.update { State.Subscriptions.Loading(identifier) }

        val updates = environment.subscriptionsProvider.updates()
        session = updates

        stream = modelScope.launch {
            val error = try {
                updates.snapshots.collect { result ->
                    if (isReleased) {
                        return@collect
                    }
                    // A failure throws, which ends the stream.
                    val snapshot = result.getOrThrow()
                    subscriptionsState.update { State.Subscriptions.Loaded(identifier, snapshot) }
                }
                // The stream ends only with a failure.
                SubscriptionsError.FAILED
            } catch (e: CancellationException) {
                throw e
            } catch (e: SubscriptionsException) {
                e.error
            } catch (e: Exception) {
                UALog.w(e) { "Failed to load subscriptions" }
                SubscriptionsError.FAILED
            }

            if (isReleased) {
                return@launch
            }

            subscriptionsState.update { State.Subscriptions.Error(identifier, error) }
        }
    }
}
