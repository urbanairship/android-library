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
import com.urbanairship.android.layout.environment.ViewEnvironment
import com.urbanairship.android.layout.info.SubscriptionsControllerInfo
import com.urbanairship.android.layout.property.Direction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

/**
 * Loads the user's subscription lists and publishes them, as `$subscriptions.current`, for the
 * views inside it.
 *
 * Loading starts when the view is created. It does nothing while a stream is active, so a view
 * that is created again, such as a pager page returning, does not start a second one. A stream
 * that threw, or ended, is no longer active, so it can be started again, which a `refetch`
 * outcome that names this controller does while the status is `error`. In any other status a
 * `refetch` does nothing: a loaded state follows its stream, and a first load still in flight is
 * not stuck.
 */
internal class SubscriptionsController(
    viewInfo: SubscriptionsControllerInfo,
    val view: AnyModel,
    private val subscriptionsState: SharedState<State.Subscriptions>,
    environment: ModelEnvironment,
    properties: ModelProperties
) : BaseModel<View, SubscriptionsControllerInfo, BaseModel.Listener>(
    viewInfo = viewInfo,
    environment = environment,
    properties = properties
) {

    private val identifier = viewInfo.identifier
    private var stream: Job? = null

    init {
        environment.layoutEvents
            .filterIsInstance<LayoutEvent.SubscriptionsRefetch>()
            .filter { it.identifier == identifier }
            .onEach { refetch() }
            .launchIn(modelScope)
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

    /** Tries to load again after a failure. Does nothing in any other status. */
    fun refetch() {
        if (subscriptionsState.changes.value !is State.Subscriptions.Error) {
            UALog.v { "Ignoring subscriptions refetch, subscriptions are not in error" }
            return
        }
        load()
    }

    /** Starts loading unless a stream is already active, including a first load still in flight. */
    fun load() {
        if (stream?.isActive == true) return

        subscriptionsState.update { State.Subscriptions.Loading(identifier) }

        stream = modelScope.launch {
            val error = try {
                environment.subscriptionsProvider.updates().collect { result ->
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

            subscriptionsState.update { State.Subscriptions.Error(identifier, error) }
        }
    }
}
