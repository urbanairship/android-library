/* Copyright Airship and Contributors */

package com.urbanairship.iam

import android.content.Context
import com.urbanairship.AirshipDispatchers
import com.urbanairship.UALog
import com.urbanairship.actions.Action
import com.urbanairship.actions.run
import com.urbanairship.android.layout.analytics.DisplayResult
import com.urbanairship.android.layout.analytics.events.LayoutResolutionEvent
import com.urbanairship.android.layout.assets.AssetCacheManager
import com.urbanairship.audience.VariantAudience
import com.urbanairship.automation.AutomationSchedule
import com.urbanairship.automation.engine.AutomationExecutorDelegate
import com.urbanairship.automation.engine.InterruptedBehavior
import com.urbanairship.automation.engine.PreparedScheduleInfo
import com.urbanairship.automation.engine.recordExecution
import com.urbanairship.automation.engine.ScheduleExecuteResult
import com.urbanairship.automation.engine.ScheduleReadyResult
import com.urbanairship.automation.limits.AutomationLedgerInterface
import com.urbanairship.automation.limits.LedgerExecutionResult
import com.urbanairship.automation.utils.ScheduleConditionsChangedNotifier
import com.urbanairship.iam.analytics.InAppMessageAnalyticsFactory
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class InAppMessageAutomationExecutor(
    private val context: Context,
    private val assetManager: AssetCacheManager,
    private val analyticsFactory: InAppMessageAnalyticsFactory,
    private val scheduleConditionsChangedNotifier: ScheduleConditionsChangedNotifier,
    private val ledger: AutomationLedgerInterface,
    dispatcher: CoroutineDispatcher = AirshipDispatchers.IO
) : AutomationExecutorDelegate<PreparedInAppMessageData> {

    private val scope = CoroutineScope(dispatcher + SupervisorJob())

    var displayDelegate: InAppMessageDisplayDelegate? = null
        get() { synchronized(this) { return field } }
        set(value) { synchronized(this) { field = value } }

    override fun isReady(
        data: PreparedInAppMessageData,
        preparedScheduleInfo: PreparedScheduleInfo
    ): ScheduleReadyResult {
        if (!data.displayAdapter.isReady.value) {
            UALog.i { "Schedule ${preparedScheduleInfo.scheduleId} display adapter not ready" }
            scope.launch {
                data.displayAdapter.isReady.first { it }
                scheduleConditionsChangedNotifier.notifyChanged()
            }
            return ScheduleReadyResult.NOT_READY
        }

        if (!data.displayCoordinator.isReady.value) {
            UALog.i { "Schedule ${preparedScheduleInfo.scheduleId} display coordinator not ready" }
            scope.launch {
                data.displayCoordinator.isReady.first { it }
                scheduleConditionsChangedNotifier.notifyChanged()
            }
            return ScheduleReadyResult.NOT_READY
        }

        val isReady = displayDelegate?.isMessageReadyToDisplay(data.message, preparedScheduleInfo.scheduleId)
            ?: true

        if (!isReady) {
            UALog.i { "Schedule ${preparedScheduleInfo.scheduleId} InAppMessageDisplayDelegate not ready" }
            return ScheduleReadyResult.NOT_READY
        }

        return ScheduleReadyResult.READY
    }

    override suspend fun execute(
        data: PreparedInAppMessageData,
        preparedScheduleInfo: PreparedScheduleInfo
    ): ScheduleExecuteResult = withContext(Dispatchers.Main.immediate) {

        /**
         * Suspending calls until before the message starts to display should be avoided otherwise
         * the display will happen on another run loop and any guarantees about the state of the
         * app are lost.
         */

        if (!preparedScheduleInfo.additionalAudienceCheckResult) {
            UALog.i { "Schedule ${preparedScheduleInfo.scheduleId} missed additional audience check." }
            data.analytics.recordEvent(
                event = LayoutResolutionEvent.audienceExcluded(),
                layoutContext = null
            )
            // The attempt still resolved and still spends the schedule's budget,
            // so it has to reach the ledger. Without an event the limit can
            // never be reached and the schedule re-triggers forever. Nothing is
            // displayed on this path, so suspending here costs no display
            // guarantees.
            ledger.recordExecution(preparedScheduleInfo, LedgerExecutionResult.AUDIENCE_MISS)
            return@withContext ScheduleExecuteResult.FINISHED
        }

        // Display
        displayDelegate?.messageWillDisplay(data.message, preparedScheduleInfo.scheduleId)
        // A variant control or miss displays nothing, so it must not hold the coordinator's lock.
        val takesDisplayLock = !preparedScheduleInfo.resolvedToVariantNoMessage
        if (takesDisplayLock) {
            data.displayCoordinator.messageWillDisplay(data.message)
        }

        var result = ScheduleExecuteResult.FINISHED

        val variantOutcome = preparedScheduleInfo.variantAudienceResult?.outcome

        // The global holdout and a variant experiment's own no-message arm can both apply to
        // the same schedule at this last-mile point; either one alone is sufficient, so check
        // global holdout first and treat this as a single outcome rather than risk emitting both.
        if (preparedScheduleInfo.experimentResult?.isMatching == true) {
            UALog.i { "Schedule ${preparedScheduleInfo.scheduleId} part of experiment." }
            data.analytics.recordEvent(
                event = LayoutResolutionEvent.control(preparedScheduleInfo.experimentResult),
                layoutContext = null
            )
            ledger.recordExecution(preparedScheduleInfo, LedgerExecutionResult.HOLDOUT)
        } else if (variantOutcome != null && variantOutcome.isDisplaySkipped) {
            // Gated on the same property InAppMessageAutomationPreparer skips asset caching
            // on, so the two can't disagree about which outcomes display.
            UALog.i {
                "Schedule ${preparedScheduleInfo.scheduleId} skipped display: ${variantOutcome.json}"
            }
            when (variantOutcome) {
                VariantAudience.Outcome.HOLDOUT -> {
                    data.analytics.recordEvent(
                        event = LayoutResolutionEvent.variantControl(),
                        layoutContext = null
                    )
                    ledger.recordExecution(preparedScheduleInfo, LedgerExecutionResult.VARIANT_CONTROL)
                }
                // An outcome this version can't name still says the experiment resolved to
                // something other than this schedule's message, which is what variant_miss
                // reports — the weaker of the two skip claims, so it's the safe one.
                VariantAudience.Outcome.VARIANT_MISS,
                is VariantAudience.Outcome.Unknown -> {
                    data.analytics.recordEvent(
                        event = LayoutResolutionEvent.variantMiss(),
                        layoutContext = null
                    )
                    ledger.recordExecution(preparedScheduleInfo, LedgerExecutionResult.VARIANT_MISS)
                }
                // isDisplaySkipped already excluded it; listed so a new outcome won't compile
                // until it picks a side here.
                VariantAudience.Outcome.MATCHED -> Unit
            }
        } else {
            try {
                UALog.i { "Displaying message ${preparedScheduleInfo.scheduleId}" }
                val displayResult = data.displayAdapter.display(context, data.analytics)
                result = when (displayResult) {
                    DisplayResult.CANCEL, DisplayResult.DROPPED -> ScheduleExecuteResult.CANCEL
                    DisplayResult.FINISHED, DisplayResult.DROPPED_FINISHED -> ScheduleExecuteResult.FINISHED
                }
                val wasDropped = displayResult == DisplayResult.DROPPED ||
                        displayResult == DisplayResult.DROPPED_FINISHED

                // A dropped display never appeared — the request was resolved
                // out of its queue — so nothing that follows from having
                // displayed should happen: it spent no budget, or a pooled group
                // pays for a message nobody saw, and the message's actions
                // belong to a display that did not occur. A cancel, by contrast,
                // means it was displayed and then dismissed.
                if (wasDropped) {
                    UALog.i { "Display dropped ${preparedScheduleInfo.scheduleId}" }
                } else {
                    ledger.recordExecution(preparedScheduleInfo, LedgerExecutionResult.SUCCEEDED)
                    data.message.actions?.let {
                        data.actionRunner.run(it.map, Action.Situation.AUTOMATION)
                    }
                }
            } catch (ex: Exception) {
                UALog.e(ex) { "Failed to display message" }
                result = ScheduleExecuteResult.RETRY
            }
        }

        // Finished
        if (takesDisplayLock) {
            data.displayCoordinator.messageFinishedDisplaying(data.message)
        }
        displayDelegate?.messageFinishedDisplaying(data.message, preparedScheduleInfo.scheduleId)

        // Clean up assets
        if (result != ScheduleExecuteResult.RETRY) {
            assetManager.clearCache(preparedScheduleInfo.scheduleId)
        }

        return@withContext result
    }

    override suspend fun interrupted(
        schedule: AutomationSchedule,
        preparedScheduleInfo: PreparedScheduleInfo
    ): InterruptedBehavior {
        return when(schedule.data) {
            is AutomationSchedule.ScheduleData.InAppMessageData -> {
                // Push-action embedded content has no end date and can't be cancelled
                // remotely, so retrying it would keep it around forever.
                val message = schedule.data.message
                if (message.isEmbedded() && message.source != InAppMessage.Source.PUSH_ACTION) {
                    return InterruptedBehavior.RETRY
                }

                analyticsFactory
                    .makeAnalytics(schedule.data.message, preparedScheduleInfo)
                    .recordEvent(LayoutResolutionEvent.interrupted(), null)

                assetManager.clearCache(preparedScheduleInfo.scheduleId)

                return InterruptedBehavior.FINISH
            }
            else -> InterruptedBehavior.FINISH
        }
    }

    fun notifyDisplayConditionsChanged() {
        scheduleConditionsChangedNotifier.notifyChanged()
    }
}
