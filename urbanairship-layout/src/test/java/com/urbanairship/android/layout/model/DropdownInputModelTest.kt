/* Copyright Airship and Contributors */
package com.urbanairship.android.layout.model

import com.urbanairship.android.layout.environment.FormType
import com.urbanairship.android.layout.environment.LayoutState
import com.urbanairship.android.layout.environment.ModelEnvironment
import com.urbanairship.android.layout.environment.SharedState
import com.urbanairship.android.layout.environment.State
import com.urbanairship.android.layout.environment.ThomasForm
import com.urbanairship.android.layout.info.DropdownInputInfo
import com.urbanairship.android.layout.info.FormValidationMode
import com.urbanairship.android.layout.reporting.ThomasFormField
import com.urbanairship.json.JsonValue
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
public class DropdownInputModelTest {

    private val formState = SharedState(
        State.Form(
            identifier = "form-id",
            formType = FormType.Form,
            formResponseType = "form",
            validationMode = FormValidationMode.ON_DEMAND,
            initialChildrenValues = emptyMap()
        )
    )

    private val mockEnv: ModelEnvironment = mockk(relaxed = true) {
        every { modelScope } returns TestScope(StandardTestDispatcher())
        every { layoutState } returns LayoutState.EMPTY
        every { shuffleSeed } returns "seed"
    }

    @Test
    public fun testDecodesInlineOptions() {
        val info = info(options = INLINE_OPTIONS)

        val options = (info.options as DropdownInputInfo.Options.Inline).options
        assertEquals(listOf("red", "green", "blue"), options.map { it.label.lowercase() })
        assertEquals(JsonValue.wrap(3), options.last().reportingValue)
        assertEquals("Select a color", info.placeholder)
    }

    @Test
    public fun testDecodesArrayAndPresetOptions() {
        val array = info(options = """[{ "reporting_value": "a", "label": "A" }]""")
        assertEquals(1, (array.options as DropdownInputInfo.Options.Inline).options.size)

        val preset = info(options = """{ "type": "preset", "preset": "us_states" }""")
        assertEquals("us_states", (preset.options as DropdownInputInfo.Options.Preset).name)

        val shorthand = info(options = "\"us_states\"")
        assertEquals("us_states", (shorthand.options as DropdownInputInfo.Options.Preset).name)
    }

    @Test
    public fun testPresetResolvesToBundledStates() {
        val model = model(info(options = """{ "type": "preset", "preset": "us_states" }"""))
        assertEquals(59, model.options.size)
        assertEquals(JsonValue.wrap("AL"), model.options.first().reportingValue)
    }

    @Test
    public fun testUnknownPresetHasNoOptionsAndDoesNotBlockRequired() {
        val model = model(info(options = "\"nope\"", required = true))
        assertTrue(model.options.isEmpty())
        assertNotNull(field().result)
    }

    @Test
    public fun testRequiredIsInvalidUntilSelected() {
        val model = model(info(required = true))
        assertNull(field().result)

        model.select(model.options[1])

        val field = field() as ThomasFormField.RadioInputController
        assertEquals(JsonValue.wrap("green"), field.originalValue)
        assertEquals(JsonValue.wrap("green"), field.result?.value)
    }

    @Test
    public fun testOptionalIsValidWhenEmptyAndClearable() {
        val model = model(info(required = false))
        assertNotNull(field().result)

        model.select(model.options[0])
        model.select(null)

        assertNull(field().originalValue)
        assertNotNull(field().result)
    }

    @Test
    public fun testDefaultValuePreselects() {
        val model = model(info(defaultValue = "\"green\""))
        assertEquals(JsonValue.wrap("green"), model.selectedOption?.reportingValue)
        assertEquals(JsonValue.wrap("green"), field().originalValue)
    }

    @Test
    public fun testUnmatchedDefaultValueSelectsNothing() {
        val model = model(info(defaultValue = "\"purple\""))
        assertNull(model.selectedOption)
    }

    @Test
    public fun testAttributeIsReportedForSelectedOption() {
        val model = model(info(attribute = true))
        model.select(model.options[0])

        val attributes = field().result?.attributes
        assertEquals(1, attributes?.size)
    }

    @Test
    public fun testOrderSortsOptions() {
        val model = model(
            info(
                options = """[
                    { "reporting_value": "a", "label": "A", "order": 1 },
                    { "reporting_value": "b", "label": "B" },
                    { "reporting_value": "c", "label": "C", "order": 1 }
                ]"""
            )
        )
        assertEquals(listOf("b", "a", "c"), model.options.map { it.reportingValue.optString() })
    }

    @Test
    public fun testRandomizeKeepsEveryOptionAndIsStable() {
        val info = info(randomize = true)
        val first = model(info).options.map { it.label }
        val second = model(info).options.map { it.label }

        assertEquals(first, second)
        assertEquals(setOf("Red", "Green", "Blue"), first.toSet())
    }

    @Test
    public fun testPlaceholderRowOnlyForOptional() {
        assertTrue(model(info(required = false)).showsPlaceholderRow)
        assertEquals(false, model(info(required = true)).showsPlaceholderRow)
    }

    private fun field(): ThomasFormField<*> =
        formState.changes.value.filteredFields.getValue(IDENTIFIER)

    private fun model(info: DropdownInputInfo) = DropdownInputModel(
        viewInfo = info,
        formState = ThomasForm(formState),
        environment = mockEnv,
        properties = ModelProperties(pagerPageId = null)
    )

    private fun info(
        options: String = INLINE_OPTIONS,
        required: Boolean = false,
        defaultValue: String? = null,
        randomize: Boolean = false,
        attribute: Boolean = false
    ) = DropdownInputInfo(
        JsonValue.parseString(
            """
            {
                "type": "dropdown_input",
                "identifier": "$IDENTIFIER",
                "required": $required,
                "place_holder": "Select a color",
                "randomize_options": $randomize,
                ${if (defaultValue != null) "\"default_value\": $defaultValue," else ""}
                ${if (attribute) "\"attribute_name\": { \"channel\": \"color\" }," else ""}
                "text_appearance": {
                    "color": { "default": { "hex": "#000000", "alpha": 1 } }
                },
                "options": $options
            }
            """.trimIndent()
        ).requireMap()
    )

    private companion object {
        const val IDENTIFIER = "favorite_color"

        const val INLINE_OPTIONS = """{
            "type": "default",
            "options": [
                { "reporting_value": "red", "label": "Red", "attribute_value": "red" },
                { "reporting_value": "green", "label": "Green" },
                { "reporting_value": 3, "label": "Blue" }
            ]
        }"""
    }
}
