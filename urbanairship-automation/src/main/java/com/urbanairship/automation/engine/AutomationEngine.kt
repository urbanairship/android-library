/* Copyright Airship and Contributors */

package com.urbanairship.automation.engine

import androidx.annotation.MainThread
import androidx.annotation.RestrictTo
import com.urbanairship.AirshipDispatchers
import com.urbanairship.UALog
import com.urbanairship.automation.AutomationSchedule
import com.urbanairship.automation.engine.triggerprocessor.AutomationTriggerProcessor
import com.urbanairship.automation.engine.triggerprocessor.TriggerExecutionType
import com.urbanairship.automation.engine.triggerprocessor.TriggerResult
import com.urbanairship.automation.ledgerSharedIds
import com.urbanairship.automation.ledgerVariantAudienceId
import com.urbanairship.automation.limits.AutomationLedgerInterface
import com.urbanairship.automation.limits.LedgerExecutionResult
import com.urbanairship.automation.limits.LedgerGroupReservations
import com.urbanairship.automation.limits.LedgerLimitEvaluator
import com.urbanairship.automation.storage.AutomationStoreMigrator
import com.urbanairship.automation.updateOrCreate
import com.urbanairship.automation.utils.ScheduleConditionsChangedNotifier
import com.urbanairship.iam.InAppMessage
import com.urbanairship.util.Clock
import com.urbanairship.util.TaskSleeper
import com.urbanairship.util.minus
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.jetbrains.annotations.VisibleForTesting

/**
 * The suspending calls throw when the schedule store fails, instead of returning empty or
 * partial results, so a caller never acts on data that was not read or written. A caller that
 * records work as done (remote-data sync) skips that on a throw and retries later.
 */
internal interface AutomationEngineInterface {
    fun setEnginePaused(paused: Boolean)
    fun setExecutionPaused(paused: Boolean)
    fun start()

    suspend fun upsertSchedules(schedules: List<AutomationSchedule>)
    suspend fun stopSchedules(identifiers: List<String>)
    suspend fun cancelSchedules(identifiers: List<String>)
    suspend fun cancelSchedules(group: String)
    suspend fun cancelSchedulesWith(type: AutomationSchedule.ScheduleType)
    suspend fun getSchedules(): List<AutomationSchedule>
    suspend fun getSchedule(identifier: String): AutomationSchedule?
    suspend fun getSchedules(group: String): List<AutomationSchedule>

    /** Reconciles the ledger against the current schedules: retention + compaction. */
    suspend fun reconcileLedger()

    /** Adds [value] to the count of every manual trigger named [name]. */
    fun incrementManualTrigger(name: String, value: Double)
}

/** @hide */
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
internal class AutomationEngine(
    private val store: ScheduleStoreInterface,
    private val executor: AutomationExecutorInterface,
    private val preparer: AutomationPreparer,
    private val scheduleConditionsChangedNotifier: ScheduleConditionsChangedNotifier,
    private val eventsFeed: AutomationEventFeed,
    private val triggerProcessor: AutomationTriggerProcessor,
    private val delayProcessor: AutomationDelayProcessorInterface,
    private val eventsHistory: EventsHistory,
    private val ledger: AutomationLedgerInterface,
    private val limitEvaluator: LedgerLimitEvaluator,
    private val clock: Clock = Clock.DEFAULT_CLOCK,
    private val sleeper: TaskSleeper = TaskSleeper.default,
    private val dispatcher: CoroutineDispatcher = AirshipDispatchers.newSerialDispatcher(),
    /**
     * Serializes the executions that pool a budget through a shared ledger
     * group, so a sibling cannot read the tally while one of them is still
     * displaying and has not recorded yet.
     */
    private val groupReservations: LedgerGroupReservations = LedgerGroupReservations(),
    private val automationStoreMigrator: AutomationStoreMigrator
) : AutomationEngineInterface {

    private companion object {
        val INTERRUPTIBLE_STATES = listOf(
            AutomationScheduleState.EXECUTING,
            AutomationScheduleState.PREPARED,
            AutomationScheduleState.TRIGGERED
        )

        /** Shortest waits between attempts of a step that failed on storage; each is stretched to the store's fail-fast interval when that is longer. */
        val STORAGE_RETRY_DELAYS = listOf(1.seconds, 5.seconds, 15.seconds)
    }
    enum class ScheduleRestoreState {
        IDLE,
        IN_PROGRESS,
        RESTORED
    }

    private val supervisorJob = SupervisorJob()

    // A task that still fails on storage after its retries is abandoned; the next launch restores what it left.
    private val failureHandler = CoroutineExceptionHandler { _, e ->
        UALog.e(e) { "Automation engine task failed" }
    }
    private val scope = CoroutineScope(dispatcher + supervisorJob + failureHandler)

    private var isPaused = MutableStateFlow(false)
    private var isExecutionPaused = MutableStateFlow(false)
    private var restoreState = MutableStateFlow(ScheduleRestoreState.IDLE)
    private var pendingExecution = MutableStateFlow(setOf<PreparedData>())

    private var preprocessingDelayJobs = mutableListOf<Job>()

    @VisibleForTesting
    internal fun isStarted(): Boolean = restoreState.value != ScheduleRestoreState.IDLE

    @VisibleForTesting
    internal fun isPaused(): Boolean = isPaused.value

    @VisibleForTesting
    internal fun isExecutionPaused(): Boolean = isExecutionPaused.value

    override fun setEnginePaused(paused: Boolean) {
        isPaused.update { paused }
        triggerProcessor.setPaused(paused)
    }

    override fun setExecutionPaused(paused: Boolean) {
        isExecutionPaused.update { paused }
    }

    override fun incrementManualTrigger(name: String, value: Double) {
        eventsFeed.incrementManualTrigger(name, value)
    }

    override fun start() {
        restoreState.value = ScheduleRestoreState.IN_PROGRESS

        scope.launch {
            tolerateFailure("migrate stored automations") { automationStoreMigrator.migrateData() }
            tolerateFailure("restore schedules") { restoreSchedules() }
            // Every public call waits for RESTORED, so it must be reached even when storage fails.
            restoreState.value = ScheduleRestoreState.RESTORED

            if (!isActive) { return@launch }

            launch {
                triggerProcessor.getTriggerResults().collect {
                    if (isActive) {
                        processTriggerResult(it)
                    }
                }
            }

            // Collectors catch per item: a throw would end the collector, and with it the engine.
            launch {
                eventsFeed.feed.collect {
                    if (isActive) {
                        tolerateFailure("process automation event") { triggerProcessor.processEvent(it) }
                    }
                    eventsHistory.add(it)
                }
            }

            launch {
                combine(isPaused, isExecutionPaused) { enginePaused, executionPaused ->
                    enginePaused || executionPaused
                }.distinctUntilChanged().collect { paused ->
                    if (isActive && !paused) {
                        scheduleConditionsChangedNotifier.notifyChanged()
                    }
                }
            }

            launch {
                pendingExecution.collect {
                    UALog.d { "Processing pending execution queue update ${it.map { it.scheduleId }}" }
                    tolerateFailure("process pending executions") { processNextPendingExecution() }
                }
            }
        }
    }

    fun stop() {
        restoreState.value = ScheduleRestoreState.IDLE
        supervisorJob.cancelChildren()
    }

    private suspend fun cancelPreprocessDelayJobs(): Unit = withContext(dispatcher) {
        preprocessingDelayJobs.removeAll {
            it.cancel()
            true
        }
    }

    private suspend fun preprocessDelay(data: AutomationScheduleData): Boolean = withContext(dispatcher) {
        val delay = data.schedule.delay ?: return@withContext true
        val scheduleId = data.schedule.identifier
        val triggerDate = data.triggerInfo?.date ?: data.scheduleStateChangeDate

        val job = async {
            UALog.v {"Preprocessing delay $scheduleId" }
            delayProcessor.preprocess(delay, triggerDate)
            UALog.v {"Finished preprocessing delay $scheduleId" }
        }

        preprocessingDelayJobs.add(job)
        job.join()
        preprocessingDelayJobs.remove(job)
        return@withContext job.isCompleted
    }

    private suspend fun tolerateFailure(description: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            UALog.e(e) { "Failed to $description" }
        }
    }

    /**
     * Runs [block], running it again after each of [STORAGE_RETRY_DELAYS] while it fails on storage.
     *
     * A wait is stretched to the fail-fast interval the store reports when that is longer, so an
     * attempt does not land inside it. A retry reruns the whole block, so it must be safe to repeat.
     *
     * @param description What the block does, for the log.
     * @param block The step to run.
     * @return The block's result.
     */
    private suspend fun <T> retryingStorageFailures(description: String, block: suspend () -> T): T {
        for (wait in STORAGE_RETRY_DELAYS) {
            try {
                return block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Anything else would fail the same way again, only later.
                if (!e.isStorageFailure()) throw e
                val retryIn = maxOf(wait, e.storeUnavailableFor())
                UALog.w(e) { "Failed to $description, retrying in $retryIn" }
                delay(retryIn)
            }
        }
        return block()
    }

    /**
     * Runs [block] now and, if it fails on storage, retries it in a background task.
     *
     * For steps the caller must not wait on, such as one schedule's part of the restore.
     *
     * @param description What the block does, for the log.
     * @param block The step to run; a retry reruns all of it, so it must be safe to repeat.
     */
    private suspend fun runOrRetryInBackground(description: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!e.isStorageFailure()) throw e
            UALog.w(e) { "Failed to $description, retrying in the background" }
            scope.launch { retryingStorageFailures(description, block) }
        }
    }

    private suspend fun waitForScheduleRestore() {
        restoreState.first { it == ScheduleRestoreState.RESTORED }
    }

    override suspend fun stopSchedules(identifiers: List<String>) = withContext(dispatcher) {
        waitForScheduleRestore()

        UALog.d { "Stopping schedules $identifiers" }

        val timestamp = clock.now()
        for (item in identifiers) {
            updateState(item) { data ->
                data.setSchedule(data.schedule.copyWith(endDate = timestamp))
                data.finished(timestamp)
            }
        }

        cancelPreprocessDelayJobs()
    }

    override suspend fun upsertSchedules(schedules: List<AutomationSchedule>) = withContext(dispatcher) {
        waitForScheduleRestore()

        val idToSchedule = schedules.associateBy { it.identifier }
        val idToScheduleKeys = idToSchedule.keys

        UALog.d { "Updating schedules $idToScheduleKeys" }

        // The ledger read is a suspending DB call and cannot run inside the
        // store's update block, so resolve each schedule's over-limit state up
        // front and feed it in.
        val overLimitById = idToSchedule.mapValues { (_, schedule) -> isOverLimit(schedule) }

        val updatedSchedules = store.upsertSchedules(idToSchedule.keys.toList()) { identifier, data ->
            val schedule = requireNotNull(idToSchedule[identifier])
            val stored = schedule.updateOrCreate(data, clock.now())
            stored.updateState(clock.now(), overLimitById[identifier] ?: false)
        }

        triggerProcessor.updateSchedules(updatedSchedules)
        cancelPreprocessDelayJobs()
    }

    override suspend fun cancelSchedules(identifiers: List<String>) = withContext(dispatcher) {
        waitForScheduleRestore()

        UALog.d { "Cancelling schedules ${identifiers})" }

        store.deleteSchedules(identifiers)
        triggerProcessor.cancel(identifiers)
        cancelPreprocessDelayJobs()
    }

    override suspend fun cancelSchedules(group: String) = withContext(dispatcher) {
        waitForScheduleRestore()

        UALog.d { "Cancelling schedules with group ${group})" }

        store.deleteSchedules(group)
        triggerProcessor.cancel(group)
        cancelPreprocessDelayJobs()
    }

    override suspend fun cancelSchedulesWith(type: AutomationSchedule.ScheduleType) = withContext(dispatcher) {
        waitForScheduleRestore()

        UALog.d { "Cancelling schedules with type ${type})" }

        //we don't store schedule type as a separate field, but it's a part of airship json, so we
        // can't utilize room to filter out our results
        val ids = getSchedules().mapNotNull { schedule ->
            when (schedule.data) {
                is AutomationSchedule.ScheduleData.Actions -> {
                    if (type != AutomationSchedule.ScheduleType.ACTIONS) {
                        return@mapNotNull null
                    }
                    return@mapNotNull schedule.identifier
                }

                is AutomationSchedule.ScheduleData.Deferred -> {
                    if (type != AutomationSchedule.ScheduleType.DEFERRED) {
                        return@mapNotNull null
                    }
                    return@mapNotNull schedule.identifier
                }

                is AutomationSchedule.ScheduleData.InAppMessageData -> {
                    if (type != AutomationSchedule.ScheduleType.IN_APP_MESSAGE) {
                        return@mapNotNull null
                    }
                    return@mapNotNull schedule.identifier
                }
            }
        }

        store.deleteSchedules(ids)
        triggerProcessor.cancel(ids)
        cancelPreprocessDelayJobs()
    }

    override suspend fun reconcileLedger(): Unit = withContext(dispatcher) {
        waitForScheduleRestore()

        UALog.d { "Reconciling ledger" }

        // The persisted schedules, not the filtered public list: a schedule
        // lingers in the store through its edit grace period after dropping out
        // of a listing, so its ledger IDs stay live here until then — giving its
        // events a tail rather than dropping them the moment the listing
        // changes.
        val schedules = store.getSchedules().map { it.schedule }

        ledger.reconcile(
            liveScheduleIds = schedules.map { it.identifier }.toSet(),
            liveSharedIds = schedules.flatMap { it.ledgerSharedIds }.toSet()
        )
    }

    override suspend fun getSchedules(): List<AutomationSchedule> = withContext(dispatcher) {
        return@withContext store
            .getSchedules()
            .filter { !it.shouldDelete(clock.now()) }
            .map { it.schedule }
    }

    override suspend fun getSchedule(identifier: String): AutomationSchedule? = withContext(dispatcher) {
        val result = store.getSchedule(identifier) ?: return@withContext null
        if (result.isExpired(clock.now())) {
            return@withContext null
        }

        return@withContext result.schedule
    }

    override suspend fun getSchedules(group: String): List<AutomationSchedule> = withContext(dispatcher) {
        val date = clock.now()

        return@withContext store
            .getSchedules(group)
            .filter { !it.isExpired(date) }
            .map { it.schedule }
            .toList()
    }

    /** Whether the schedule has reached its limit according to the ledger. */
    private suspend fun isOverLimit(schedule: AutomationSchedule): Boolean =
        limitEvaluator.isOverLimit(schedule)

    /**
     * Looks the schedule up by ID before evaluating its ledger limit. Returns
     * `false` when the schedule can't be loaded, erring toward continuing rather
     * than silently finishing.
     */
    private suspend fun isOverLimit(scheduleId: String): Boolean {
        val data = store.getSchedule(scheduleId) ?: return false
        return isOverLimit(data.schedule)
    }

    private suspend fun updateState(
        identifier: String,
        updateBlock: (AutomationScheduleData) -> AutomationScheduleData
    ): AutomationScheduleData? {
        val result = store.updateSchedule(identifier, updateBlock) ?: return null
        triggerProcessor.updateScheduleState(identifier, result.scheduleState)
        return result
    }

    /**
     * Applies a trigger result to its schedule.
     *
     * A storage failure is retried in the background, since dropping it would lose a one-time
     * trigger such as app init. Only the limit read and the state write can fail, and both are safe
     * to repeat. A retry keeps the result's original date, is dropped while the engine is paused,
     * and starts a task only if this result moved the schedule to TRIGGERED, in this attempt or in
     * an earlier one whose write landed although it threw: retries for several firings wake
     * together and would otherwise prepare the schedule concurrently.
     *
     * @param result The trigger result to apply.
     */
    private suspend fun processTriggerResult(result: TriggerResult) {
        val date = clock.now()
        var attempts = 0
        var writtenSessionId: String? = null

        try {
            runOrRetryInBackground("process trigger result for ${result.scheduleId}") {
                val isRetry = attempts++ > 0
                // The trigger processor drops results while paused; a retry does the same.
                if (isRetry && isPaused.value) return@runOrRetryInBackground

                when(result.triggerExecutionType) {
                    TriggerExecutionType.DELAY_CANCELLATION -> {
                        val isOverLimit = isOverLimit(result.scheduleId)
                        val data = updateState(result.scheduleId) {
                            it.executionCancelled(date, isOverLimit)
                        }
                        data?.let { preparer.cancelled(it.schedule) }
                    }
                    TriggerExecutionType.EXECUTION -> {
                        // `triggered` is a no-op unless the schedule is idle, so capture
                        // whether this call is the one that moved it into TRIGGERED. A
                        // redundant trigger result leaves the state alone and records nothing.
                        var didTrigger = false
                        val isOverLimit = isOverLimit(result.scheduleId)
                        val updated = updateState(result.scheduleId) { data ->
                            val wasIdle = data.scheduleState == AutomationScheduleState.IDLE
                            data.triggered(result.triggerInfo, date, isOverLimit).also {
                                // A write can land even though it throws, so a retry also owns the session an earlier attempt wrote.
                                didTrigger = it.scheduleState == AutomationScheduleState.TRIGGERED &&
                                        (wasIdle || it.triggerSessionId == writtenSessionId)
                                if (didTrigger) writtenSessionId = it.triggerSessionId
                            }
                        }

                        if (didTrigger && updated != null) {
                            ledger.recordTriggered(
                                scheduleId = updated.schedule.identifier,
                                sharedIds = updated.schedule.ledgerSharedIds,
                                triggerId = result.triggerInfo.triggerId,
                                variantAudienceId = updated.schedule.ledgerVariantAudienceId
                            )
                        }
                        if (didTrigger || !isRetry) {
                            startTaskToProcessTriggeredSchedule(result.scheduleId)
                        }
                    }
                }
            }
        } catch (ex: CancellationException) {
            throw ex
        } catch (ex: Exception) {
            UALog.e(ex) { "Failed to process trigger result $result" }
        }
    }

    private suspend fun restoreSchedules() {
        val now = clock.now()

        // Only the load is retried as a whole: each schedule's steps below retry their own writes.
        // Without it no stored trigger is armed this session, since remote-data sync skips unchanged data.
        val schedules = retryingStorageFailures("load schedules") {
            store
                .getSchedules()
                .sortedWith(AutomationScheduleData.Comparator(now))
                .also { triggerProcessor.restoreSchedules(it) }
        }

        // Handle interrupted
        schedules.filter {
            it.isInState(INTERRUPTIBLE_STATES)
        }.forEach { data ->
            tolerateFailure("restore interrupted schedule ${data.schedule.identifier}") {
                restoreInterrupted(data, now)
            }
        }

        // Restore Intervals
        schedules
            .filter { it.scheduleState == AutomationScheduleState.PAUSED }
            .forEach { data ->
                val interval = data.schedule.interval ?: Duration.ZERO
                val remaining = interval - (clock.now() - data.scheduleStateChangeDate)
                handleInterval(remaining, data.schedule.identifier)
            }

        // Delete finished schedules
        val toDelete = schedules
            .filter { it.shouldDelete(now) }
            .map { it.schedule.identifier }

        if (toDelete.isNotEmpty()) {
            tolerateFailure("delete finished schedules") {
                store.deleteSchedules(toDelete)
                triggerProcessor.cancel(toDelete)
            }
        }
    }

    /**
     * Settles a schedule the last session left TRIGGERED, PREPARED or EXECUTING.
     *
     * The executor is told about an interrupted execution once; only the steps after it are
     * retried (the ledger record skips an execution already recorded), so the interruption is not
     * reported twice.
     *
     * @param data The schedule as loaded at restore.
     * @param now The restore time, used for the state change.
     */
    private suspend fun restoreInterrupted(data: AutomationScheduleData, now: Instant) {
        val scheduleId = data.schedule.identifier
        val preparedInfo = data.preparedScheduleInfo

        if (data.scheduleState == AutomationScheduleState.EXECUTING && preparedInfo != null) {
            val behavior = executor.interrupted(data.schedule, preparedInfo)
            val retry = behavior == InterruptedBehavior.RETRY

            runOrRetryInBackground("restore interrupted execution of $scheduleId") {
                if (!retry) {
                    // The schedule executed - it was displaying or running actions
                    // when the app went away - so it consumed budget. Record the
                    // outcome unless the executor already got to, then read the
                    // ledger with it counted.
                    ledger.recordExecutionIfNoneSince(
                        scheduleId = scheduleId,
                        sharedIds = preparedInfo.ledgerSharedIds,
                        triggerId = preparedInfo.triggerId,
                        variantAudienceId = preparedInfo.variantAudienceId,
                        result = LedgerExecutionResult.INTERRUPTED,
                        cancel = false,
                        since = data.scheduleStateChangeDate
                    )
                }

                val isOverLimit = isOverLimit(data.schedule)
                val updated = updateState(scheduleId) {
                    it.executionInterrupted(now, retry = retry, isOverLimit = isOverLimit)
                }
                when (updated?.scheduleState) {
                    AutomationScheduleState.PAUSED ->
                        handleInterval(updated.schedule.interval ?: Duration.ZERO, scheduleId)
                    AutomationScheduleState.TRIGGERED ->
                        startTaskToProcessTriggeredSchedule(scheduleId)
                    else -> {}
                }
            }
        } else {
            runOrRetryInBackground("restore interrupted preparation of $scheduleId") {
                val isOverLimit = isOverLimit(data.schedule)
                val updated = updateState(scheduleId) { it.prepareInterrupted(now, isOverLimit) }
                if (updated?.scheduleState == AutomationScheduleState.TRIGGERED) {
                    startTaskToProcessTriggeredSchedule(scheduleId)
                }
            }
        }
    }

    /**
     * Starts a task that prepares a TRIGGERED schedule and queues it for execution.
     *
     * The task retries storage failures. Once it has taken the schedule, a retry first sends it
     * back to TRIGGERED, since a failed attempt can leave it PREPARED with nothing queued.
     *
     * @param scheduleId The schedule to process.
     * @param resumePrepared Whether the caller is handing back a PREPARED schedule it could not run.
     */
    private suspend fun startTaskToProcessTriggeredSchedule(
        scheduleId: String,
        resumePrepared: Boolean = false
    ) {
        scope.launch {
            UALog.v { "Processing triggered schedule $scheduleId" }
            var owned = resumePrepared
            retryingStorageFailures("process triggered schedule $scheduleId") {
                if (owned) resetPreparation(scheduleId)
                processTriggeredSchedule(scheduleId) { owned = true }
            }
        }
        // Give the task above a chance to run
        yield()
    }

    /**
     * Sends a PREPARED schedule back to TRIGGERED, or finishes it when it is over its limit or expired.
     *
     * A schedule this finishes is reported to the preparer as cancelled, so it can release what the
     * earlier prepare held.
     *
     * @param scheduleId The schedule to reset.
     */
    private suspend fun resetPreparation(scheduleId: String) {
        val isOverLimit = isOverLimit(scheduleId)
        var finishedHere = false
        val updated = updateState(scheduleId) {
            val wasInterruptible = it.isInState(
                listOf(AutomationScheduleState.PREPARED, AutomationScheduleState.TRIGGERED)
            )
            it.prepareInterrupted(clock.now(), isOverLimit).also { result ->
                finishedHere = wasInterruptible && result.scheduleState == AutomationScheduleState.FINISHED
            }
        }
        if (finishedHere && updated != null) preparer.cancelled(updated.schedule)
    }

    /**
     * Prepares a TRIGGERED schedule and queues it for execution.
     *
     * @param scheduleId The schedule to process.
     * @param onOwned Called once the schedule is confirmed TRIGGERED and this call goes on to prepare it.
     */
    private suspend fun processTriggeredSchedule(scheduleId: String, onOwned: () -> Unit) {
        // Check if we are paused
        if (isExecutionPaused.value) {
            // Wait for it to be resumed
            isExecutionPaused.first { !it }
        }

        val data = store.getSchedule(scheduleId)
        if (data == null) {
            UALog.v { "Aborting processing schedule $scheduleId, no longer in database." }
            return
        }

        if (!data.isInState(listOf(AutomationScheduleState.TRIGGERED))) {
            UALog.v { "Aborting processing schedule $data, no longer triggered." }
            return
        }
        onOwned()

        if (!preprocessDelay(data)) {
            UALog.v {"Preprocessing delay interrupted $data, retrying" }
            processTriggeredSchedule(scheduleId, onOwned)
        }

        if (store.getSchedule(scheduleId) != data) {
            UALog.v {"Trigger data has changed since preprocessing, retrying $scheduleId" }
            processTriggeredSchedule(scheduleId, onOwned)
            return
        }

        if (!data.isActive(clock.now())) {
            UALog.v { "Aborting processing schedule $data, no longer active." }
            preparer.cancelled(data.schedule)
            return
        }

        prepareSchedule(data)?.let { processPrepared(it) }
    }

    private suspend fun processPrepared(preparedData: PreparedData) {
        waitForConditions(preparedData)

        if (!checkStillValid(preparedData)) {
            val isOverLimit = isOverLimit(preparedData.schedule.schedule)
            val updated = updateState(preparedData.scheduleId) {
                it.executionInvalidated(clock.now(), isOverLimit)
            }

            if (updated?.scheduleState == AutomationScheduleState.TRIGGERED) {
                startTaskToProcessTriggeredSchedule(preparedData.scheduleId)
            } else {
                preparer.cancelled(preparedData.schedule.schedule)
            }

            return
        }

        pendingExecution.update { value ->
            value.toMutableSet().also { it.add(preparedData) }
        }
    }

    private suspend fun processNextPendingExecution() {
        val next = pendingExecution.value
            .minByOrNull { it.priority } ?: return

        UALog.d { "Processing next pending schedule for execution: ${next.schedule}" }

        pendingExecution.update { value ->
            value.toMutableSet().also { it.remove(next) }
        }

        val jobRan = MutableStateFlow(false)

        scope.launch {
            withContext(Dispatchers.Main) {
                jobRan.update { true }
                val isReady = handBackOnStorageFailure(next) {
                    checkStillValid(next) &&
                            delayProcessor.areConditionsMet(next.schedule.schedule.delay)
                } ?: return@withContext

                if (!isReady) {
                    UALog.v { "Schedule no loner ready for execution ${next.schedule}" }
                    handBackOnStorageFailure(next) { processPrepared(next) }
                } else {
                    UALog.v { "Attempting to execute ${next.schedule}" }

                    val handled = attemptExecute(next.schedule, next.preparedSchedule)
                    UALog.v { "Execution attempt finished ${next.schedule}, success: $handled" }
                    if (!handled) {
                        pendingExecution.update { value ->
                            value.toMutableSet().also { it.add(next) }
                        }
                    }
                }
            }
        }

        jobRan.first { it }
    }

    /**
     * Runs a pre-execution step for [prepared], sending the schedule back to be prepared again if
     * the step fails on storage.
     *
     * The schedule has already left the pending queue, so without the hand-back it would stay
     * PREPARED for the rest of the session.
     *
     * @param prepared The schedule taken off the pending queue.
     * @param step The step to run; it must not start the execution.
     * @return The step's result, or null when the schedule was handed back.
     */
    private suspend fun <T> handBackOnStorageFailure(prepared: PreparedData, step: suspend () -> T): T? {
        return try {
            step()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!e.isStorageFailure()) throw e
            UALog.w(e) { "Failed to check ${prepared.scheduleId} before execution, preparing it again" }
            startTaskToProcessTriggeredSchedule(prepared.scheduleId, resumePrepared = true)
            null
        }
    }

    private suspend fun checkStillValid(prepared: PreparedData): Boolean {
        // Make sure we are still up to date. Data might change due to a change
        // in the data, schedule was cancelled, or if a delay cancellation trigger
        // was fired.
        val fromStore = store.getSchedule(prepared.scheduleId)
        if (fromStore == null ||
            fromStore.scheduleState != AutomationScheduleState.PREPARED ||
            fromStore.schedule != prepared.schedule.schedule) {
            UALog.v { "Prepared schedule no longer up to date, no longer valid ${prepared.schedule}" }
            return false
        }

        if (!prepared.schedule.isActive(clock.now())) {
            UALog.v { "Prepared schedule no longer active, no longer valid ${prepared.schedule}" }
            return false
        }

        if (!executor.isValid(prepared.schedule.schedule)) {
            UALog.v { "Prepared schedule no longer valid ${prepared.schedule}" }
            return false
        }

        return true
    }

    private suspend fun waitForConditions(preparedData: PreparedData) {
        val triggerDate = preparedData.schedule.triggerInfo?.date ?: preparedData.schedule.scheduleStateChangeDate
        // Wait for conditions
        UALog.v { "Waiting for delay conditions $preparedData" }

        delayProcessor.process(
            delay = preparedData.schedule.schedule.delay,
            triggerDate = triggerDate
        )

        UALog.v { "Delay conditions met $preparedData" }
    }

    private suspend fun prepareSchedule(data: AutomationScheduleData): PreparedData? {
        UALog.v { "Preparing schedule $data" }

        val result = preparer.prepare(
            data.schedule,
            data.triggerInfo?.context,
            data.triggerSessionId,
            data.triggerInfo?.triggerId
        )
        UALog.v { "Preparing schedule $data result: $result" }

        return try {
            retryingStorageFailures("save prepare result for ${data.schedule.identifier}") {
                savePrepareResult(data, result)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!e.isStorageFailure()) throw e
            // Rethrowing would let the task's retry prepare again; it stays TRIGGERED for the next launch.
            UALog.e(e) { "Failed to save prepare result for ${data.schedule.identifier}" }
            if (result is SchedulePrepareResult.Prepared) preparer.cancelled(data.schedule)
            null
        }
    }

    /**
     * Applies a prepare result to the stored schedule.
     *
     * Safe to repeat: the transition applies only while the schedule is TRIGGERED, so a retry
     * after a write that landed leaves it as it is.
     *
     * @param data The schedule as it was when prepare started.
     * @param result What prepare returned.
     * @return The prepared schedule to queue, or null when there is nothing to execute.
     */
    private suspend fun savePrepareResult(
        data: AutomationScheduleData,
        result: SchedulePrepareResult
    ): PreparedData? {
        // Read the ledger after prepare so a penalizing audience miss, whose
        // `audience_miss` event is recorded during prepare, is already counted.
        // Only the transitions below consult it, so skip the read otherwise.
        val isOverLimit = when (result) {
            is SchedulePrepareResult.Prepared,
            SchedulePrepareResult.Penalize,
            SchedulePrepareResult.Skip -> isOverLimit(data.schedule)
            else -> false
        }

        val updated = updateState(data.schedule.identifier) {
            if (!it.isInState(listOf(AutomationScheduleState.TRIGGERED))) {
                UALog.v { "Schedule $data no longer triggered" }
                return@updateState it
            }

            return@updateState when(result) {
                is SchedulePrepareResult.Prepared -> {
                    it.prepared(result.schedule.info, clock.now(), isOverLimit)
                }
                SchedulePrepareResult.Penalize -> {
                    it.prepareCancelled(clock.now(), penalize = true, isOverLimit = isOverLimit)
                }
                SchedulePrepareResult.Skip -> {
                    it.prepareCancelled(clock.now(), penalize = false, isOverLimit = isOverLimit)
                }
                else -> { it }
            }
        } ?: data

        return when(result) {
            SchedulePrepareResult.Cancel -> {
                store.deleteSchedules(listOf(data.schedule.identifier))
                null
            }
            is SchedulePrepareResult.Prepared -> {
                // Make sure the transition actually applied. The schedule might have left
                // the TRIGGERED state while prepare was in flight (e.g., a delay
                // cancellation trigger fired), making `prepared` a no-op.
                if (updated.scheduleState == AutomationScheduleState.PREPARED &&
                    updated.preparedScheduleInfo == result.schedule.info) {
                    PreparedData(updated, result.schedule)
                } else {
                    preparer.cancelled(data.schedule)
                    null
                }
            }
            SchedulePrepareResult.Skip -> {
                null
            }
            SchedulePrepareResult.Penalize -> {
                null
            }
            SchedulePrepareResult.Invalidate -> {
                startTaskToProcessTriggeredSchedule(data.schedule.identifier)
                null
            }
        }
    }

    @MainThread
    private suspend fun attemptExecute(
        data: AutomationScheduleData,
        preparedSchedule: PreparedSchedule
    ) : Boolean {

        val scheduleID = data.schedule.identifier
        val sharedIds = data.schedule.ledgerSharedIds

        // Schedules pooling a budget through `ledger_config.shared_ids` are
        // limited by a tally another schedule can add to, and the last check ran
        // at prepare time — before the delay conditions and the pending
        // execution queue, so arbitrarily long ago. Re-read before spending it.
        //
        // Ahead of `checkReady` because that charges the schedule's frequency
        // constraints, and an attempt this drops must not spend an occurrence.
        //
        // Only worth reading for a pooled schedule: with no shared IDs the sole
        // writer of a counting event is this schedule's own execution, which
        // cannot have happened while it sat here prepared.
        //
        // Every pooled schedule re-reads again once it has the group(s), so on
        // an uncontended group this looks like one read too many. It is not:
        // this one drops an already-spent schedule without first queueing
        // behind a sibling's whole display.
        if (sharedIds.isNotEmpty()) {
            val isSpent = handBackOnStorageFailure(PreparedData(data, preparedSchedule)) {
                isOverLimit(data.schedule)
            } ?: return true
            if (isSpent) {
                UALog.v { "Ledger group spent since prepare, skipping $scheduleID" }
                skipOverLimit(data)
                return true
            }
        }

        if (sharedIds.isEmpty()) {
            return settle(runAttempt(data, preparedSchedule), data)
        }

        // A schedule that cannot hold its groups — an embedded message or a
        // banner — waits for whoever does, then marks itself in flight instead.
        // Both are shown by a host that may never appear, so holding across
        // their own display would stall the groups for as long as nothing shows
        // them. The two halves cover the two directions: waiting here means a
        // reserving sibling mid-display has recorded before this one reads the
        // tally, and the mark means this execution is visible to a reserving
        // sibling that starts while it is still going.
        if (!preparedSchedule.reservesLedgerGroup) {
            // The `finally` is armed before the mark can be taken, not after
            // `withGroup` returns: anything going wrong on the way out would
            // otherwise leave these groups marked for the life of the process.
            //
            // It covers the attempt and stops there. Settling an unready
            // verdict can park on the conditions notifier with no timeout, and
            // a mark held across that stalls every sibling in these groups for
            // as long as the host takes — for an embedded message, possibly
            // never.
            var marked = false
            val attempt = try {
                groupReservations.withGroup(sharedIds) {
                    revalidateAfterWaiting(data, preparedSchedule, sharedIds)
                        // Marked while the groups are still held, so a sibling
                        // that takes one of them next sees this execution even
                        // though its event is not written yet.
                        ?: run {
                            groupReservations.enterInFlight(sharedIds)
                            marked = true
                            null
                        }
                } ?: runAttempt(data, preparedSchedule)
            } finally {
                if (marked) {
                    groupReservations.exitInFlight(sharedIds)
                }
            }

            return settle(attempt, data)
        }

        // Hold every group across the execution. The pre-check above cannot see
        // a sibling that is mid-display, because its event is not written until
        // the display ends — the reservation covers exactly that window. A
        // schedule in several groups has to hold all of them, since a sibling
        // in any one of them would otherwise slip through. The drain
        // dispatches attempts without awaiting them, so suspending here blocks
        // no unrelated schedule directly, though a waiter holding part of its
        // own set can extend the wait to groups outside this one — see
        // LedgerGroupReservations.withGroup.
        val attempt = groupReservations.withGroup(sharedIds) {
            revalidateAfterWaiting(data, preparedSchedule, sharedIds)
                ?: runAttempt(data, preparedSchedule)
        }

        return settle(attempt, data)
    }

    /**
     * Re-establishes what a wait on a ledger group invalidated, or the outcome
     * to settle instead of running.
     *
     * The four checks run in a deliberate order, and each depends on the ones
     * before it:
     *
     * 1. **Validity.** The only call that re-fetches the schedule, so passing it
     *    is what makes [data] trustworthy for everything below. Reading the
     *    limit first would evaluate it against a snapshot whose
     *    `ledger_config.shared_ids` may have changed while this attempt waited,
     *    and a stale over-limit answer would finish the schedule terminally
     *    instead of routing it back through invalidation.
     * 2. **Limit.** A definitive spend, so it decides the schedule's fate.
     *    Ahead of the softer reasons below, which only stand it down, so a
     *    schedule with no budget left is finished rather than parked.
     * 3. **In-flight siblings.** A spend that has not landed yet, so it makes
     *    this attempt wait rather than deciding anything — the mark always
     *    clears once the sibling's attempt resolves, unlike the limit. After
     *    the limit read, which would otherwise be masked by it.
     * 4. **Delay conditions.** Readiness rather than budget, so it comes last,
     *    next to the `checkReady` that follows in `runAttempt`.
     */
    @MainThread
    private suspend fun revalidateAfterWaiting(
        data: AutomationScheduleData,
        preparedSchedule: PreparedSchedule,
        groupIds: List<String>
    ): AttemptOutcome? {
        val scheduleID = data.schedule.identifier

        // `checkReady` covers pause, expiry and display readiness, but not
        // whether the definition still exists — that is `checkStillValid`, which
        // the drain runs microseconds before dispatching. Waiting on the groups
        // makes that gap unbounded, long enough for a remote-data refresh to
        // remove or replace the campaign.
        val prepared = PreparedData(data, preparedSchedule)
        val isValid = handBackOnStorageFailure(prepared) { checkStillValid(prepared) }
            ?: return AttemptOutcome.Settled(handled = true)
        if (!isValid) {
            UALog.v { "No longer valid after waiting on groups $groupIds: $scheduleID" }
            // Invalidated without consulting the limit. The snapshot is stale,
            // and its `shared_ids` may name groups this schedule has since
            // left, so judging the budget on it could finish the schedule
            // against a group it is no longer in. Reprocessing re-prepares
            // against the current definition, which evaluates the right groups.
            return AttemptOutcome.Settled(
                handled = invalidateExecution(data, isOverLimit = false)
            )
        }

        // Whoever held the groups has recorded by now, so the ledger can answer.
        val isSpent = handBackOnStorageFailure(prepared) { isOverLimit(data.schedule) }
            ?: return AttemptOutcome.Settled(handled = true)
        if (isSpent) {
            UALog.v { "Ledger groups $groupIds spent while waiting, skipping $scheduleID" }
            skipOverLimit(data)
            return AttemptOutcome.Settled(handled = true)
        }

        // A sibling that cannot hold a group — an embedded message or banner
        // — can still have an execution in flight, and its event is not written
        // yet, so the read above cannot see it. That pending spend is a reason
        // to wait, but not to decide the limit: unlike the limit, it always
        // clears eventually, since the whole point of marking in flight is that
        // the mark is released once the attempt actually resolves.
        if (groupReservations.inFlight(groupIds) > 0) {
            UALog.v { "Groups $groupIds have an execution in flight, waiting: $scheduleID" }
            return AttemptOutcome.WaitForGroup(groupIds)
        }

        // The drain checked the delay conditions microseconds before dispatching
        // this attempt, but waiting on the groups makes that gap unbounded — long
        // enough for the user to leave the screen or region the delay gates the
        // schedule to. `checkReady` does not cover them: it tests pause,
        // `isActive` and the executor's own readiness.
        if (!delayProcessor.areConditionsMet(data.schedule.delay)) {
            UALog.v { "Delay conditions no longer met after waiting on $groupIds: $scheduleID" }
            return AttemptOutcome.Unready(NotReadyVerdict.WAIT_FOR_CONDITIONS)
        }

        return null
    }

    /**
     * What an attempt left for its caller.
     *
     * Only an unready verdict escapes a ledger-group reservation: handling
     * [Unready.verdict] can wait on the conditions notifier, and every sibling
     * in the group would stall behind it. Everything else an attempt settles is
     * bounded, so it is done in place while the group is still held.
     */
    private sealed class AttemptOutcome {
        /** The attempt is finished with; [handled] is `attemptExecute`'s result. */
        data class Settled(val handled: Boolean) : AttemptOutcome()

        /** Nothing ran, and this verdict still needs applying. */
        data class Unready(val verdict: NotReadyVerdict) : AttemptOutcome()

        /**
         * A sibling that cannot hold one of [groupIds] has an execution in
         * flight. Requeues once it clears, the same way [Unready] requeues —
         * unlike them, retrying here needs no fresh trigger, since the group
         * itself says when to look again.
         */
        data class WaitForGroup(val groupIds: List<String>) : AttemptOutcome()
    }

    /**
     * Why an attempt did not run.
     *
     * Kept separate from [ScheduleReadyResult] so READY cannot reach the
     * handler and force a dead branch, and so a schedule whose definition went
     * stale while it waited can say that rather than borrowing a readiness
     * verdict it never got.
     */
    private enum class NotReadyVerdict {
        /** The definition is gone or no longer current. */
        INVALIDATED,

        /** Conditions are not met; wait for them to change and retry. */
        WAIT_FOR_CONDITIONS,

        /** This attempt is spent without executing. */
        SKIP
    }

    /** The verdict this readiness result implies, or null when it is READY. */
    private fun ScheduleReadyResult.asNotReadyVerdict(): NotReadyVerdict? = when (this) {
        ScheduleReadyResult.READY -> null
        ScheduleReadyResult.INVALIDATE -> NotReadyVerdict.INVALIDATED
        ScheduleReadyResult.NOT_READY -> NotReadyVerdict.WAIT_FOR_CONDITIONS
        ScheduleReadyResult.SKIP -> NotReadyVerdict.SKIP
    }

    private suspend fun settle(outcome: AttemptOutcome, data: AutomationScheduleData): Boolean =
        when (outcome) {
            is AttemptOutcome.Settled -> outcome.handled
            is AttemptOutcome.Unready -> handleNotReady(outcome.verdict, data)

            is AttemptOutcome.WaitForGroup -> {
                // Waited for outside the reservation: nothing here holds the
                // groups' mutexes, so a reserving sibling is free to take them
                // (and this schedule's own turn) while this suspends.
                groupReservations.awaitInFlightClear(outcome.groupIds)
                false
            }
        }

    /**
     * Unwinds a prepared attempt that is no longer valid, sending the schedule
     * back to be reprocessed unless [isOverLimit] finishes it.
     */
    private suspend fun invalidateExecution(
        data: AutomationScheduleData,
        isOverLimit: Boolean
    ): Boolean {
        val scheduleID = data.schedule.identifier
        val updated = retryingStorageFailures("invalidate $scheduleID") {
            updateState(scheduleID) { it.executionInvalidated(clock.now(), isOverLimit) }
        }

        if (updated?.scheduleState == AutomationScheduleState.TRIGGERED) {
            startTaskToProcessTriggeredSchedule(scheduleID)
        } else {
            preparer.cancelled(data.schedule)
        }
        return true
    }

    /** Finishes a schedule whose pooled budget is already spent. */
    private suspend fun skipOverLimit(data: AutomationScheduleData) {
        retryingStorageFailures("skip ${data.schedule.identifier}") {
            updateState(data.schedule.identifier) {
                it.executionSkipped(clock.now(), isOverLimit = true)
            }
        }
        preparer.cancelled(data.schedule)
    }

    /**
     * Checks readiness and, when ready, executes and applies the outcome.
     *
     * Safe to run holding a ledger group: everything it settles is bounded. A
     * non-ready verdict is handed back rather than handled, since handling it
     * is not.
     */
    @MainThread
    private suspend fun runAttempt(
        data: AutomationScheduleData,
        preparedSchedule: PreparedSchedule
    ): AttemptOutcome {
        checkReady(data, preparedSchedule).asNotReadyVerdict()?.let {
            return AttemptOutcome.Unready(it)
        }

        val scheduleID = data.schedule.identifier

        UALog.v { "Executing schedule ${preparedSchedule.info.scheduleId}" }

        val updateStateJob = scope.launch {
            updateState(preparedSchedule.info.scheduleId) { it.executing(clock.now()) }
        }

        val result = executor.execute(preparedSchedule)

        updateStateJob.join()

        UALog.v { "Executing result ${preparedSchedule.info.scheduleId} $result" }

        return when (result) {
            ScheduleExecuteResult.CANCEL -> {
                retryingStorageFailures("delete cancelled $scheduleID") {
                    store.deleteSchedules(listOf(scheduleID))
                    triggerProcessor.cancel(listOf(scheduleID))
                }
                AttemptOutcome.Settled(handled = true)
            }

            ScheduleExecuteResult.FINISHED -> {
                val update = retryingStorageFailures("finish executing $scheduleID") {
                    // The execution ledger event is recorded during `execute`, so the
                    // read here counts it when deciding whether the limit is hit.
                    val isOverLimit = isOverLimit(data.schedule)
                    // `executing` is a no-op once the EXECUTING write landed and covers the case where it failed.
                    updateState(scheduleID) {
                        it.executing(clock.now()).finishedExecuting(clock.now(), isOverLimit)
                    }
                }
                if (update?.scheduleState == AutomationScheduleState.PAUSED) {
                    handleInterval(update.schedule.interval ?: Duration.ZERO, scheduleID)
                }
                AttemptOutcome.Settled(handled = true)
            }

            ScheduleExecuteResult.RETRY -> AttemptOutcome.Settled(handled = false)
        }
    }

    /** Applies the verdict of an attempt that did not run. */
    private suspend fun handleNotReady(
        verdict: NotReadyVerdict,
        data: AutomationScheduleData
    ): Boolean {
        val scheduleID = data.schedule.identifier

        return when (verdict) {
            NotReadyVerdict.INVALIDATED -> {
                val isOverLimit = retryingStorageFailures("read limit of $scheduleID") {
                    isOverLimit(data.schedule)
                }
                invalidateExecution(data, isOverLimit)
            }

            NotReadyVerdict.WAIT_FOR_CONDITIONS -> {
                this.scheduleConditionsChangedNotifier.wait()
                false
            }

            NotReadyVerdict.SKIP -> {
                retryingStorageFailures("skip $scheduleID") {
                    val isOverLimit = isOverLimit(data.schedule)
                    updateState(scheduleID) { it.executionSkipped(clock.now(), isOverLimit) }
                }
                preparer.cancelled(data.schedule)
                true
            }
        }
    }


    private fun checkReady(data: AutomationScheduleData, preparedSchedule: PreparedSchedule): ScheduleReadyResult {
        UALog.v { "Checking if schedule is ready $data" }

        if (isExecutionPaused.value || isPaused.value) {
            UALog.v { "Executor paused, not ready $data" }
            return ScheduleReadyResult.NOT_READY
        }

        if (!data.isActive(clock.now())) {
            UALog.v { "Schedule no longer active, Invalidating $data" }
            return ScheduleReadyResult.INVALIDATE
        }

        val result = executor.isReady(preparedSchedule)
        if (result != ScheduleReadyResult.READY) {
            UALog.v { "Schedule not ready $data" }
        }

        return result
    }

    private fun handleInterval(interval: Duration, scheduleID: String) {
        UALog.v { "handleInterval(interval: $interval, scheduleID: $scheduleID)" }
        scope.launch {
            sleeper.sleep(interval)
            retryingStorageFailures("end interval of $scheduleID") {
                // `idle` applies in any state, so without the check it would undo a stop or a later trigger.
                updateState(scheduleID) {
                    if (it.scheduleState == AutomationScheduleState.PAUSED) it.idle(clock.now()) else it
                }
            }
        }
    }

    private data class PreparedData(
        val schedule: AutomationScheduleData,
        val preparedSchedule: PreparedSchedule
    ) {
        val scheduleId: String = schedule.schedule.identifier
        val priority: Int = schedule.schedule.priority ?: 0
    }
}

/**
 * Whether an execution of this schedule should hold its ledger group for the
 * duration.
 *
 * Embedded messages and banners are excluded: both are placed into a queue for
 * a host to show rather than taking over the screen — `AirshipLayout` groups
 * them together for exactly this reason, since a banner sits unshown for as
 * long as the app goes without a host to show it in, same as an embedded view.
 * Holding the group across either would stall its siblings for as long as
 * nothing shows it, which can be indefinitely.
 */
private val PreparedSchedule.reservesLedgerGroup: Boolean
    get() = when (val data = data) {
        is PreparedScheduleData.Action -> true
        is PreparedScheduleData.InAppMessage ->
            !data.inAppMessage.isEmbedded() && !data.inAppMessage.isBanner()
    }

/** The message a prepared in-app schedule will display. */
private val PreparedScheduleData.InAppMessage.inAppMessage: InAppMessage
    get() = message.message
