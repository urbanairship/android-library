/* Copyright Airship and Contributors */
package com.urbanairship.android.layout.model

import android.content.Context
import android.view.View
import android.view.accessibility.AccessibilityManager
import com.urbanairship.UALog
import com.urbanairship.android.layout.environment.LayoutEvent
import com.urbanairship.android.layout.environment.ModelEnvironment
import com.urbanairship.android.layout.environment.SharedState
import com.urbanairship.android.layout.environment.State
import com.urbanairship.android.layout.environment.ViewEnvironment
import com.urbanairship.android.layout.event.ReportingEvent
import com.urbanairship.android.layout.gestures.PagerGestureEvent
import com.urbanairship.android.layout.gestures.PagerGestureEvent.Hold
import com.urbanairship.android.layout.info.AccessibilityAction
import com.urbanairship.android.layout.info.PagerInfo
import com.urbanairship.android.layout.property.AutomatedAction
import com.urbanairship.android.layout.property.Background
import com.urbanairship.android.layout.property.DisableSwipeSelector
import com.urbanairship.android.layout.property.GestureLocation
import com.urbanairship.android.layout.property.Outcome
import com.urbanairship.android.layout.property.Outcome.PagerJumpNavigation.Page
import com.urbanairship.android.layout.property.Outcome.PagerPlayback.Command
import com.urbanairship.android.layout.property.Outcome.PagerStepNavigation.BoundaryBehavior
import com.urbanairship.android.layout.property.Outcome.PagerStepNavigation.Direction
import com.urbanairship.android.layout.property.PageBranching
import com.urbanairship.android.layout.property.PagerGesture
import com.urbanairship.android.layout.property.earliestNavigationAction
import com.urbanairship.android.layout.property.hasPagerPauseOrResumeAction
import com.urbanairship.android.layout.util.DelicateLayoutApi
import com.urbanairship.android.layout.util.Timer
import com.urbanairship.android.layout.util.pagerGestures
import com.urbanairship.android.layout.util.pagerScrolls
import com.urbanairship.android.layout.view.PagerView
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class PagerModel(
    viewInfo: PagerInfo,
    availablePages: List<Item>,
    private val pagerState: SharedState<State.Pager>,
    environment: ModelEnvironment,
    properties: ModelProperties
) : BaseModel<PagerView, PagerInfo, PagerModel.Listener>(
    viewInfo = viewInfo, environment = environment, properties = properties
) {

    class Item(
        val view: AnyModel,
        val identifier: String,
        val automatedActions: List<AutomatedAction>?,
        val accessibilityActions: List<AccessibilityAction>?,
        val displayOutcomes: List<Outcome>,
        val branching: PageBranching?
    )

    interface Listener : BaseModel.Listener {
        fun onDataUpdated()
        fun scrollTo(position: Int, animate: Boolean)
    }

    private var scheduledJob: Job? = null
    private var isManuallyPaused = false

    /** Stable viewId for the recycler view.  */
    val recyclerViewId = View.generateViewId()

    private var _allPages: List<Item> = emptyList()
    var pages: List<AnyModel> = emptyList()
        private set

    private val pageViewIds = mutableMapOf<Int, Int>()

    private var navigationActionTimer: Timer? = null
    private val automatedActionsTimers: MutableList<Timer> = ArrayList()

    private var accessibilityListener: AccessibilityManager.TouchExplorationStateChangeListener? =
        null

    private val branchControl: PagerBranchControl?
    private val lastDisplayedPageId = MutableStateFlow<String?>(null)

    val isSinglePage: Boolean
        get() = branchControl == null && pages.size < 2

    /**
     * Pager-local outcome processor that directly manipulates pager state
     * instead of broadcasting layout events (which would go through the event
     * bus and back). This keeps pager operations synchronous with the caller.
     */
    private val pagerOutcomeProcessor = object : ThomasOutcomeProcessor(environment, layoutState) {
        override suspend fun handlePagerStep(outcome: Outcome.PagerStepNavigation) {
            branchControl?.requestPathRebuild()
            when (outcome.direction) {
                Direction.NEXT -> when (outcome.boundaryBehavior) {
                    BoundaryBehavior.DISMISS ->
                        handlePagerNext(PagerNextFallback.DISMISS)
                    BoundaryBehavior.WRAP ->
                        handlePagerNext(PagerNextFallback.FIRST)
                    BoundaryBehavior.IGNORE ->
                        handlePagerNext(PagerNextFallback.NONE)
                }
                Direction.PREVIOUS -> handlePagerPrevious()
            }
        }

        override suspend fun handlePagerJump(outcome: Outcome.PagerJumpNavigation) {
            branchControl?.requestPathRebuild()
            when (outcome.page) {
                Page.START -> resolve(PageRequest.FIRST)
                Page.END -> resolve(PageRequest.LAST)
            }
        }

        override fun handlePagerPlayback(outcome: Outcome.PagerPlayback) {
            when (outcome.command) {
                Command.PAUSE -> {
                    isManuallyPaused = true
                    pauseStory()
                }
                Command.RESUME -> {
                    isManuallyPaused = false
                    resumeStory()
                }
                Command.TOGGLE -> handlePagerPauseToggle()
            }
        }
    }

    /** Pager-specific outcome handler that handles dismiss with reporting. */
    private val pagerOutcomeHandler: suspend (HandlerOutcome) -> Unit = { outcome ->
        when (outcome) {
            is HandlerOutcome.Dismiss -> handleDismiss()
            else -> defaultHandler(outcome)
        }
    }

    /**
     * See [videoBackgroundModels].
     *
     * The only host that doesn't pass its own [properties] through: a page id is only meaningful
     * against the pager state it came from, and the state handed over here is *this* pager's,
     * while [properties] carries the id of the page this pager itself sits on when it's nested
     * inside another one. Passing that through would compare an outer page's id against this
     * pager's own page ids, which never match -- leaving the layer permanently "off page", so it
     * never plays and its media-loading hold never applies.
     *
     * `null` is the honest answer for this state: a background declared on the pager isn't inside
     * any of its pages, so it keeps playing across every page turn rather than pausing the
     * instant the pager leaves whichever page it was otherwise scoped to.
     */
    val videoBackgroundModels: Map<Background.MediaBackground.VideoMediaBackground, MediaModel> =
        videoBackgroundModels(
            layers = viewInfo.backgrounds.orEmpty().map { it.background },
            pagerState = pagerState,
            environment = environment,
            properties = ModelProperties(pagerPageId = null),
            holdsStoryOnEveryPage = true
        )

    init {
        @OptIn(DelicateLayoutApi::class)
        val state = pagerState.value
        val branching = state.branching

        if (branching != null) {
            branchControl = PagerBranchControl(
                availablePages = availablePages,
                controllerBranching = branching,
                thomasState = environment.layoutState.thomasState,
                onBranchUpdated = ::onPagesDataUpdated,
                outcomeRunner = { outcomes -> pagerOutcomeProcessor.process(outcomes, handlerOutcome = pagerOutcomeHandler) },
            )
            wireBranchControlFlows(branchControl)
        } else {
            branchControl = null
            onPagesDataUpdated(availablePages, state.completed)
        }

        // Listen for page changes (or the initial page display)
        // when we are not scrolling and run any actions for the current page.
        modelScope.launch {
            pagerState.changes
                .filter {
                    // If current and last are both 0, we're initializing the pager.
                    // Otherwise, we only want to act on changes to the pageIndex.
                    (it.pageIndex == 0 && it.lastPageIndex == 0 || it.pageIndex != it.lastPageIndex)
                            && it.progress == 0
                            && it.isScrolling.not()
                }
                .collect {
                    val currentPage = it.currentPageId?.let { id ->
                        _allPages.firstOrNull { page -> page.identifier == id }
                    } ?: return@collect

                    UALog.v {
                        "ThomasPager pageChangeListener: pageIndex=${it.pageIndex} lastPageIndex=${it.lastPageIndex} " +
                        "currentPageId=${it.currentPageId} previousPageId=${it.previousPageId} " +
                        "lastDisplayedPageId=${lastDisplayedPageId.value} pageIds=${it.pageIds}"
                    }

                    // If the page list was rebuilt by branching, but we're still on the same
                    // logical page, skip page-transition side effects. This prevents clearing
                    // timers, re-running display actions, and corrupting history when only
                    // the page indices shifted.
                    if (lastDisplayedPageId.value != currentPage.identifier) {
                        UALog.v { "ThomasPager pageChangeListener: new page ${currentPage.identifier}, running side effects" }
                        // Clear any automated actions scheduled for the previous page.
                        clearAutomatedActions(it.lastPageIndex)
                        if (it.lastPageIndex > it.pageIndex) {
                            it.previousPageId?.let { pageId -> branchControl?.removeFromHistory(pageId) }
                        }

                        lastDisplayedPageId.update { currentPage.identifier }

                        pagerOutcomeProcessor.process(currentPage.displayOutcomes, handlerOutcome = pagerOutcomeHandler)

                        handleAutomatedActions(currentPage.automatedActions)
                        it.currentPageId?.let { pageId -> branchControl?.addToHistory(pageId) }
                    }

                    val hasPauseOrResumeAction = currentPage.automatedActions?.hasPagerPauseOrResumeAction == true

                    if (it.isTouchExplorationEnabled) {
                        UALog.v { "Page change: pausing story (touch exploration)" }
                        pauseStory()
                    } else if (isManuallyPaused) {
                        UALog.v { "Page change: staying paused (manually paused)" }
                        pauseStory()
                    } else if (it.isMediaPaused) {
                        UALog.v { "Page change: pausing timers (media loading)" }
                        navigationActionTimer?.stop()
                        for (timer in automatedActionsTimers) {
                            timer.stop()
                        }
                    } else if (!hasPauseOrResumeAction) {
                        UALog.v { "Page change: resuming story" }
                        resumeStory()
                    } else {
                        UALog.v { "Page change: deferring to automated pause/resume actions" }
                    }
                }
        }

        // Restart timers when media on the current page finishes loading.
        modelScope.launch {
            pagerState.changes
                .map { it.isMediaPaused }
                .distinctUntilChanged()
                .filter { !it }
                .collect {
                    // Touch exploration pauses the story without going through `isManuallyPaused`,
                    // so checking that alone would auto-advance out from under a screen-reader
                    // user the moment a video happened to finish loading.
                    if (!isManuallyPaused && !pagerState.changes.value.isTouchExplorationEnabled) {
                        UALog.v { "Media ready: restarting timers" }
                        navigationActionTimer?.start()
                        for (timer in automatedActionsTimers) {
                            timer.start()
                        }
                    }
                }
        }

        modelScope.launch { wireSwipeSelector() }

        // Handle pager events from ButtonModel and other sources.
        environment.layoutEvents
            .filterIsInstance<LayoutEvent.Pager>()
            // No enclosing controller is outside the DSL, but such a button drove every pager
            // before events were scoped, and a scene relying on that shouldn't stop working.
            .filter { it.pager == null || it.pager === pagerState }
            .onEach { event ->
                when (event) {
                    is LayoutEvent.Pager.Next -> handlePagerNext(event.fallback)
                    is LayoutEvent.Pager.Previous -> handlePagerPrevious()
                    is LayoutEvent.Pager.Start -> resolve(PageRequest.FIRST)
                    is LayoutEvent.Pager.End -> resolve(PageRequest.LAST)
                    is LayoutEvent.Pager.Pause -> {
                        isManuallyPaused = true
                        pauseStory()
                    }
                    is LayoutEvent.Pager.Resume -> {
                        isManuallyPaused = false
                        resumeStory()
                    }
                    is LayoutEvent.Pager.PauseToggle -> handlePagerPauseToggle()
                }
            }
            .launchIn(modelScope)
    }

    private fun onPagesDataUpdated(updated: List<Item>, completed: Boolean) {
        _allPages = updated
        pages = updated.map { it.view }

        // Update pager state with our page identifiers
        pagerState.update { state ->
            val newPageIds = updated.map { it.identifier }
            val newDurations = updated.map { it.automatedActions?.earliestNavigationAction?.delay }
            val newCompleted = if (state.branching == null) updated.size == 1 else completed

            // When the page list changes due to branching re-evaluation, the current
            // pageIndex may point to a different page. Find the current page's identifier
            // in the new list and adjust the index to stay on the same page.
            val currentId = state.currentPageId
            val adjustedIndex = if (currentId != null) {
                newPageIds.indexOf(currentId).takeIf { it >= 0 }
            } else {
                null
            } ?: state.pageIndex.coerceIn(0, newPageIds.lastIndex.coerceAtLeast(0))

            // Keep lastPageIndex in sync so a pure re-index doesn't look like
            // a page transition to downstream listeners.
            val adjustedLastIndex = if (adjustedIndex != state.pageIndex) {
                adjustedIndex
            } else {
                state.lastPageIndex
            }

            UALog.v {
                "ThomasPager onPagesDataUpdated: oldPageIds=${state.pageIds} newPageIds=$newPageIds " +
                "pageIndex ${state.pageIndex} → $adjustedIndex lastPageIndex ${state.lastPageIndex} → $adjustedLastIndex " +
                "currentId=$currentId"
            }

            state.copy(
                pageIndex = adjustedIndex,
                lastPageIndex = adjustedLastIndex,
                pageIds = newPageIds,
                durations = newDurations,
                completed = newCompleted,
            )
        }

        viewScope.launch {
            listener?.onDataUpdated()
        }
    }

    private fun wireBranchControlFlows(control: PagerBranchControl) {
        modelScope.launch {
            control.isComplete.collect { complete ->
                pagerState.update { it.copy(completed = complete) }
            }
        }
    }

    private suspend fun wireSwipeSelector() {
        val selectors = viewInfo.disableSwipeWhen ?: return

        environment.layoutState.thomasState.collect { state ->
            val matched = selectors.firstOrNull { it.predicate?.apply(state) ?: true }
            when(matched?.direction) {
                DisableSwipeSelector.Direction.HORIZONTAL -> pagerState.update { it.copy(isScrollDisabled = true) }
                null -> {
                    if (pagerState.changes.value.isScrollDisabled) {
                        pagerState.update { it.copy(isScrollDisabled = false) }
                    }
                }
            }
        }
    }

    private fun resolve(request: PageRequest): Boolean {
        scheduledJob?.cancel()

        var ensurePageId: String? = null

        pagerState.update {
            val copy = it.copyWithPageRequest(request)
            UALog.v { "ThomasPager resolve($request): pageIndex ${it.pageIndex} → ${copy.pageIndex} (pageIds=${it.pageIds})" }

            if (copy.pageIndex != it.pageIndex) {
                branchControl?.onPageRequest(request)

                if (request == PageRequest.NEXT) {
                    ensurePageId = copy.currentPageId
                }
            }

            copy
        }

        // Add the target page to history after the state update so that
        // the updateState triggered by the pagerState change uses the old
        // history and won't reorder pages mid-scroll.
        ensurePageId?.let { branchControl?.ensureInHistory(it) }

        return true
    }

    override fun onCreateView(
        context: Context,
        viewEnvironment: ViewEnvironment,
        itemProperties: ItemProperties?
    ) = PagerView(context, this, viewEnvironment).apply {
        id = viewId
    }

    override fun onViewAttached(view: PagerView) {
        // Collect page index changes from state and tell the view to scroll to the current page.
        // Only a page change already pending at attach (restored state) skips the animation.
        viewScope.launch {
            var isRestoringPage = pagerState.changes.value.let { it.pageIndex != it.lastPageIndex }
            pagerState.changes
                .map { it.pageIndex to it.lastPageIndex }
                .filter { (pageIndex, lastPageIndex) -> pageIndex != lastPageIndex }
                .distinctUntilChanged()
                .collect { (pageIndex, _) ->
                    val animate = !isRestoringPage
                    isRestoringPage = false
                    withContext(Dispatchers.Main) {
                        listener?.scrollTo(pageIndex, animate)
                    }
                }
        }

        // Collect pager scrolls, update pager state, and report
        // the page swipe if it was triggered by the user.
        viewScope.launch {
            view.pagerScrolls().collect { (position, isInternalScroll) ->
                val current = pagerState.changes.value.pageIndex
                UALog.v { "ThomasPager pagerScroll: position=$position current=$current isInternalScroll=$isInternalScroll" }
                val request = makePageRequest(position)
                if (request != null) {
                    if (!resolve(request)) {
                        return@collect
                    }

                    if (!isInternalScroll) {
                        reportPageSwipe(pagerState.changes.value)
                    }
                }
            }
        }

        // Mirror the RecyclerView's actual scroll state into pagerState.
        viewScope.launch {
            view.isScrolling.collect { isScrolling ->
                pagerState.update { it.copyWithScrolling(isScrolling) }
            }
        }

        // If we have gestures defined, collect events from the view and handle them.
        if (viewInfo.gestures != null) {
            viewScope.launch {
                view.pagerGestures().collect {
                    handleGesture(it)
                }
            }
        } else {
            UALog.v { "No gestures defined." }
        }

        // Set up accessibility actions and manage touch exploration state
        val accessibilityManager =
            view.context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
        accessibilityManager?.let { am ->
            accessibilityListener =
                AccessibilityManager.TouchExplorationStateChangeListener { enabled ->
                    updateTouchExplorationState(enabled)
                }.also {
                    am.addTouchExplorationStateChangeListener(it)
                }
            updateTouchExplorationState(am.isTouchExplorationEnabled)
        }

        viewScope.launch {
            pagerState.changes
                .map { it.pageIds }
                .distinctUntilChanged()
                .collect {
                    val actionsByPage = _allPages.associate { it.view to it.accessibilityActions.orEmpty() }
                    view.setPageAccessibilityActions(actionsByPage) { action ->
                        handleAccessibilityAction(action)
                    }
                }
        }
    }

    override fun onViewDetached(view: PagerView) {
        clearAutomatedActions()

        val accessibilityManager =
            view.context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
        accessibilityManager?.let { am ->
            accessibilityListener?.let {
                am.removeTouchExplorationStateChangeListener(it)
            }
        }
    }

    /** Returns a stable viewId for the pager item view at the given adapter `position`.  */
    fun getPageViewId(position: Int): Int = pageViewIds.getOrPut(position) { View.generateViewId() }

    private fun makePageRequest(toPosition: Int): PageRequest? {
        val current = pagerState.changes.value.pageIndex

        return if (toPosition > current) {
            PageRequest.NEXT
        } else if (toPosition < current) {
            PageRequest.BACK
        } else {
            null
        }
    }

    private fun reportPageSwipe(pagerState: State.Pager) {
        val currentPage = pagerState.currentPageId ?: return
        val previousPage = pagerState.previousPageId ?: return

        val pagerContext = pagerState.reportingContext(emptyList())
        val event = ReportingEvent.PageSwipe(
            data = ReportingEvent.PageSwipeData(
                identifier = pagerContext.identifier,
                fromPageIndex = pagerState.lastPageIndex,
                fromPageIdentifier = previousPage,
                toPageIndex = pagerState.pageIndex,
                toPageIdentifier = currentPage
            ),
            context = layoutState.reportingContext(pagerContext = pagerContext)
        )

        report(event)
    }

    private fun reportGesture(gesture: PagerGesture, pagerState: State.Pager) {
        val pagerContext = pagerState.reportingContext(emptyList())

        val event = ReportingEvent.Gesture(
            data = ReportingEvent.GestureData(
                identifier = gesture.identifier,
                reportingMetadata = gesture.reportingMetadata
            ),
            context = layoutState.reportingContext(pagerContext = pagerContext)
        )

        report(event)
    }

    private fun reportAutomatedAction(action: AutomatedAction, pagerState: State.Pager) {
        val pagerContext = pagerState.reportingContext(emptyList())
        val event = ReportingEvent.PageAction(
            data = ReportingEvent.PageActionData(
                identifier = action.identifier,
                metadata = action.reportingMetadata
            ),
            context = layoutState.reportingContext(pagerContext = pagerContext)
        )

        report(event)
    }

    private fun handleAccessibilityAction(action: AccessibilityAction) {
        // Pages keep their actions while off screen, where one can still be run from a stale focus.
        val currentPageId = pagerState.changes.value.currentPageId
        val currentPage = _allPages.firstOrNull { it.identifier == currentPageId }
        if (currentPage?.accessibilityActions?.any { it === action } != true) return

        modelScope.launch {
            pagerOutcomeProcessor.process(action.outcomes, handlerOutcome = pagerOutcomeHandler)
        }
    }

    // Run any automated for the current page.
    private fun handleAutomatedActions(automatedActions: List<AutomatedAction>?) {
        automatedActions?.let { actions ->
            // The delay of the earliest navigation action determines the duration of
            // the page display and can be used to determine the progress value for the
            // currently displayed page.
            actions.earliestNavigationAction?.let { action ->
                navigationActionTimer = object : Timer(action.delay) {
                    override fun onFinish() {
                        // Clean up the progress timer and this navigation action timer.
                        scheduledJob?.cancel()
                        automatedActionsTimers.remove(this)

                        modelScope.launch {
                            pagerOutcomeProcessor.process(action.outcomes, handlerOutcome = pagerOutcomeHandler)
                            reportAutomatedAction(action, pagerState.changes.value)
                        }
                    }
                }.apply {
                    start()
                    scheduledJob = modelScope.launch {
                        while (isActive) {
                            pagerState.update { state ->
                                state.copy(progress = getProgress())
                            }
                            delay(100.milliseconds)
                        }
                    }
                }
            }

            // Run the other automated actions
            actions.filter { it != actions.earliestNavigationAction }.forEach { action ->
                if (action.delay == Duration.ZERO) {
                    modelScope.launch {
                        pagerOutcomeProcessor.process(action.outcomes, handlerOutcome = pagerOutcomeHandler)
                        reportAutomatedAction(action, pagerState.changes.value)
                    }
                } else {
                    // otherwise schedule the action
                    scheduleAutomatedAction(action)
                }
            }
        }
    }

    private fun scheduleAutomatedAction(action: AutomatedAction) {
        val timer = object : Timer(action.delay) {
            override fun onFinish() {
                automatedActionsTimers.remove(this)

                modelScope.launch {
                    pagerOutcomeProcessor.process(action.outcomes, handlerOutcome = pagerOutcomeHandler)
                    reportAutomatedAction(action, pagerState.changes.value)
                }
            }
        }
        automatedActionsTimers.add(timer)
        timer.start()
    }

    private suspend fun handleGesture(event: PagerGestureEvent) {
        UALog.v { "handleGesture: $event" }

        val triggeredGestures: List<Pair<PagerGesture, List<Outcome>?>> = when (event) {
            is PagerGestureEvent.Tap -> viewInfo.gestures.orEmpty()
                .filterIsInstance<PagerGesture.Tap>()
                .filter { it.location == event.location }
                .map { it to it.outcomes }

            is PagerGestureEvent.Swipe -> viewInfo.gestures.orEmpty()
                .filterIsInstance<PagerGesture.Swipe>().filter { it.direction == event.direction }
                .map { it to it.outcomes }

            is Hold -> viewInfo.gestures.orEmpty().filterIsInstance<PagerGesture.Hold>().map {
                it to when (event.action) {
                    Hold.Action.PRESS -> it.pressOutcomes
                    Hold.Action.RELEASE -> it.releaseOutcomes
                }
            }
        }

        triggeredGestures.forEach { (gesture, outcomes) ->
            pagerOutcomeProcessor.process(outcomes, handlerOutcome = pagerOutcomeHandler)
            reportGesture(gesture, pagerState.changes.value)
        }
    }

    /**
     * Whether Left/Right can do anything on this pager right now, as handled by [onDirectionalKey].
     * When they can't, a page with nothing focusable has nothing for a D-pad or keyboard to do
     * either.
     */
    val handlesDirectionalKeys: Boolean
        get() = viewInfo.gestures.orEmpty().filterIsInstance<PagerGesture.Tap>().any {
            it.location in KEY_TAP_LOCATIONS
        } || !(isSinglePage || viewInfo.isSwipeDisabled || pagerState.changes.value.isScrollDisabled)

    /**
     * Handles a Left/Right key press that couldn't move focus within the current page.
     *
     * Behaves like a tap on that edge if the pager has tap gestures there, otherwise like a swipe
     * if one is possible, otherwise like a tap anywhere, so a key never does anything a touch
     * couldn't. A tap-anywhere gesture comes after the swipe so that Left still goes back on a
     * pager whose only gesture is `tap: any → next`.
     *
     * @return `true` if the key was handled.
     */
    fun onDirectionalKey(isRight: Boolean, isRtl: Boolean): Boolean {
        val edge = if (isRight) {
            listOf(GestureLocation.RIGHT, if (isRtl) GestureLocation.START else GestureLocation.END)
        } else {
            listOf(GestureLocation.LEFT, if (isRtl) GestureLocation.END else GestureLocation.START)
        }

        return runTaps(edge) || swipe(isForward = isRight != isRtl) || runTaps(listOf(GestureLocation.ANY))
    }

    private fun runTaps(locations: List<GestureLocation>): Boolean {
        val taps = viewInfo.gestures.orEmpty()
            .filterIsInstance<PagerGesture.Tap>()
            .filter { it.location in locations }
        if (taps.isEmpty()) return false

        modelScope.launch {
            taps.forEach {
                pagerOutcomeProcessor.process(it.outcomes, handlerOutcome = pagerOutcomeHandler)
                reportGesture(it, pagerState.changes.value)
            }
        }
        return true
    }

    private fun swipe(isForward: Boolean): Boolean {
        if (isSinglePage || viewInfo.isSwipeDisabled) return false

        val state = pagerState.changes.value
        if (isForward && !state.hasNext || !isForward && !state.hasPrevious) return false

        resolve(if (isForward) PageRequest.NEXT else PageRequest.BACK)
        reportPageSwipe(pagerState.changes.value)
        return true
    }

    private fun handlePagerNext(fallback: PagerNextFallback) {
        branchControl?.requestPathRebuild()
        @OptIn(DelicateLayoutApi::class)
        if (pagerState.value.hasNext) {
            resolve(PageRequest.NEXT)
        } else {
            when (fallback) {
                PagerNextFallback.NONE -> {}
                PagerNextFallback.DISMISS -> handleDismiss()
                PagerNextFallback.FIRST -> resolve(PageRequest.FIRST)
            }
        }
    }

    private fun handlePagerPrevious() {
        @OptIn(DelicateLayoutApi::class)
        if (pagerState.value.hasPrevious) {
            resolve(PageRequest.BACK)
        }
    }

    @OptIn(DelicateLayoutApi::class)
    private fun handlePagerPauseToggle() {
        if (pagerState.value.isManuallyPaused) {
            isManuallyPaused = false
            resumeStory()
        } else {
            isManuallyPaused = true
            pauseStory()
        }
    }

    private fun handleDismiss() {
        clearAutomatedActions()

        report(
            event = ReportingEvent.Dismiss(
                data = ReportingEvent.DismissData.UserDismissed,
                displayTime = environment.displayTimer.time,
                context = layoutState.reportingContext()
            )
        )

        broadcast(LayoutEvent.Finish())
    }

    private fun pauseStory() {
        UALog.v { "Pausing story" }

        navigationActionTimer?.stop()
        for (timer in automatedActionsTimers) {
            timer.stop()
        }
        pagerState.update {
            it.copyWithStoryManuallyPaused(true)
        }
    }

    private fun resumeStory() {
        pagerState.update {
            it.copyWithStoryManuallyPaused(false)
        }

        // A video the page is still waiting on holds the story on its own, and that hold outlives
        // whatever this resume was about: starting the timers here anyway lets any resume -- the
        // accessibility state settling as the layout displays, a `pager_resume` action -- cancel
        // a wait it knows nothing about. The media-ready collector starts them instead, once
        // there is nothing left to wait for.
        if (pagerState.changes.value.isMediaPaused) {
            UALog.v { "Resuming story: deferred, media still loading" }
            return
        }

        UALog.v { "Resuming story" }

        navigationActionTimer?.start()
        for (timer in automatedActionsTimers) {
            timer.start()
        }
    }

    private fun clearAutomatedActions(pageIndex: Int? = null) {
        navigationActionTimer?.stop()
        scheduledJob?.cancel()

        for (timer in automatedActionsTimers) {
            timer.stop()
        }

        if (automatedActionsTimers.isNotEmpty()) {
            UALog.v {
                if (pageIndex != null) {
                    "Cleared all automated actions! For page: '$pageIndex'"
                } else {
                    @OptIn(DelicateLayoutApi::class)
                    "Cleared all automated actions! For pager: '${pagerState.value.identifier}'"
                }
            }
        }

        automatedActionsTimers.clear()
    }

    private fun updateTouchExplorationState(enabled: Boolean) {
        pagerState.update {
            it.copyWithTouchExplorationState(enabled)
        }
        if (enabled) {
            pauseStory()
        } else if (!isManuallyPaused) {
            resumeStory()
        }
    }
}

internal enum class PagerNextFallback {
    NONE,
    DISMISS,
    FIRST
}

private val KEY_TAP_LOCATIONS = setOf(
    GestureLocation.LEFT, GestureLocation.RIGHT, GestureLocation.START, GestureLocation.END,
    GestureLocation.ANY
)

internal enum class PageRequest {
    NEXT,
    BACK,
    FIRST,
    LAST
}
