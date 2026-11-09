/* Copyright Airship and Contributors */
package com.urbanairship.android.layout.model

import com.urbanairship.android.layout.environment.LayoutEvent
import com.urbanairship.android.layout.environment.LayoutState
import com.urbanairship.android.layout.environment.ModelEnvironment
import com.urbanairship.android.layout.environment.State
import com.urbanairship.android.layout.environment.VideoCommand
import com.urbanairship.android.layout.property.Outcome
import com.urbanairship.UALog
import com.urbanairship.json.JsonValue
import kotlinx.coroutines.launch

/**
 * Outcomes that the processor cannot resolve internally and must be handled
 * by the caller (dismissal, form actions, running Airship actions, async view reload).
 */
internal sealed class HandlerOutcome {
    data class Dismiss(val cancel: Boolean) : HandlerOutcome()
    data class FormAction(val command: Outcome.Form.Command) : HandlerOutcome()
    data class RunActions(val actions: Map<String, JsonValue>) : HandlerOutcome()
    data class AsyncViewReload(val identifier: String) : HandlerOutcome()
}

/**
 * Resolves [Outcome] values into state updates (pager, video, state actions) and external work.
 *
 * Pager navigation, playback, video, and state actions are handled directly by the processor.
 * Dismiss, form, airship-action, and async-view-reload outcomes are forwarded to the
 * caller-supplied [handlerOutcome] callback.
 *
 * Subclasses (e.g. inside [PagerModel]) can override the protected pager methods to manipulate
 * pager state synchronously instead of going through the layout-event bus.
 */
internal open class ThomasOutcomeProcessor(
    protected val environment: ModelEnvironment,
    protected val layoutState: LayoutState
) {
    open suspend fun process(
        outcomes: List<Outcome>?,
        formValue: Any? = null,
        handlerOutcome: suspend (HandlerOutcome) -> Unit = {}
    ) {
        if (outcomes.isNullOrEmpty()) return

        for (outcome in outcomes) {
            resolve(outcome, formValue, handlerOutcome)
        }
    }

    private suspend fun resolve(
        outcome: Outcome,
        formValue: Any?,
        handlerOutcome: suspend (HandlerOutcome) -> Unit
    ) {
        when (outcome) {
            is Outcome.SetStateAction ->
                layoutState.processStateActions(listOf(outcome.action), formValue)

            is Outcome.AirshipAction ->
                handlerOutcome(HandlerOutcome.RunActions(outcome.actions))

            is Outcome.Dismiss ->
                handlerOutcome(HandlerOutcome.Dismiss(outcome.cancel))

            is Outcome.Form ->
                handlerOutcome(HandlerOutcome.FormAction(outcome.command))

            is Outcome.AsyncViewRetry ->
                handlerOutcome(HandlerOutcome.AsyncViewReload(outcome.identifier))

            is Outcome.PagerStepNavigation -> handlePagerStep(outcome)
            is Outcome.PagerJumpNavigation -> handlePagerJump(outcome)
            is Outcome.PagerPlayback -> handlePagerPlayback(outcome)

            is Outcome.MediaPlayback -> handleMediaPlayback(outcome)
            is Outcome.MediaAudio -> handleMediaAudio(outcome)

            is Outcome.Subscriptions -> handleSubscriptions(outcome)
        }
    }

    // -- Pager: overridable for PagerModel's synchronous handling --

    protected open suspend fun handlePagerStep(outcome: Outcome.PagerStepNavigation) {
        when (outcome.direction) {
            Outcome.PagerStepNavigation.Direction.NEXT -> {
                when (outcome.boundaryBehavior) {
                    Outcome.PagerStepNavigation.BoundaryBehavior.DISMISS ->
                        broadcast(LayoutEvent.Pager.Next(PagerNextFallback.DISMISS, layoutState.pager))
                    Outcome.PagerStepNavigation.BoundaryBehavior.WRAP ->
                        broadcast(LayoutEvent.Pager.Next(PagerNextFallback.FIRST, layoutState.pager))
                    Outcome.PagerStepNavigation.BoundaryBehavior.IGNORE ->
                        broadcast(LayoutEvent.Pager.Next(PagerNextFallback.NONE, layoutState.pager))
                }
            }
            Outcome.PagerStepNavigation.Direction.PREVIOUS ->
                broadcast(LayoutEvent.Pager.Previous(layoutState.pager))
        }
    }

    protected open suspend fun handlePagerJump(outcome: Outcome.PagerJumpNavigation) {
        when (outcome.page) {
            Outcome.PagerJumpNavigation.Page.START ->
                broadcast(LayoutEvent.Pager.Start(layoutState.pager))
            Outcome.PagerJumpNavigation.Page.END ->
                broadcast(LayoutEvent.Pager.End(layoutState.pager))
        }
    }

    protected open fun handlePagerPlayback(outcome: Outcome.PagerPlayback) {
        environment.modelScope.launch {
            when (outcome.command) {
                Outcome.PagerPlayback.Command.PAUSE ->
                    broadcast(LayoutEvent.Pager.Pause(layoutState.pager))
                Outcome.PagerPlayback.Command.RESUME ->
                    broadcast(LayoutEvent.Pager.Resume(layoutState.pager))
                Outcome.PagerPlayback.Command.TOGGLE ->
                    broadcast(LayoutEvent.Pager.PauseToggle(layoutState.pager))
            }
        }
    }

    // -- Media: always handled directly via VideoCommandChannel --

    private fun handleMediaPlayback(outcome: Outcome.MediaPlayback) {
        when (outcome.command) {
            Outcome.MediaPlayback.Command.PLAY ->
                sendVideoCommand(VideoCommand.Play)
            Outcome.MediaPlayback.Command.PAUSE ->
                sendVideoCommand(VideoCommand.Pause)
            Outcome.MediaPlayback.Command.TOGGLE ->
                sendVideoCommand(VideoCommand.TogglePlay)
        }
    }

    private fun handleMediaAudio(outcome: Outcome.MediaAudio) {
        when (outcome.command) {
            Outcome.MediaAudio.Command.MUTE ->
                sendVideoCommand(VideoCommand.Mute)
            Outcome.MediaAudio.Command.UNMUTE ->
                sendVideoCommand(VideoCommand.Unmute)
            Outcome.MediaAudio.Command.TOGGLE ->
                sendVideoCommand(VideoCommand.ToggleMute)
        }
    }

    // -- Subscriptions: acts on the nearest subscriptions_controller, the one in this layout state --

    private suspend fun handleSubscriptions(outcome: Outcome.Subscriptions) {
        val state = layoutState.subscriptions?.changes?.value
        if (state == null) {
            UALog.d { "Ignoring subscriptions outcome, there is no subscriptions controller in scope" }
            return
        }

        // The controller owns the stream, so it decides what a refresh does in each status.
        val command = outcome.command
        if (command is Outcome.Subscriptions.Command.Refresh) {
            broadcast(LayoutEvent.SubscriptionsRefresh(state.identifier, command.types))
            return
        }

        val loaded = state as? State.Subscriptions.Loaded
        if (loaded == null) {
            UALog.d { "Ignoring subscriptions outcome, subscriptions are not loaded" }
            return
        }

        SubscriptionsOutcomeResolver.resolve(outcome, loaded.snapshot)
            ?.let(environment.subscriptionsProvider::apply)
    }

    private suspend fun broadcast(event: LayoutEvent) {
        environment.eventHandler.broadcast(event)
    }

    private fun sendVideoCommand(command: VideoCommand) {
        layoutState.videoControl?.commandChannel?.send(command)
    }
}
