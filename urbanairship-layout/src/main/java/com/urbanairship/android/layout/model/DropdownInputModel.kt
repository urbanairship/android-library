/* Copyright Airship and Contributors */
package com.urbanairship.android.layout.model

import android.content.Context
import com.urbanairship.UALog
import com.urbanairship.android.layout.environment.ModelEnvironment
import com.urbanairship.android.layout.environment.ThomasForm
import com.urbanairship.android.layout.environment.ViewEnvironment
import com.urbanairship.android.layout.info.DropdownInputInfo
import com.urbanairship.android.layout.info.FormValidationMode
import com.urbanairship.android.layout.property.EventHandler
import com.urbanairship.android.layout.property.hasFormInputHandler
import com.urbanairship.android.layout.property.hasTapHandler
import com.urbanairship.android.layout.reporting.ThomasFormField
import com.urbanairship.android.layout.util.DropdownOptionPresets
import com.urbanairship.android.layout.util.ShuffleKey
import com.urbanairship.android.layout.util.shuffledIf
import com.urbanairship.android.layout.view.DropdownInputView
import com.urbanairship.json.JsonValue
import com.urbanairship.util.stringResource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * A single-selection input that lists its options in a drop down.
 *
 * The selection is reported to the form as a single choice, so attributes, payloads, required
 * validation and state restore behave the way they do for a radio input controller.
 */
internal class DropdownInputModel(
    viewInfo: DropdownInputInfo,
    private val formState: ThomasForm,
    environment: ModelEnvironment,
    properties: ModelProperties
) : BaseModel<DropdownInputView, DropdownInputInfo, DropdownInputModel.Listener>(
    viewInfo = viewInfo, environment = environment, properties = properties
) {

    interface Listener : BaseModel.Listener {
        fun setSelected(option: DropdownInputInfo.Option?)
    }

    /**
     * The options in the order they are shown: the shuffle, if any, then by `order`. A preset
     * that is not bundled has no options.
     */
    val options: List<DropdownInputInfo.Option> = run {
        val options = when (val source = viewInfo.options) {
            is DropdownInputInfo.Options.Inline -> source.options
            is DropdownInputInfo.Options.Preset -> DropdownOptionPresets.options(source.name) ?: run {
                UALog.w { "Unknown dropdown preset '${source.name}' for ${viewInfo.identifier}, it has no options" }
                emptyList()
            }
        }
        options
            .shuffledIf(viewInfo.randomizeOptions, ShuffleKey(environment.shuffleSeed, viewInfo.identifier))
            .sortedBy { it.order }
    }

    /** The placeholder is a selectable row that clears the answer, so only an optional dropdown has it. */
    val showsPlaceholderRow: Boolean
        get() = viewInfo.placeholder != null && !viewInfo.isRequired

    private val selected = MutableStateFlow<DropdownInputInfo.Option?>(null)

    val selectedOption: DropdownInputInfo.Option?
        get() = selected.value

    fun label(context: Context, option: DropdownInputInfo.Option): String {
        return option.refs?.firstNotNullOfOrNull { it.stringResource(context) }
            ?: option.ref?.stringResource(context)
            ?: option.label
    }

    fun select(option: DropdownInputInfo.Option?) {
        selected.update { option }
        updateForm(option)
    }

    init {
        selected.value = initialSelection()
        updateForm(selected.value)

        modelScope.launch {
            formState.formUpdates.collect { state -> listener?.setEnabled(state.isEnabled) }
        }

        // Wired once for the model: view attaches repeat, and this collector outlives them.
        if (formState.validationMode == FormValidationMode.ON_DEMAND) {
            wireValidationActions(
                identifier = viewInfo.identifier,
                thomasForm = formState,
                initialValue = selected.value?.reportingValue,
                valueUpdates = selected.map { it?.reportingValue },
                validatable = viewInfo
            )
        }
    }

    /**
     * The selection the dropdown starts with. A stored value wins, including a stored "nothing"
     * from the user clearing the answer. `default_value` only applies when the form has no value
     * for the field.
     */
    private fun initialSelection(): DropdownInputInfo.Option? {
        val stored = formState.inputData<ThomasFormField.RadioInputController>(viewInfo.identifier)
        val value: JsonValue? = if (stored != null) stored.originalValue else viewInfo.defaultValue
        if (value == null || value.isNull) {
            return null
        }
        return options.firstOrNull { it.reportingValue == value }
    }

    private fun updateForm(option: DropdownInputInfo.Option?) {
        // Without options nothing can be picked, so a required dropdown must not block the form.
        val blocksForm = viewInfo.isRequired && options.isNotEmpty()

        formState.updateFormInput(
            value = ThomasFormField.RadioInputController(
                identifier = viewInfo.identifier,
                originalValue = option?.reportingValue,
                fieldType = ThomasFormField.FieldType.just(
                    value = option?.reportingValue ?: JsonValue.NULL,
                    validator = { option != null || !blocksForm },
                    attributes = ThomasFormField.makeAttributes(
                        name = viewInfo.attributeName,
                        value = option?.attributeValue
                    )
                )
            ),
            pageId = properties.pagerPageId
        )
    }

    override fun onCreateView(
        context: Context,
        viewEnvironment: ViewEnvironment,
        itemProperties: ItemProperties?
    ) = DropdownInputView(context, this).apply {
        id = viewId
        setSelected(selected.value)
    }

    override fun onViewCreated(view: DropdownInputView) {
        super.onViewCreated(view)

        onFormInputDisplayed { isDisplayed ->
            formState.updateWithDisplayState(viewInfo.identifier, isDisplayed)
        }
    }

    override fun onViewAttached(view: DropdownInputView) {
        viewScope.launch {
            selected.collect { option ->
                listener?.setSelected(option)

                if (viewInfo.eventHandlers.hasFormInputHandler()) {
                    handleViewEvent(EventHandler.Type.FORM_INPUT, option?.reportingValue)
                }
            }
        }

        if (viewInfo.eventHandlers.hasTapHandler()) {
            viewScope.launch {
                view.taps().collect { handleViewEvent(EventHandler.Type.TAP) }
            }
        }
    }
}
