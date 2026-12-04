/* Copyright Airship and Contributors */

package com.urbanairship.iam.analytics

import com.urbanairship.android.layout.analytics.DefaultMessageDisplayHistoryStore
import com.urbanairship.android.layout.analytics.LayoutEventRecorderInterface
import com.urbanairship.automation.engine.PreparedScheduleInfo
import com.urbanairship.iam.InAppMessage
import com.urbanairship.iam.InAppMessageDisplayedEvent
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

internal class InAppMessageAnalyticsFactory(
    private val eventRecorder: LayoutEventRecorderInterface,
    private val displayHistoryStore: DefaultMessageDisplayHistoryStore,
    private val displayImpressionRuleProvider: InAppDisplayImpressionRuleInterface
) {
    // Dropping instead of suspending keeps tryEmit from ever failing on the display path.
    private val displayedEvents = MutableSharedFlow<InAppMessageDisplayedEvent>(
        extraBufferCapacity = DISPLAYED_EVENTS_BUFFER,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    /** Display events from every analytics instance this factory makes. */
    val messageDisplayedEvents: SharedFlow<InAppMessageDisplayedEvent> = displayedEvents.asSharedFlow()

    suspend fun makeAnalytics(
        message: InAppMessage,
        preparedScheduleInfo: PreparedScheduleInfo,
    ) : InAppMessageAnalyticsInterface {
        return InAppMessageAnalytics(
            preparedScheduleInfo = preparedScheduleInfo,
            message = message,
            displayImpressionRule = displayImpressionRuleProvider.impressionRules(message),
            eventRecorder = eventRecorder,
            historyStore = displayHistoryStore,
            displayHistory = displayHistoryStore.get(preparedScheduleInfo.scheduleId),
            displayedEvents = displayedEvents
        )
    }

    private companion object {
        const val DISPLAYED_EVENTS_BUFFER = 64
    }
}
