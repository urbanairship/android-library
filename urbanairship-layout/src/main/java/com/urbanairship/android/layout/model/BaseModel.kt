/* Copyright Airship and Contributors */
package com.urbanairship.android.layout.model

import com.urbanairship.android.layout.view.EnvironmentConditionsSensitive
import com.urbanairship.json.JsonMap
import android.content.Context
import android.view.View.OnAttachStateChangeListener
import androidx.annotation.VisibleForTesting
import com.urbanairship.Provider
import com.urbanairship.Airship
import com.urbanairship.Platform
import com.urbanairship.UALog
import com.urbanairship.android.layout.environment.LayoutEvent
import com.urbanairship.android.layout.environment.EnvironmentFrame
import com.urbanairship.android.layout.environment.ModelEnvironment
import com.urbanairship.android.layout.property.EnvironmentConditionsContext
import com.urbanairship.android.layout.property.NamedColors
import com.urbanairship.android.layout.property.NamedColorsContext
import com.urbanairship.android.layout.environment.State
import com.urbanairship.android.layout.environment.ThomasForm
import com.urbanairship.android.layout.environment.ThomasFormStatus
import com.urbanairship.android.layout.environment.ThomasState
import com.urbanairship.android.layout.environment.ViewEnvironment
import com.urbanairship.android.layout.event.ReportingEvent
import com.urbanairship.android.layout.info.Accessible
import com.urbanairship.android.layout.info.FormValidationMode
import com.urbanairship.android.layout.info.Identifiable
import com.urbanairship.android.layout.info.RecentlyIdentifiable
import com.urbanairship.android.layout.info.ThomasChannelRegistration
import com.urbanairship.android.layout.info.Validatable
import com.urbanairship.android.layout.info.View
import com.urbanairship.android.layout.property.AttributeValue
import com.urbanairship.android.layout.property.Direction
import com.urbanairship.android.layout.property.EnableBehaviorType
import com.urbanairship.android.layout.property.EventHandler
import com.urbanairship.android.layout.property.StateAction
import com.urbanairship.android.layout.property.hasTapHandler
import com.urbanairship.android.layout.reporting.AttributeName
import com.urbanairship.android.layout.reporting.LayoutData
import com.urbanairship.android.layout.reporting.ThomasFormFieldStatus
import com.urbanairship.android.layout.util.debouncedClicks
import com.urbanairship.android.layout.util.resolveContentDescription
import com.urbanairship.android.layout.widget.BoxShadowPainter
import com.urbanairship.android.layout.widget.CheckableView
import com.urbanairship.android.layout.widget.TappableView
import com.urbanairship.json.JsonSerializable
import com.urbanairship.json.JsonValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds
import android.view.View as AndroidView

internal typealias AnyModel = BaseModel<*, *, *>

internal data class ModelProperties(
    val pagerPageId: String?
)

internal abstract class BaseModel<T : AndroidView, I : View, L : BaseModel.Listener>(
    val viewInfo: I,
    protected val environment: ModelEnvironment,
    protected val properties: ModelProperties,
    private val platformProvider: Provider<Platform> = Provider { Airship.platform }
) {

    internal interface Listener {

        fun onStateUpdated(state: ThomasState) { }
        fun setBackground(old: Background?, new: Background)
        fun setVisibility(visible: Boolean)
        fun setEnabled(enabled: Boolean)
    }

    internal open var listener: L? = null

    open val viewId: Int = with(environment.viewIdResolver) {
        when (viewInfo) {
            is RecentlyIdentifiable -> viewId(viewInfo.identifier, viewInfo.type)
            is Identifiable -> viewId(viewInfo.identifier, viewInfo.type)
            else -> viewId()
        }
    }

    private var background: Background? = null

    internal open var isShrinkable: Boolean = false

    /**
     * Whether anything in this subtree gives [direction] a length that isn't a share of something
     * above it.
     *
     * A percentage is a share of its parent, so it can only be resolved once the parent has a length
     * to take a share of — it never supplies one. An auto-sized parent takes its length from its
     * children, so children that all decline to supply one leave it nothing to work from, and the
     * only self-consistent size it has is zero.
     *
     * Defaults to `true`: a view that draws its own content establishes a length, and so does
     * anything we don't recognise. Collapsing a view that did have content of its own hides it
     * outright, where declining to collapse one that didn't leaves the size to be resolved as it was
     * before, so uncertainty belongs on the side of drawing something.
     */
    internal open fun establishesLength(direction: Direction): Boolean = true

    /** See [ModelEnvironment.publishEnvironment]; called on the root model by the root view. */
    fun publishEnvironment(rootView: AndroidView, frame: EnvironmentFrame?, immediate: Boolean = false) {
        environment.publishEnvironment(rootView, frame, immediate)
    }

    /** See [ModelEnvironment.environmentConditionValues]; read by the root view. */
    val environmentConditionValues: JsonMap get() = environment.environmentConditionValues

    /** See [ModelEnvironment.environmentConditionChanges]; watched by the root view. */
    val environmentConditionChanges: Flow<JsonMap> get() = environment.environmentConditionChanges

    /** See [ModelEnvironment.selectsOnEnvironmentConditions]. */
    val selectsOnEnvironmentConditions: Boolean get() = environment.selectsOnEnvironmentConditions

    /** See [ModelEnvironment.namedColors]; read by the root view. */
    val namedColors: NamedColors get() = environment.namedColors

    /** See [ModelEnvironment.seedEnvironment]; called on the root model by the root view. */
    fun seedEnvironment(rootView: AndroidView) {
        environment.seedEnvironment(rootView)
    }

    fun createView(
        context: Context,
        viewEnvironment: ViewEnvironment,
        itemProperties: ItemProperties?
    ): T {
        background = null

        // Every view below the root shares this, so a selector resolved from any view's context
        // can match the layout's environment conditions.
        val conditionsContext = NamedColorsContext.wrap(
            EnvironmentConditionsContext.wrap(context) { environment.environmentConditionValues },
            environment.namedColors
        )
        val view = onCreateView(conditionsContext, viewEnvironment, itemProperties)
        onViewCreated(view)

        updateBackground(view)

        view.addOnAttachStateChangeListener(object : OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: AndroidView) {
                setupViewListeners(view)
                onViewAttached(view)
            }

            override fun onViewDetachedFromWindow(v: AndroidView) {
                onViewDetached(view)

                // Stop child jobs for the view scope, but leave the scope itself running so that
                // we can handle re-attaches.
                viewJob.cancelChildren()
            }
        })

        if (viewInfo.enableBehaviors?.isNotEmpty() == true) {
            modelScope.launch {
                combine(
                    layoutState.pager?.changes ?: flowOf(null),
                    layoutState.thomasForm?.formUpdates ?: flowOf(null),
                ) { pager, form ->
                    mapEnableBehavior(pager = pager, form = form)
                }.collect {
                    listener?.setEnabled(it)
                }
            }
        }

        if (viewInfo.stateTriggers != null) {
            setupStateListeners()
        }

        return view
    }

    /**
     * Helper for form input models that allows them to listen for when they are displayed
     * in the current Pager page.
     *
     * If this model is not in a Pager, the block will always be called with `isDisplayed = true`.
     *
     * This method is a no-op for models that are not form inputs or form input controllers.
     */
    protected fun onFormInputDisplayed(block: suspend (isDisplayed: Boolean) -> Unit) {
        if (!viewInfo.type.isFormInput) return

        modelScope.launch {
            var isDisplayed = false

            layoutState.pager?.changes?.collect { state ->
                val currentPageId = state.pageIds[state.pageIndex]
                val wasDisplayed = isDisplayed
                isDisplayed = currentPageId == properties.pagerPageId
                if (wasDisplayed != isDisplayed) {
                    block(isDisplayed)
                }
                // If we don't have pager state, the model is always considered to be "displayed".
            } ?: block(true)
        }
    }

    private fun setupViewListeners(view: T) {
        // Apply tap handler for any models that don't implement their own click handling.
        if (viewInfo.eventHandlers.hasTapHandler() && view !is TappableView && view !is CheckableView<*>) {
            viewScope.launch {
                view.debouncedClicks().collect { handleViewEvent(EventHandler.Type.TAP) }
            }
        }

        viewScope.launch {
            layoutState.thomasState.collect {
                val conditionsChanged = takeEnvironmentConditions(it)
                // Before the background, which a view's own base layer sits under.
                if (conditionsChanged) (view as? EnvironmentConditionsSensitive)?.onEnvironmentConditionsChanged()
                updateBackground(view, it, force = conditionsChanged)
                val wasVisible = view.visibility
                updateVisibility(it)
                if (view.visibility != wasVisible) BoxShadowPainter.invalidateHost(view)
                listener?.onStateUpdated(it)
            }
        }
    }

    private fun setupStateListeners() {
        val triggers = viewInfo.stateTriggers ?: return
        if (triggers.isEmpty()) { return }

        modelScope.launch {
            val triggered = mutableSetOf<String>()
            layoutState.thomasState.collect { state ->
                triggers.forEach { trigger ->
                    if (triggered.contains(trigger.id) && trigger.resetWhenStateMatches?.apply(state) == true) {
                        triggered.remove(trigger.id)
                    }

                    if (!triggered.contains(trigger.id) && trigger.triggerWhenStateMatches.apply(state)) {
                        triggered.add(trigger.id)
                        outcomeProcessor.process(trigger.onTrigger.outcomes, handlerOutcome = defaultHandler)
                    }
                }
            }
        }
    }

    protected abstract fun onCreateView(
        context: Context, viewEnvironment: ViewEnvironment, itemProperties: ItemProperties?
    ): T

    open fun contentDescription(context: Context): String? {
        if (viewInfo is Accessible) {
            return context.resolveContentDescription(
                viewInfo.contentDescription, viewInfo.localizedContentDescription
            )
        }

        return null
    }

    protected open fun onViewCreated(view: T) = Unit

    @VisibleForTesting(otherwise = VisibleForTesting.PROTECTED)
    internal open fun onViewAttached(view: T) = Unit

    @VisibleForTesting(otherwise = VisibleForTesting.PROTECTED)
    internal open fun onViewDetached(view: T) = Unit

    protected val modelScope = environment.modelScope

    private val viewJob = SupervisorJob()
    internal val viewScope = CoroutineScope(Dispatchers.Main.immediate + viewJob)

    protected val layoutState = environment.layoutState

    protected open val outcomeProcessor: ThomasOutcomeProcessor =
        ThomasOutcomeProcessor(environment, layoutState)

    /**
     * Default handling callback for outcomes the processor cannot handle directly.
     * Subclasses can provide their own callback to customize dismiss/action behavior.
     */
    protected open val defaultHandler: suspend (HandlerOutcome) -> Unit = { outcome ->
        when (outcome) {
            is HandlerOutcome.Dismiss ->
                environment.eventHandler.broadcast(LayoutEvent.Finish(cancel = outcome.cancel))
            is HandlerOutcome.RunActions ->
                runActions(outcome.actions, layoutState.reportingContext())
            // Only ButtonModel submits forms; a layout must never crash the host app.
            is HandlerOutcome.FormAction ->
                UALog.d { "Ignoring form ${outcome.command} outcome on a model that cannot submit a form" }
            is HandlerOutcome.AsyncViewReload ->
                environment.eventHandler.broadcast(LayoutEvent.AsyncViewReload(outcome.identifier))
        }
    }

    protected fun report(event: ReportingEvent) =
        environment.reporter.report(event)

    protected suspend fun runActions(
        actions: Map<String, JsonValue>?,
        state: LayoutData = layoutState.reportingContext()
    ) {
        val platform = platformProvider.get().stringValue
        val mergedActions = actions.orEmpty().toMutableMap()

        mergedActions.remove(KEY_PLATFORM_OVERRIDE)?.map
            ?.get(platform)?.map
            ?.let { overrides ->
                overrides.forEach { mergedActions[it.key] = it.value }
            }

        // Wait for the actions to complete before returning, so that callers (e.g. button
        // dismiss) don't tear down the layout before an action (such as a deep link) has run.
        // Bounded by a timeout, so a pathological action can't pin the layout open: on timeout we
        // stop waiting, and the action keeps running on its own scope (pre-fix behavior).
        val completed = withTimeoutOrNull(ACTION_RUN_TIMEOUT) {
            environment.actionsRunner.run(mergedActions, state)
        }
        if (completed == null) {
            UALog.w { "Actions did not finish within $ACTION_RUN_TIMEOUT; continuing teardown. Actions: ${mergedActions.keys}" }
        }
    }

    protected fun broadcast(event: LayoutEvent): Job = modelScope.launch {
        environment.eventHandler.broadcast(event)
    }

    protected fun registerChannels(channels: List<ThomasChannelRegistration>) =
        environment.channelRegistrar.register(channels)

    protected fun updateAttributes(attributes: Map<AttributeName, AttributeValue>) =
        environment.attributeHandler.update(attributes)

    /** The environment conditions this model's view last resolved its selectors with. */
    private var appliedConditions: JsonMap? = null

    /**
     * Records [state]'s environment conditions and returns whether they differ from those the view
     * resolved with, in a layout whose color or media selectors name them.
     */
    private fun takeEnvironmentConditions(state: ThomasState): Boolean {
        val conditions = state.capabilities.environment?.conditions ?: JsonMap.EMPTY_MAP
        val changed = environment.selectsOnEnvironmentConditions &&
            appliedConditions != null && conditions != appliedConditions
        appliedConditions = conditions
        return changed
    }

    /**
     * Resolves the background, border and shadow for [state], and hands them to [view] when they
     * differ from those it has, or when [force] says a color it resolved may now resolve differently.
     */
    private fun updateBackground(view: AndroidView, state: ThomasState? = null, force: Boolean = false) {
        val background = if (state != null) {
            Background(
                color = state.resolveOptional(
                    overrides = viewInfo.commonViewOverrides?.backgroundColor,
                    default = viewInfo.backgroundColor
                ), border = state.resolveOptional(
                    overrides = viewInfo.commonViewOverrides?.border,
                    default = viewInfo.border
                ), shadow = state.resolveOptional(
                    overrides = viewInfo.commonViewOverrides?.shadow,
                    default = viewInfo.shadow
                )?.boxShadow
            )
        } else {
            Background(
                color = viewInfo.backgroundColor,
                border = viewInfo.border,
                shadow = viewInfo.shadow?.boxShadow
            )
        }

        if (force || background != this.background) {
            val old = this.background
            listener?.setBackground(old, background)
            if (background.shadow != null || old?.shadow != null) {
                BoxShadowPainter.apply(view, background.shadow, background.border)
            }
            this.background = background
        }
    }

    private fun updateVisibility(state: JsonSerializable) {
        val visibility = viewInfo.visibility ?: return

        val matcher = visibility.invertWhenStateMatcher
        val match = matcher.apply(state)

        val isVisible = if (match) {
            !visibility.default
        } else {
            visibility.default
        }

        listener?.setVisibility(isVisible)
    }

    protected fun mapEnableBehavior(form: State.Form?, pager: State.Pager?): Boolean {
        val behaviors = viewInfo.enableBehaviors ?: return true
        return behaviors.map {
            when(it) {
                EnableBehaviorType.FORM_VALIDATION -> {
                    if (form == null) {
                        false
                    } else {
                        when(form.validationMode) {
                            FormValidationMode.ON_DEMAND -> {
                                when(form.status) {
                                    ThomasFormStatus.ERROR,
                                    ThomasFormStatus.VALID,
                                    ThomasFormStatus.PENDING_VALIDATION -> true
                                    ThomasFormStatus.VALIDATING,
                                    ThomasFormStatus.INVALID,
                                    ThomasFormStatus.SUBMITTED -> false
                                }
                            }
                            FormValidationMode.IMMEDIATE -> {
                                when(form.status) {
                                    ThomasFormStatus.ERROR,
                                    ThomasFormStatus.VALID -> true
                                    ThomasFormStatus.PENDING_VALIDATION,
                                    ThomasFormStatus.VALIDATING,
                                    ThomasFormStatus.INVALID,
                                    ThomasFormStatus.SUBMITTED -> false
                                }
                            }
                        }
                    }
                }
                EnableBehaviorType.FORM_SUBMISSION -> {
                    if (form == null) {
                        false
                    } else {
                        !form.status.isSubmitted
                    }
                }
                EnableBehaviorType.PAGER_NEXT -> {
                    if (pager?.isScrollDisabled == true) {
                        false
                    } else {
                        pager?.hasNext ?: false
                    }
                }
                EnableBehaviorType.PAGER_PREVIOUS -> {
                    if (pager?.isScrollDisabled == true) {
                        false
                    } else {
                        pager?.hasPrevious ?: false
                    }
                }
            }
        }.all { it }
    }

    fun handleViewEvent(type: EventHandler.Type, value: Any? = null) {
        modelScope.launch {
            for (handler in viewInfo.eventHandlers.orEmpty()) {
                if (handler.type == type) {
                    outcomeProcessor.process(handler.outcomes, formValue = value, handlerOutcome = defaultHandler)
                }
            }
        }
    }

    fun runStateActions(
        actions: List<StateAction>?,
        formValue: Any? = null
    ) = layoutState.processStateActions(actions, formValue)

    protected fun<T> wireValidationActions(
        identifier: String,
        thomasForm: ThomasForm,
        initialValue: T?,
        valueUpdates: Flow<T>,
        validatable: Validatable
    ) {
        val isInitialValue = MutableStateFlow(true)
        val lastSelected = MutableStateFlow(initialValue)

        modelScope.launch {
            combine(thomasForm.status, valueUpdates) { formState, newValue ->
                val didEdit = if (lastSelected.value != newValue) {
                    lastSelected.update { newValue }
                    isInitialValue.update { false }
                    true
                } else {
                    false
                }

                when (formState) {
                    ThomasFormStatus.VALID, ThomasFormStatus.INVALID, ThomasFormStatus.ERROR -> {
                        when (thomasForm.lastProcessedStatus(identifier)) {
                            is ThomasFormFieldStatus.Invalid<*> -> {
                                if (thomasForm.validationMode == FormValidationMode.ON_DEMAND || !isInitialValue.value) {
                                    ValidationAction.ERROR
                                } else {
                                    null
                                }
                            }
                            is ThomasFormFieldStatus.Valid<*> -> ValidationAction.VALID
                            is ThomasFormFieldStatus.Pending -> ValidationAction.EDIT
                            else -> null
                        }
                    }
                    else -> if (didEdit) {
                        ValidationAction.EDIT
                    } else {
                        null
                    }
                }
            }
                .distinctUntilChanged()
                .mapNotNull {
                    when(it) {
                        ValidationAction.EDIT -> validatable.onEdit
                        ValidationAction.VALID -> validatable.onValid
                        ValidationAction.ERROR -> validatable.onError
                        null -> null
                    }
                }
                .collect {
                    outcomeProcessor.process(it.outcomes, formValue = lastSelected.value, handlerOutcome = defaultHandler)
                }
        }
    }

    private companion object {
        private const val KEY_PLATFORM_OVERRIDE = "platform_action_overrides"

        /**
         * Upper bound on how long a dismiss/teardown will wait for actions to finish running.
         * Real Airship actions return in well under a frame; this only ever fires for a
         * pathological (e.g., customer-registered) action with a blocking `perform()`.
         */
        private val ACTION_RUN_TIMEOUT = 5.seconds
    }

    enum class ValidationAction {
        EDIT, VALID, ERROR
    }
}
