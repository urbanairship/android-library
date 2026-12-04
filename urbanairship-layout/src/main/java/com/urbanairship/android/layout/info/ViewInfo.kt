package com.urbanairship.android.layout.info

import androidx.annotation.RestrictTo
import com.urbanairship.android.layout.environment.ThomasState
import com.urbanairship.android.layout.environment.ThomasStateTrigger
import com.urbanairship.android.layout.info.ItemInfo.ViewItemInfo
import com.urbanairship.android.layout.info.ViewInfo.Companion.viewInfoFromJson
import com.urbanairship.android.layout.property.AttributeValue
import com.urbanairship.android.layout.property.AutomatedAction
import com.urbanairship.android.layout.property.Background
import com.urbanairship.android.layout.property.Border
import com.urbanairship.android.layout.property.ButtonClickBehaviorType
import com.urbanairship.android.layout.property.Color
import com.urbanairship.android.layout.property.Direction
import com.urbanairship.android.layout.property.DisableSwipeSelector
import com.urbanairship.android.layout.property.EnableBehaviorType
import com.urbanairship.android.layout.property.EventHandler
import com.urbanairship.android.layout.property.FormBehaviorType
import com.urbanairship.android.layout.property.Outcome
import com.urbanairship.android.layout.property.FormInputType
import com.urbanairship.android.layout.property.GridItemConfig
import com.urbanairship.android.layout.property.GridLayoutConfig
import com.urbanairship.android.layout.property.Conditions
import com.urbanairship.android.layout.property.GridConditionSelector
import com.urbanairship.android.layout.property.Image
import com.urbanairship.android.layout.property.conditionsIn
import com.urbanairship.android.layout.property.LinearLayoutItemConfig
import com.urbanairship.android.layout.property.Margin
import com.urbanairship.android.layout.property.Shadow
import com.urbanairship.android.layout.property.MarkdownOptions
import com.urbanairship.android.layout.property.MediaFit
import com.urbanairship.android.layout.property.MediaType
import com.urbanairship.android.layout.property.MediaUrlSelector
import com.urbanairship.android.layout.property.OutcomeResolver
import com.urbanairship.android.layout.property.PageBranching
import com.urbanairship.android.layout.property.PagerControllerBranching
import com.urbanairship.android.layout.property.PagerGesture
import com.urbanairship.android.layout.property.ParallaxBackground
import com.urbanairship.android.layout.property.Position
import com.urbanairship.android.layout.property.SafeAreaInsets
import com.urbanairship.android.layout.property.ScoreStyle
import com.urbanairship.android.layout.property.SelectorEnvironment
import com.urbanairship.android.layout.property.Size
import com.urbanairship.android.layout.property.SmsLocale
import com.urbanairship.android.layout.property.StateAction
import com.urbanairship.android.layout.property.StoryIndicatorSource
import com.urbanairship.android.layout.property.StoryIndicatorStyle
import com.urbanairship.android.layout.property.TapEffect
import com.urbanairship.android.layout.property.TextAppearance
import com.urbanairship.android.layout.property.TextInputTextAppearance
import com.urbanairship.android.layout.property.ToggleStyle
import com.urbanairship.android.layout.property.Video
import com.urbanairship.android.layout.property.ViewType
import com.urbanairship.android.layout.property.ViewType.BASIC_TOGGLE_LAYOUT
import com.urbanairship.android.layout.property.ViewType.BUTTON_LAYOUT
import com.urbanairship.android.layout.property.ViewType.CHECKBOX
import com.urbanairship.android.layout.property.ViewType.CHECKBOX_CONTROLLER
import com.urbanairship.android.layout.property.ViewType.CHECKBOX_TOGGLE_LAYOUT
import com.urbanairship.android.layout.property.ViewType.CONTAINER
import com.urbanairship.android.layout.property.ViewType.CUSTOM_VIEW
import com.urbanairship.android.layout.property.ViewType.EMPTY_VIEW
import com.urbanairship.android.layout.property.ViewType.FORM_CONTROLLER
import com.urbanairship.android.layout.property.ViewType.GRID_LAYOUT
import com.urbanairship.android.layout.property.ViewType.ICON_VIEW
import com.urbanairship.android.layout.property.ViewType.IMAGE_BUTTON
import com.urbanairship.android.layout.property.ViewType.LABEL
import com.urbanairship.android.layout.property.ViewType.LABEL_BUTTON
import com.urbanairship.android.layout.property.ViewType.LINEAR_LAYOUT
import com.urbanairship.android.layout.property.ViewType.MEDIA
import com.urbanairship.android.layout.property.ViewType.NPS_FORM_CONTROLLER
import com.urbanairship.android.layout.property.ViewType.PAGER
import com.urbanairship.android.layout.property.ViewType.PAGER_CONTROLLER
import com.urbanairship.android.layout.property.ViewType.PAGER_INDICATOR
import com.urbanairship.android.layout.property.ViewType.RADIO_INPUT
import com.urbanairship.android.layout.property.ViewType.RADIO_INPUT_CONTROLLER
import com.urbanairship.android.layout.property.ViewType.RADIO_INPUT_TOGGLE_LAYOUT
import com.urbanairship.android.layout.property.ViewType.SCORE
import com.urbanairship.android.layout.property.ViewType.SCORE_CONTROLLER
import com.urbanairship.android.layout.property.ViewType.SCORE_TOGGLE_LAYOUT
import com.urbanairship.android.layout.property.ViewType.SCROLL_LAYOUT
import com.urbanairship.android.layout.property.ViewType.STACK_IMAGE_BUTTON
import com.urbanairship.android.layout.property.ViewType.STACK_IMAGE_VIEW
import com.urbanairship.android.layout.property.ViewType.STATE_CONTROLLER
import com.urbanairship.android.layout.property.ViewType.STORY_INDICATOR
import com.urbanairship.android.layout.property.ViewType.DROPDOWN_INPUT
import com.urbanairship.android.layout.property.ViewType.TEXT_INPUT
import com.urbanairship.android.layout.property.ViewType.TOGGLE
import com.urbanairship.android.layout.property.ViewType.UNKNOWN
import com.urbanairship.android.layout.property.ViewType.ASYNC_VIEW_CONTROLLER
import com.urbanairship.android.layout.property.ViewType.SUBSCRIPTIONS_CONTROLLER
import com.urbanairship.android.layout.property.ViewType.VIDEO_CONTROLLER
import com.urbanairship.android.layout.property.ViewType.WEB_VIEW
import com.urbanairship.android.layout.reporting.AttributeName
import com.urbanairship.android.layout.shape.Shape
import com.urbanairship.json.JsonException
import com.urbanairship.json.JsonList
import com.urbanairship.json.JsonMap
import com.urbanairship.json.JsonPredicate
import com.urbanairship.json.JsonSerializable
import com.urbanairship.json.JsonValue
import com.urbanairship.json.jsonMapOf
import com.urbanairship.json.optionalField
import com.urbanairship.json.optionalList
import com.urbanairship.json.optionalMap
import com.urbanairship.json.requireField
import com.urbanairship.json.requireMap
import java.util.UUID
import kotlin.collections.map
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** @hide */
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
public sealed class ViewInfo : View {

    /** @hide */
    @RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
    public companion object {
        @Throws(JsonException::class)
        public fun viewInfoFromJson(json: JsonMap): ViewInfo {
            val type = json.requireField<String>("type")
            return when (ViewType.from(type)) {
                CONTAINER -> ContainerLayoutInfo(json)
                LINEAR_LAYOUT -> LinearLayoutInfo(json)
                GRID_LAYOUT -> GridLayoutInfo(json)
                SCROLL_LAYOUT -> ScrollLayoutInfo(json)
                EMPTY_VIEW -> EmptyInfo(json)
                WEB_VIEW -> WebViewInfo(json)
                MEDIA -> MediaInfo(json)
                LABEL -> LabelInfo(json)
                LABEL_BUTTON -> LabelButtonInfo(json)
                IMAGE_BUTTON -> ImageButtonInfo(json)
                BUTTON_LAYOUT -> ButtonLayoutInfo(json)
                CUSTOM_VIEW -> CustomViewInfo(json)
                PAGER_CONTROLLER -> PagerControllerInfo(json)
                PAGER -> PagerInfo(json)
                PAGER_INDICATOR -> PagerIndicatorInfo(json)
                STORY_INDICATOR -> StoryIndicatorInfo(json)
                ASYNC_VIEW_CONTROLLER -> AsyncViewControllerInfo(json)
                SUBSCRIPTIONS_CONTROLLER -> SubscriptionsControllerInfo(json)
                FORM_CONTROLLER -> FormControllerInfo(json)
                NPS_FORM_CONTROLLER -> NpsFormControllerInfo(json)
                CHECKBOX_CONTROLLER -> CheckboxControllerInfo(json)
                CHECKBOX -> CheckboxInfo(json)
                TOGGLE -> ToggleInfo(json)
                BASIC_TOGGLE_LAYOUT -> BasicToggleLayoutInfo(json)
                CHECKBOX_TOGGLE_LAYOUT -> CheckboxToggleLayoutInfo(json)
                RADIO_INPUT_TOGGLE_LAYOUT -> RadioInputToggleLayoutInfo(json)
                RADIO_INPUT_CONTROLLER -> RadioInputControllerInfo(json)
                RADIO_INPUT -> RadioInputInfo(json)
                TEXT_INPUT -> TextInputInfo(json)
                DROPDOWN_INPUT -> DropdownInputInfo(json)
                SCORE -> ScoreInfo(json)
                STATE_CONTROLLER -> StateControllerInfo(json)
                ICON_VIEW -> IconViewInfo(json)
                SCORE_CONTROLLER -> ScoreControllerInfo(json)
                SCORE_TOGGLE_LAYOUT -> ScoreToggleLayoutInfo(json)
                STACK_IMAGE_BUTTON -> StackImageButtonInfo(json)
                STACK_IMAGE_VIEW -> StackImageViewInfo(json)
                VIDEO_CONTROLLER -> VideoControllerInfo(json)
                UNKNOWN -> throw JsonException("Unknown view type! '${json.requireField<String>("type")}'")
            }
        }
    }
}

internal sealed class ViewGroupInfo<C : ItemInfo> : ViewInfo() {
    abstract val children: List<C>
}

internal data class VisibilityInfo(
    val invertWhenStateMatcher: JsonPredicate,
    val default: Boolean
) {
    constructor(json: JsonMap) : this(
        invertWhenStateMatcher = JsonPredicate.parse(
            json.requireField("invert_when_state_matches")),
        default = json.requireField("default")
    )
}

internal sealed class ItemInfo(
    val info: ViewInfo
) {
    val type = info.type
    class ViewItemInfo(info: ViewInfo) : ItemInfo(info)
}

// ------ Base Interfaces ------

internal interface View {
    val type: ViewType
    val backgroundColor: Color?
    val border: Border?
    val shadow: Shadow?

    val visibility: VisibilityInfo?
    val eventHandlers: List<EventHandler>?
    val enableBehaviors: List<EnableBehaviorType>?
    val commonViewOverrides: CommonViewOverrides?
    val stateTriggers: List<ThomasStateTrigger>?
}

internal data class ViewPropertyOverride<T>(
    val whenStateMatcher: JsonPredicate?,
    val value: T?
) {
    constructor(
        json: JsonValue, valueParser: (JsonValue) -> T
    ): this(
        whenStateMatcher = json.requireMap()["when_state_matches"]?.let { JsonPredicate.parse(it) },
        value = json.requireMap()["value"]?.let(valueParser)
    )
}


internal class CommonViewOverrides(json: JsonMap) {
    val backgroundColor = json.optionalList("background_color")?.map {
        ViewPropertyOverride(it) { json -> Color.fromJson(json) }
    }

    val border = json.optionalList("border")?.map {
        ViewPropertyOverride(it) { json -> Border.fromJson(json) }
    }

    val shadow = json.optionalList("shadow")?.map {
        ViewPropertyOverride(it) { json -> Shadow.fromSelectorsJson(json) }
    }
}

internal class BaseViewInfo(json: JsonMap) : View {
    override val type = ViewType.from(json.requireField<String>("type"))

    override val backgroundColor = json["background_color"]?.let(Color::fromJson)
    override val border = json["border"]?.let(Border::fromJson)
    override val shadow = json["shadow"]?.let(Shadow::fromSelectorsJson)

    override val visibility = json.optionalMap("visibility")?.let {
        VisibilityInfo(it)
    }

    override val eventHandlers =  json.optionalList("event_handlers")?.let { list ->
        list.map { EventHandler(it.requireMap()) }
    }

    override val enableBehaviors = json.optionalList("enabled")?.let { list ->
        list.map { EnableBehaviorType.from(it.requireString()) }
    }

    override val commonViewOverrides = json.optionalMap("view_overrides")?.let {
        CommonViewOverrides(it)
    }

    override val stateTriggers = json.optionalList("state_triggers")?.let { list ->
        list.map { ThomasStateTrigger.fromJson(it.requireMap()) }
    }
}

private fun view(json: JsonMap): View = BaseViewInfo(json)

/**
 * A view whose `backgrounds` array is painted behind its own content.
 *
 * A layer never affects this view's own resolved size -- the view sizes itself first, using its
 * normal rules, and only afterward are these laid into the resulting box.
 */
internal interface HasBackgrounds {
    val backgrounds: List<Background>?
}

private fun hasBackgrounds(json: JsonMap): HasBackgrounds = object : HasBackgrounds {
    override val backgrounds: List<Background>? =
        json.optionalList("backgrounds")?.let(Background::fromJsonList)
}

/**
 * Like [HasBackgrounds], but each layer may also declare `parallax` -- only `pager` and
 * `scroll_layout` have a scroll or drag position for it to read.
 */
internal interface HasParallaxBackgrounds {
    val backgrounds: List<ParallaxBackground>?
}

private fun hasParallaxBackgrounds(json: JsonMap): HasParallaxBackgrounds = object : HasParallaxBackgrounds {
    override val backgrounds: List<ParallaxBackground>? =
        json.optionalList("backgrounds")?.let(ParallaxBackground::fromJsonList)
}

internal interface Accessible {
    val contentDescription: String?
    val localizedContentDescription: LocalizedContentDescription?
    val accessibilityHidden: Boolean?
}

private fun accessible(json: JsonMap): Accessible = object : Accessible {
    override val contentDescription: String? = json.optionalField("content_description")

    override val localizedContentDescription: LocalizedContentDescription? =
        json.optionalMap("localized_content_description")?.let { LocalizedContentDescription(it) }

    override val accessibilityHidden: Boolean? =
        json.optionalField<Boolean>("accessibility_hidden")
}

internal interface Identifiable {
    val identifier: String
}

/**
 * Recently identifiable are for view types that originally did not have an ID but now they do.
 * We can't assume they will have it since we might have an old definition cached.
 */
internal interface RecentlyIdentifiable {
    val identifier: String
}

internal class RecentlyIdentifiableInfo(override val identifier: String) : RecentlyIdentifiable

private fun recentlyIdentifiable(json: JsonMap): RecentlyIdentifiable =
    RecentlyIdentifiableInfo(identifier = json.optionalField("identifier") ?: UUID.randomUUID().toString())


internal class IdentifiableInfo(override val identifier: String) : Identifiable

private fun identifiable(json: JsonMap): Identifiable =
    IdentifiableInfo(identifier = json.requireField("identifier"))

internal interface SafeAreaAware {
    val ignoreSafeArea: Boolean

    /** The item's `safe_area_insets`, or null when absent. */
    val safeAreaInsets: SafeAreaInsets.Edges?

    /** Each edge's mode: [safeAreaInsets] when present, else [ignoreSafeArea] on all four edges. */
    val safeAreaModes: SafeAreaInsets.Edges
        get() = safeAreaInsets ?: SafeAreaInsets.of(ignoreSafeArea)
}

internal class SafeAreaAwareInfo(
    override val ignoreSafeArea: Boolean,
    override val safeAreaInsets: SafeAreaInsets.Edges? = null
) : SafeAreaAware

private fun safeAreaAware(json: JsonMap): SafeAreaAware =
    SafeAreaAwareInfo(
        ignoreSafeArea = json.optionalField("ignore_safe_area") ?: false,
        safeAreaInsets = SafeAreaInsets.Edges.fromJson(json["safe_area_insets"])
    )

internal data class ValidationAction(
    val outcomes: List<Outcome>
) {
    constructor(json: JsonValue): this(
        outcomes = json.requireMap().let { map ->
            OutcomeResolver.resolve(
                outcomes = map.optionalList("outcomes")?.let(Outcome::fromList),
                stateActions = map.optionalList("state_actions")?.map {
                    StateAction.fromJson(it.requireMap())
                }
            )
        }
    )
}

internal interface Validatable {
    val isRequired: Boolean
    val onError: ValidationAction?
    val onValid: ValidationAction?
    val onEdit: ValidationAction?
}

internal data class ValidatableInfo(
    override val isRequired: Boolean,
    override val onError: ValidationAction?,
    override val onValid: ValidationAction?,
    override val onEdit: ValidationAction?
) : Validatable

private fun validatable(json: JsonMap) =
    ValidatableInfo(
        isRequired = json.optionalField("required") ?: false,
        onError = json["on_error"]?.let { ValidationAction(it) },
        onValid = json["on_valid"]?.let { ValidationAction(it) },
        onEdit = json["on_edit"]?.let { ValidationAction(it) },
    )

// ------ Base Component Interfaces ------

internal interface Controller : View, Identifiable {
    val view: ViewInfo
}

internal class ControllerInfo(
    json: JsonMap
) : ViewGroupInfo<ViewItemInfo>(), Controller, View by view(json), Identifiable by identifiable(json) {
    override val view: ViewInfo = viewInfoFromJson(json.requireField("view"))
    override val children: List<ViewItemInfo> = listOf(ViewItemInfo(view))
}

private fun controller(json: JsonMap): Controller = ControllerInfo(json)

internal interface FormController : Controller {
    val responseType: String?
    val submitBehavior: FormBehaviorType?
    val formEnabled: List<EnableBehaviorType>?
    val validationMode: FormValidationMode
}

internal enum class FormValidationMode(private val value: String): JsonSerializable {
    ON_DEMAND("on_demand"),
    IMMEDIATE("immediate");

    override fun toString(): String {
        return name.lowercase()
    }

    override fun toJsonValue(): JsonValue = JsonValue.wrap(value)

    internal companion object {
        @Throws(JsonException::class)
        fun from(value: JsonValue): FormValidationMode {
            val content = value.requireString()

            return FormValidationMode.entries.firstOrNull { it.value == content }
                ?: throw JsonException("Unknown form validation mode value: $content")
        }
    }
}

internal abstract class FormInfo(json: JsonMap) : ViewGroupInfo<ViewItemInfo>(), FormController, Controller by controller(json) {
    override val responseType: String? = json.optionalField("response_type")
    override val submitBehavior: FormBehaviorType? = json["submit"]?.let(FormBehaviorType::from)
    override val formEnabled: List<EnableBehaviorType>? =
        json.optionalList("form_enabled")?.map { EnableBehaviorType.from(it.optString()) }
    override val validationMode: FormValidationMode =
        json.optionalMap("validation_mode")?.let {
            FormValidationMode.from(it.requireField("type"))
        } ?: FormValidationMode.IMMEDIATE
    val registrationOverrides: ThomasFormRegistrationOverrides? =
        json["registration_overrides"]?.let(ThomasFormRegistrationOverrides::fromJson)
}

internal interface Button : View, Accessible, Identifiable {
    val outcomes: List<Outcome>
    val reportingMetadata: JsonValue?
    val tapEffect: TapEffect
}

internal open class ButtonInfo(
    json: JsonMap
) : ViewInfo(), Button, View by view(json), Accessible by accessible(json), Identifiable by identifiable(json) {

    override val outcomes: List<Outcome> = OutcomeResolver.resolve(
        outcomes = json.optionalList("outcomes")?.let(Outcome::fromList),
        behaviors = json.optionalList("button_click")?.let { ButtonClickBehaviorType.fromList(it) } ?: emptyList(),
        actions   = json.optionalMap("actions")?.map
    )

    override val reportingMetadata: JsonValue? =
        json.optionalField<JsonValue>("reporting_metadata")

    override val tapEffect: TapEffect =
        json.optionalMap("tap_effect").let { TapEffect.fromJson(it) }
}

/** ButtonLayout is a bit special because it's both a ViewGroup and a Button. */
internal class ButtonLayoutInfo(
    json: JsonMap
) : ViewGroupInfo<ViewItemInfo>(), Button by ButtonInfo(json), Accessible by accessible(json), HasBackgrounds by hasBackgrounds(json) {
    val view = viewInfoFromJson(json.requireField("view"))

    override val children: List<ViewItemInfo> = listOf(ViewItemInfo(view))

    override val localizedContentDescription: LocalizedContentDescription? = json.optionalMap("localized_content_description")?.let { LocalizedContentDescription(it) }
    override val accessibilityHidden: Boolean? = json.optionalField("accessibility_hidden")
    override val contentDescription: String? = json.optionalField("content_description")

    var accessibilityRole: AccessibilityRole? = json.optionalMap("accessibility_role")?.let { AccessibilityRole.fromJson(it) }

    internal enum class AccessibilityRoleType {
        BUTTON,
        CONTAINER;

        companion object {
            fun fromString(value: String): AccessibilityRoleType? = when (value.lowercase()) {
                "button" -> BUTTON
                "container" -> CONTAINER
                else -> null
            }
        }
    }

    internal sealed class AccessibilityRole {
        abstract val type: AccessibilityRoleType

        data object Button : AccessibilityRole() {
            override val type = AccessibilityRoleType.BUTTON
        }

        data object Container : AccessibilityRole() {
            override val type = AccessibilityRoleType.CONTAINER
        }

        companion object {
            fun fromJson(json: JsonMap): AccessibilityRole? {
                val typeStr = json.optionalField<String>("type") ?: return null
                return when (AccessibilityRoleType.fromString(typeStr)) {
                    AccessibilityRoleType.BUTTON -> Button
                    AccessibilityRoleType.CONTAINER -> Container
                    null -> null
                }
            }
        }
    }
}

internal class IconViewInfo(json: JsonMap) : ViewInfo(), View by view(json), Accessible by accessible(json) {
    val image = Image.Icon.fromJson(json.require("icon"))
    val viewOverrides: ViewOverrides? = json.optionalMap("view_overrides")?.let { ViewOverrides(it) }

    internal class ViewOverrides(json: JsonMap) {
        val icon = json.optionalList("icon")?.map {
            ViewPropertyOverride(it, valueParser = { json -> Image.Icon.fromJson(json) })
        }
    }
}

internal interface BaseCheckable: View, Accessible

internal open class BaseCheckableInfo(
    json: JsonMap
) : ViewInfo(), BaseCheckable, View by view(json), Accessible by accessible(json)

internal interface Checkable : BaseCheckable, View, Accessible {
    val style: ToggleStyle
}

internal open class CheckableInfo(
    json: JsonMap
) : ViewInfo(), Checkable, View by view(json), Accessible by accessible(json) {
    override val style: ToggleStyle = ToggleStyle.fromJson(json.require("style"))
}

// ------ Components ------

internal class LinearLayoutInfo(json: JsonMap) : ViewGroupInfo<LinearLayoutItemInfo>(), View by view(json), HasBackgrounds by hasBackgrounds(json) {
    /** Tells a `randomize_children` shuffle apart from others of the same item count. */
    val identifier: String? = json.optionalField("identifier")
    val randomizeChildren: Boolean = json.optionalField("randomize_children") ?: false
    val direction: Direction = Direction.from(json.require("direction"))
    /** Gap in dp between adjacent items along [direction]; never negative. */
    val spacing: Double = (json.optionalField<Double>("spacing") ?: 0.0).coerceAtLeast(0.0)

    /** In list order; the model shuffles them. */
    val items = json.requireField<JsonList>("items").map { LinearLayoutItemInfo(it.requireMap()) }

    override val children: List<LinearLayoutItemInfo> = items

    val accessibilityRole: AccessibilityRole? = json.optionalMap("accessibility_role")?.let { AccessibilityRole(it) }

    internal class AccessibilityRole(json: JsonMap) {
        val type: Type = Type.fromJson(json.requireField("type"))
        val hierarchical: Boolean? = json.optionalField<Boolean>("hierarchical")

        internal enum class Type(val value: String) {
            LIST_VIEW("list_view");

            internal companion object {
                @Throws(JsonException::class)
                fun fromJson(value: String): Type = entries.firstOrNull {
                    it.value.equals(value, ignoreCase = true)
                }?: throw JsonException("Invalid LinearLayoutInfo.AccessibilityRole type: $value")
            }
        }
    }
}

internal class LinearLayoutItemInfo(
    val json: JsonMap
) : ItemInfo(viewInfoFromJson(json.requireField("view"))) {
    val size = Size.fromJson(json.requireField("size"))
    val margin = json["margin"]?.let(Margin::fromJson)

    val position: Position? = json["position"]?.let(Position::fromJson)

    /** Where the item falls among its siblings. */
    val config: LinearLayoutItemConfig =
        json.optionalMap("config")?.let(LinearLayoutItemConfig::fromJson) ?: LinearLayoutItemConfig()

    /**
     * Changes to the item's properties with state, as a view's `view_overrides` change the view's:
     * per property, the first match replaces it whole.
     */
    val overrides: Overrides? = json.optionalMap("overrides")?.let { Overrides(it) }

    val accessibilityRole: AccessibilityRole? = json.optionalMap("accessibility_role")?.let { AccessibilityRole(it) }

    internal class Overrides(json: JsonMap) {
        val config = json.optionalList("config")?.map {
            ViewPropertyOverride(it) { value -> LinearLayoutItemConfig.fromJson(value.requireMap()) }
        }
    }

    internal class AccessibilityRole(json: JsonMap) {
        val type: Type = Type.fromJson(json.requireField("type"))

        internal enum class Type(val value: String) {
            LIST_ITEM("list_item");

            internal companion object {
                @Throws(JsonException::class)
                fun fromJson(value: String): Type = entries.firstOrNull {
                    it.value.equals(value, ignoreCase = true)
                }?: throw JsonException("Invalid LinearLayoutItemInfo.AccessibilityRole type: $value")
            }
        }
    }
}

/**
 * Rows of equal-width cells.
 *
 * The grid's own width sets the columns; its items never do. A width of `auto` fills the room the
 * parent offers rather than hugging the items.
 *
 * `view_overrides.config` changes the config with state, as any view override does. Its
 * `grid_state.conditions`, chosen from its width, are at `$grids.current.conditions` for the grid
 * itself, its items' `overrides` and everything inside it, until a nested grid takes over.
 */
internal class GridLayoutInfo(json: JsonMap) : ViewGroupInfo<ItemInfo>(), View by view(json), HasBackgrounds by hasBackgrounds(json) {
    val identifier: String = json.requireField("identifier")
    val config: GridLayoutConfig = GridLayoutConfig.fromJson(json.requireField("config"))
    /** Breakpoints on the grid's content width, chosen at `$grids.current.conditions`. */
    val gridConditions: Conditions<GridConditionSelector> = json.conditionsIn("grid_state", GridConditionSelector::fromJson)
    val viewOverrides: ViewOverrides? = json.optionalMap("view_overrides")?.let { ViewOverrides(it) }

    /** Every config the grid could lay out with: its own, then each override's. */
    val allConfigs: List<GridLayoutConfig> =
        listOf(config) + viewOverrides?.config.orEmpty().mapNotNull { it.value }

    val randomizeChildren: Boolean = json.optionalField("randomize_children") ?: false
    /** In list order; the model shuffles them. */
    val items = json.requireField<JsonList>("items").map { GridLayoutItemInfo(it.requireMap()) }

    /** A view above the cells, as wide as the block of columns. */
    val header: GridLayoutEdgeInfo? = json.optionalMap("header")?.let(::GridLayoutEdgeInfo)

    /** A view below the cells, as wide as the block of columns. */
    val footer: GridLayoutEdgeInfo? = json.optionalMap("footer")?.let(::GridLayoutEdgeInfo)

    override val children: List<ItemInfo> = listOfNotNull(header) + items + listOfNotNull(footer)

    /** Announced as a list of its visible items when set, as a linear layout's `list_view` is. */
    val isListView: Boolean = json.optionalMap("accessibility_role")?.let {
        LinearLayoutInfo.AccessibilityRole.Type.fromJson(it.requireField("type"))
    } == LinearLayoutInfo.AccessibilityRole.Type.LIST_VIEW

    internal class ViewOverrides(json: JsonMap) {
        val config = json.optionalList("config")?.map {
            ViewPropertyOverride(it) { value -> GridLayoutConfig.fromJson(value.requireMap()) }
        }
    }
}

/** How a grid lays out the view in one of its cells, or in its header or footer. */
internal interface GridCellInfo {
    /** Resolves against the cell, so `100%` wide is the cell's width. */
    val size: Size
    val margin: Margin?
    /** Where the view sits in its cell when it is smaller than the cell. */
    val position: Position
}

/** The size a grid cell's view takes when it states none. */
private val DEFAULT_GRID_CELL_SIZE = Size(width = "100%", height = "auto")

/** One cell of a grid. */
internal class GridLayoutItemInfo(
    json: JsonMap
) : ItemInfo(viewInfoFromJson(json.requireField("view"))), GridCellInfo {
    val identifier: String? = json.optionalField("identifier")
    override val size: Size = json["size"]?.let(Size::fromJson) ?: DEFAULT_GRID_CELL_SIZE
    /** Where the item sits among the grid's columns. */
    val config: GridItemConfig = json.optionalMap("config")?.let(GridItemConfig::fromJson) ?: GridItemConfig()
    /**
     * Changes to the item's properties with state, as a view's `view_overrides` change the view's:
     * per property, the first match replaces it whole. Items aren't views, so `view_overrides`
     * can't reach them.
     */
    val overrides: Overrides? = json.optionalMap("overrides")?.let { Overrides(it) }
    override val margin: Margin? = json["margin"]?.let(Margin::fromJson)
    override val position: Position = json["position"]?.let(Position::fromJson) ?: Position.CENTER

    internal class Overrides(json: JsonMap) {
        val config = json.optionalList("config")?.map {
            ViewPropertyOverride(it) { value -> GridItemConfig.fromJson(value.requireMap()) }
        }
    }
}

/**
 * A view above or below a grid's cells, exactly as wide as the block of columns.
 *
 * Placed with the block by `content_position`, so it lines up with the cells' edges at any column
 * count, and separated from them by `row_spacing`. It takes no part in placement and isn't an item
 * of the list `list_view` announces.
 */
internal class GridLayoutEdgeInfo(
    json: JsonMap
) : ItemInfo(viewInfoFromJson(json.requireField("view"))), GridCellInfo {
    val identifier: String? = json.optionalField("identifier")
    override val size: Size = json["size"]?.let(Size::fromJson) ?: DEFAULT_GRID_CELL_SIZE
    override val margin: Margin? = json["margin"]?.let(Margin::fromJson)
    override val position: Position = json["position"]?.let(Position::fromJson) ?: Position.CENTER
}

internal class ContainerLayoutInfo(
    json: JsonMap
) : ViewGroupInfo<ContainerLayoutItemInfo>(), View by view(json), HasBackgrounds by hasBackgrounds(json) {
    val items = json.requireField<JsonList>("items").map { ContainerLayoutItemInfo(it.requireMap()) }

    override val children: List<ContainerLayoutItemInfo> = items
}

internal class ContainerLayoutItemInfo(
    json: JsonMap
) : ItemInfo(viewInfoFromJson(json.requireField("view"))), SafeAreaAware by safeAreaAware(json) {
    val position: Position = Position.fromJson(json.requireField("position"))
    val size = Size.fromJson(json.requireField("size"))
    val margin: Margin? = json["margin"]?.let(Margin::fromJson)
}

internal class ScrollLayoutInfo(
    json: JsonMap
) : ViewGroupInfo<ViewItemInfo>(), View by view(json), HasParallaxBackgrounds by hasParallaxBackgrounds(json) {
    val view = viewInfoFromJson(json.requireField("view"))
    val direction: Direction = Direction.from(json.require("direction"))

    override val children: List<ViewItemInfo> = listOf(ViewItemInfo(view))
}

internal class EmptyInfo(json: JsonMap) : ViewInfo(), View by view(json)

internal class MediaInfo(
    json: JsonMap
) : ViewInfo(), View by view(json), Accessible by accessible(json), RecentlyIdentifiable by recentlyIdentifiable(json) {
    val url: String = json.requireField("url")
    val urlSelectors: List<MediaUrlSelector> = json.optionalList("url_selectors")
        ?.let(MediaUrlSelector::fromJsonList) ?: emptyList()
    val mediaType: MediaType = MediaType.from(json.require("media_type"))
    val mediaFit: MediaFit = MediaFit.from(json.requireField("media_fit"))
    val position: Position = json["position"]?.let(Position::fromJson) ?: Position.CENTER
    val video: Video? = json.optionalMap("video")?.let { Video.fromJson(it) }
    val viewOverrides: ViewOverrides? = json.optionalMap("view_overrides")?.let { ViewOverrides(it) }
    /**
     * Whether to download the media before display. Defaults to true for images and false for
     * video, so a long video streams instead of delaying the message.
     */
    val prefetch: Boolean = json.optionalField<Boolean>("prefetch") ?: (mediaType == MediaType.IMAGE)

    /**
     * The url to show for [state]: the `view_overrides` this state selects, then the
     * `url_selectors` the environment matches.
     *
     * @param state the scene's current state, or `null` before any has arrived, which resolves to
     *   the declared url.
     * @param environment what the `url_selectors` match against.
     * @return the url to load.
     */
    fun resolveUrl(state: ThomasState?, environment: SelectorEnvironment): String {
        val resolvedUrl = state?.resolveRequired(
            overrides = viewOverrides?.url,
            default = url
        ) ?: url
        val resolvedSelectors = state?.resolveOptional(
            overrides = viewOverrides?.urlSelectors,
            default = urlSelectors
        ) ?: urlSelectors
        return MediaUrlSelector.resolve(resolvedUrl, resolvedSelectors, environment)
    }

    internal class ViewOverrides(json: JsonMap) {
        val url = json.optionalList("url")?.map {
            ViewPropertyOverride(it) { value -> value.requireString() }
        }
        val urlSelectors = json.optionalList("url_selectors")?.map {
            ViewPropertyOverride(it) { value ->
                MediaUrlSelector.fromJsonList(value.requireList())
            }
        }
    }
}

internal class LabelInfo(
    json: JsonMap
) : ViewInfo(), View by view(json), Accessible by accessible(json) {
    val text: String = json.requireField("text")
    val ref: String? = json.optionalField("ref")
    val refs: List<String>? = json.optionalField<JsonList>("refs")?.let { list ->
        list.map { it.requireString() }
    }

    val iconStart: LabelIcon? = json.optionalMap("icon_start")?.let { LabelIcon.fromJson(it) }
    val iconEnd: LabelIcon? = json.optionalMap("icon_end")?.let {
        LabelIcon.fromJson(it)
    }
    val textAppearance: TextAppearance = TextAppearance.fromJson(json.require("text_appearance"))
    val markdownOptions: MarkdownOptions? = json.optionalMap("markdown")?.let { MarkdownOptions(it) }
    var accessibilityRole: AccessibilityRole? = json.optionalMap("accessibility_role")?.let { AccessibilityRole.fromJson(it) }
    val viewOverrides: ViewOverrides? = json.optionalMap("view_overrides")?.let { ViewOverrides(it) }
    val labels: AssociatedLabel? = json.optionalMap("labels")?.let { AssociatedLabel(it) }

    val isAccessibilityAlert: Boolean? = json.optionalField("is_accessibility_alert")

    internal class AssociatedLabel(json: JsonMap) {
        val type: Type = Type.fromJson(json.requireField("type"))
        val viewId: String = json.requireField("view_id")
        val viewType: ViewType = ViewType.from(json.requireField<String>("view_type"))

        internal enum class Type(val value: String) {
            LABELS("labels"),
            DESCRIBES("describes");

            internal companion object {
                @Throws(JsonException::class)
                fun fromJson(value: String): Type = entries.firstOrNull {
                    it.value.equals(value, ignoreCase = true)
                }?: throw JsonException("Invalid AssociatedLabel type: $value")
            }
        }
    }
    internal sealed class LabelIcon(
        val type: Type
    ) {
        abstract val space: Int

        data class Floating(val icon: Image.Icon, override val space: Int): LabelIcon(Type.FLOATING)

        internal enum class Type(val value: String) {
            FLOATING("floating");

            internal companion object {

                @Throws(JsonException::class)
                fun fromJson(value: String): Type = entries.firstOrNull {
                    it.value.equals(value, ignoreCase = true)
                }?: throw JsonException("Invalid IconStart type: $value")
            }
        }

        internal companion object {
            @Throws(JsonException::class)
            fun fromJson(json: JsonMap): LabelIcon {
                val type = json.requireField<String>("type").let { Type.fromJson(it) }
                val space = json.requireField<Int>("space")

                return when (type) {
                    Type.FLOATING -> {
                        val icon = Image.Icon.fromJson(json.require("icon"))
                        Floating(icon, space)
                    }
                }
            }
        }
    }

    internal enum class AccessibilityRoleType {
        HEADING;

        companion object {
            fun fromString(value: String): AccessibilityRoleType? = when (value.lowercase()) {
                "heading" -> HEADING
                else -> null
            }
        }
    }

    internal sealed class AccessibilityRole {
        abstract val type: AccessibilityRoleType

        data class Heading(
            val level: Int
        ) : AccessibilityRole() {
            override val type = AccessibilityRoleType.HEADING
        }

        companion object {
            fun fromJson(json: JsonMap): AccessibilityRole? {
                val typeStr = json.optionalField<String>("type") ?: return null
                return when (AccessibilityRoleType.fromString(typeStr)) {
                    AccessibilityRoleType.HEADING -> Heading(
                        level = json.optionalField("level") ?: 1
                    )
                    null -> null
                }
            }
        }
    }

    internal class ViewOverrides(json: JsonMap) {
        val text = json.optionalList("text")?.map {
            ViewPropertyOverride(it, valueParser = { value -> value.optString() })
        }
        val iconStart = json.optionalList("icon_start")?.map {
            ViewPropertyOverride(it) { value -> LabelIcon.fromJson(value.optMap()) }
        }

        val iconEnd = json.optionalList("icon_end")?.map {
            ViewPropertyOverride(it) { value -> LabelIcon.fromJson(value.optMap()) }
        }

        val textAppearance = json.optionalList("text_appearance")?.map {
            ViewPropertyOverride(it, TextAppearance::fromJson)
        }

        val ref = json.optionalList("ref")?.map {
            ViewPropertyOverride(it, valueParser = { value -> value.optString() })
        }

        val refs = json.optionalList("refs")?.map {
            ViewPropertyOverride(json = it, valueParser = { value -> value.requireList().map { value -> value.requireString() } })
        }
    }
}

internal class LabelButtonInfo(json: JsonMap) : ButtonInfo(json) {
    val label: LabelInfo = LabelInfo(json.requireField("label"))
}

internal class ImageButtonInfo(json: JsonMap) : ButtonInfo(json) {
    val image: Image = Image.fromJson(json.require("image"))
    val viewOverrides: ViewOverrides? = json.optionalMap("view_overrides")?.let { ViewOverrides(it) }

    internal class ViewOverrides(json: JsonMap) {
        val image = json.optionalList("image")?.map {
            ViewPropertyOverride(it, Image::fromJson)
        }
    }
}

internal class CheckboxInfo(json: JsonMap) : CheckableInfo(json), RecentlyIdentifiable by recentlyIdentifiable(json) {
    val reportingValue: JsonValue = json.requireField("reporting_value")
}

/** A view drawn from a stack of [StackItemInfo] layers; state can override its items and content description. */
internal interface StackImage : Accessible {
    val items: List<StackItemInfo>
    val viewOverrides: StackImageViewOverrides?
}

/**
 * The `view_overrides` a [StackImage] supports.
 *
 * @param json The view's `view_overrides` object.
 */
internal class StackImageViewOverrides(json: JsonMap) {
    val items = json.optionalList("items")?.map {
        ViewPropertyOverride(it, valueParser = { value -> value.list?.map { StackItemInfo.fromJson(it) } })
    }

    val contentDescription = json.optionalList("content_description")?.map {
        ViewPropertyOverride(it, valueParser = { value -> value.optString() })
    }

    val localizedContentDescription = json.optionalList("localized_content_description")?.map {
        ViewPropertyOverride(it) { value ->
            value.optMap()?.let { LocalizedContentDescription(it) }
        }
    }
}

internal class StackImageButtonInfo(json: JsonMap) : ButtonInfo(json), StackImage {
    override val items = json.requireField<JsonList>("items").map { StackItemInfo.fromJson(it) }
    override val viewOverrides: StackImageViewOverrides? =
        json.optionalMap("view_overrides")?.let { StackImageViewOverrides(it) }

    internal enum class StackItemType(
        private val value: String
    ) {
        SHAPE("shape"), ICON("icon"), IMAGE_URL("image_url"), UNKNOWN("");

        internal companion object {
            internal fun fromJson(value: JsonValue): StackItemType {
                val type = value.requireString()
                return StackItemType.entries.firstOrNull { it.value == type } ?: UNKNOWN
            }
        }
    }
}


internal sealed interface StackItemInfo {

    data class ShapeItem(
        val shape: Shape
    ) : StackItemInfo

    data class IconItem(
        val icon: Image
    ) : StackItemInfo

    data class ImageItem(
        val imageUrl: String,
        val mediaFit: MediaFit,
        val cropPosition: Position,
        val urlSelectors: List<MediaUrlSelector> = emptyList(),
        /** The fraction of the item's box the image is drawn in, centred; always within 0..1. */
        val scale: Float = 1f,
    ) : StackItemInfo {
        fun resolveUrl(environment: SelectorEnvironment): String =
            MediaUrlSelector.resolve(imageUrl, urlSelectors, environment)
    }

    companion object {
        fun fromJson(json: JsonValue): StackItemInfo {
            val content = json.requireMap()
            val type = StackImageButtonInfo.StackItemType.fromJson(content.require("type"))
            return when (type) {
                StackImageButtonInfo.StackItemType.SHAPE -> {
                    val shapeData = content.requireField<JsonValue>("shape")
                    ShapeItem(shape = Shape.fromJson(shapeData))
                }
                StackImageButtonInfo.StackItemType.ICON -> {
                    val iconData = content.requireField<JsonValue>("icon")
                    IconItem(icon = Image.fromJson(iconData))
                }
                StackImageButtonInfo.StackItemType.IMAGE_URL -> {
                    ImageItem(
                        imageUrl = content.requireField<String>("url"),
                        mediaFit = MediaFit.from(content.requireField("media_fit")),
                        cropPosition = content["position"]?.let(Position::fromJson) ?: Position.CENTER,
                        urlSelectors = content.optionalList("url_selectors")
                            ?.let(MediaUrlSelector::fromJsonList) ?: emptyList(),
                        scale = content["scale"]?.takeIf { it.isNumber }?.getFloat(1f)?.coerceIn(0f, 1f) ?: 1f,
                    )
                }
                else -> throw IllegalArgumentException("Unknown StackItem type: $type")
            }
        }
    }
}

/**
 * Non-interactive visual counterpart to [StackImageButtonInfo].
 * Used for decorative elements, like a banner nub.
 */
internal class StackImageViewInfo(
    json: JsonMap
) : ViewInfo(), View by view(json), Accessible by accessible(json),
    Identifiable by identifiable(json), StackImage {
    override val items = json.requireField<JsonList>("items").map { StackItemInfo.fromJson(it) }
    override val viewOverrides: StackImageViewOverrides? =
        json.optionalMap("view_overrides")?.let { StackImageViewOverrides(it) }
    val accessibilityActions = json.optionalList("accessibility_actions")
        ?.let { AccessibilityAction.fromList(it) }
}


internal class ToggleInfo(
    json: JsonMap
) : CheckableInfo(json), Identifiable by identifiable(json),
    Validatable by validatable(json) {
    val attributeName: AttributeName? = AttributeName.attributeNameFromJson(json)
    val attributeValue: AttributeValue? = json.optionalField("attribute_value")
}

internal class RadioInputInfo(json: JsonMap) : CheckableInfo(json), RecentlyIdentifiable by recentlyIdentifiable(json) {
    val reportingValue: JsonValue = json.requireField("reporting_value")
    val attributeValue: AttributeValue? = json.optionalField("attribute_value")
}

internal class TextInputInfo(
    json: JsonMap
) : ViewInfo(), View by view(json), Identifiable by identifiable(json), Accessible by accessible(json),
    Validatable by validatable(json) {
    val inputType: FormInputType = FormInputType.from(json.require("input_type"))
    val hintText: String? = json.optionalField("place_holder")
    val textAppearance: TextInputTextAppearance =
        TextInputTextAppearance.fromJson(json.require("text_appearance"))
    val attributeName: AttributeName? = AttributeName.attributeNameFromJson(json)
    val iconEnd: IconEnd? = json.optionalField<JsonMap>("icon_end")?.let {
        IconEnd.fromJson(it)
    }
    val viewOverrides: ViewOverrides? = json.optionalMap("view_overrides")?.let { ViewOverrides(it) }

    val emailRegistrationOptions: ThomasEmailRegistrationOptions? = json["email_registration"]?.let {
        if (inputType == FormInputType.EMAIL) {
            ThomasEmailRegistrationOptions.fromJson(it)
        } else {
            null
        }
    }

    val smsLocales: List<SmsLocale>? = json.optionalList("locales")?.map(SmsLocale::fromJson)
    val redactInput: Boolean = json.optionalField("redact_input") ?: false

    val aiInference: ThomasAIInferenceInfo? = json.optionalMap("ai_inference")?.let {
        ThomasAIInferenceInfo.fromJson(it)
    }

    internal class ViewOverrides(json: JsonMap) {
        val iconEnd = json.optionalList("icon_end")?.map { iconEnd ->
            ViewPropertyOverride(iconEnd) { value -> IconEnd.fromJson(value.optMap()) }
        }
    }

    sealed class IconEnd(
        val type: Type,
    ) {
        data class Floating(val icon: Image.Icon): IconEnd(Type.FLOATING)

        internal enum class Type(val value: String) {
            FLOATING("floating");

            internal companion object {

                @Throws(JsonException::class)
                fun fromJson(value: String): Type = entries.firstOrNull {
                    it.value.equals(value, ignoreCase = true)
                }?: throw JsonException("Invalid IconEnd type: $value")
            }
        }

        internal companion object {
            @Throws(JsonException::class)
            fun fromJson(json: JsonMap): IconEnd {
                val type = json.requireField<String>("type").let { Type.fromJson(it) }

                return when (type) {
                    Type.FLOATING -> {
                        val icon = Image.Icon.fromJson(json.require("icon"))
                        Floating(icon)
                    }
                }
            }
        }
    }

}

/**
 * A single-selection form input that lists its options in a drop down.
 *
 * It reports its selection the way a radio input controller does.
 */
internal class DropdownInputInfo(
    json: JsonMap
) : ViewInfo(), View by view(json), Identifiable by identifiable(json), Accessible by accessible(json),
    Validatable by validatable(json) {
    val placeholder: String? = json.optionalField("place_holder")
    val textAppearance: TextInputTextAppearance =
        TextInputTextAppearance.fromJson(json.require("text_appearance"))
    val attributeName: AttributeName? = AttributeName.attributeNameFromJson(json)

    /** Shows the options in a seeded-random order. [Option.order] still applies on top of it. */
    val randomizeOptions: Boolean = json.optionalField("randomize_options") ?: false

    /** The `reporting_value` of the option that starts selected. */
    val defaultValue: JsonValue? = json["default_value"]?.takeUnless { it.isNull }

    val options: Options = Options.fromJson(json.require("options"))

    /** Where a dropdown's options come from. */
    sealed class Options {
        /** The options are listed inline. */
        data class Inline(val options: List<Option>) : Options()

        /** A built-in list, resolved by name (for example `us_states`). */
        data class Preset(val name: String) : Options()

        companion object {
            @Throws(JsonException::class)
            fun fromJson(value: JsonValue): Options {
                if (value.isString) {
                    return Preset(value.requireString())
                }
                if (value.isJsonList) {
                    return Inline(value.requireList().map { Option(it.requireMap()) })
                }

                val json = value.requireMap()
                return when (val type = json.optionalField<String>("type") ?: "default") {
                    "default" -> Inline(json.requireField<JsonList>("options").map { Option(it.requireMap()) })
                    "preset" -> Preset(json.requireField("preset"))
                    else -> throw JsonException("Unknown dropdown options type: $type")
                }
            }
        }
    }

    class Option(json: JsonMap) {
        /** Reported when the option is picked. */
        val reportingValue: JsonValue = json.requireField("reporting_value")
        val label: String = json.requireField("label")
        val ref: String? = json.optionalField("ref")
        val refs: List<String>? = json.optionalList("refs")?.map { it.requireString() }
        val attributeValue: AttributeValue? = json.optionalField("attribute_value")

        /** Options appear in ascending order, list order among equal ones. */
        val order: Int = json.optionalField("order") ?: 0

        constructor(reportingValue: JsonValue, label: String) : this(
            jsonMapOf("reporting_value" to reportingValue, "label" to label)
        )
    }
}

internal class ScoreInfo(
    json: JsonMap
) : ViewInfo(), View by view(json), Identifiable by identifiable(json), Accessible by accessible(json),
    Validatable by validatable(json) {
    val style: ScoreStyle = ScoreStyle.fromJson(json.requireField("style"))
    val attributeName: AttributeName? = AttributeName.attributeNameFromJson(json)
}

internal class WebViewInfo(json: JsonMap) : ViewInfo(), View by view(json) {
    val url: String = json.requireField("url")
}

internal class PagerInfo(
    json: JsonMap
) : ViewGroupInfo<PagerItemInfo>(), View by view(json), HasParallaxBackgrounds by hasParallaxBackgrounds(json) {
    val items = json.requireField<JsonList>("items").map { PagerItemInfo(it.requireMap()) }
    val isSwipeDisabled = json.optionalField("disable_swipe") ?: false
    val gestures = json.optionalList("gestures")?.let { PagerGesture.fromList(it) }

    val disableSwipeWhen = json.optionalList("disable_swipe_when")?.map(DisableSwipeSelector::fromJson)

    override val children: List<PagerItemInfo> = items
}

internal class CustomViewInfo(
    json: JsonMap
): ViewInfo(), View by view(json) {
    val name: String = json.requireField("name")
    val properties: JsonMap = json.optionalField("properties") ?: jsonMapOf()
}

internal enum class AutomatedAccessibilityActionType {
    ANNOUNCE;

    companion object {
        fun from(value: String?): AutomatedAccessibilityActionType? = when (value?.lowercase()) {
            "announce" -> ANNOUNCE
            else -> null
        }
    }
}

internal enum class AccessibilityActionType {
    DEFAULT,
    ESCAPE;

    companion object {
        fun from(value: String?): AccessibilityActionType? = when (value?.lowercase()) {
            "default" -> DEFAULT
            "escape" -> ESCAPE
            else -> null
        }
    }
}

internal class LocalizedContentDescription(json: JsonMap) {
    val ref: String? = json.optionalField("ref")
    val refs: List<String>? = json.optionalField<JsonList>("refs")?.let { list ->
        list.map { it.requireString() }
    }
    val fallback: String = json.requireField("fallback")
}

internal class AutomatedAccessibilityAction(val type: AutomatedAccessibilityActionType) {
    companion object {
        @Throws(JsonException::class)
        fun from(json: JsonMap): AutomatedAccessibilityAction? {
            val typeString: String = json.opt("type").optString()

            return AutomatedAccessibilityActionType.from(typeString)?.let { AutomatedAccessibilityAction(it) }
        }

        @Throws(JsonException::class)
        fun fromList(jsonList: JsonList): List<AutomatedAccessibilityAction> {
            return if (jsonList.isEmpty) {
                emptyList()
            } else {
                jsonList.mapNotNull { from(it.optMap()) }
            }
        }
    }
}

internal class AccessibilityAction(json: JsonMap) : Accessible by accessible(json), Identifiable {

    val type: AccessibilityActionType? = AccessibilityActionType.from(json.optionalField<String>("type"))
    val reportingMetadata: JsonMap? = json.optionalField("reporting_metadata")
    val outcomes: List<Outcome> = OutcomeResolver.resolve(
        outcomes = json.optionalList("outcomes")?.let(Outcome::fromList),
        behaviors = json.optionalList("button_click")?.let { ButtonClickBehaviorType.fromList(it) } ?: emptyList(),
        actions   = json.optionalMap("actions")?.map
    )

    override val identifier: String

    init {
        val fallback = localizedContentDescription?.fallback ?: throw JsonException("Missing 'fallback' in 'localized_content_description'")
        identifier = fallback
    }

    companion object {
        @Throws(JsonException::class)
        fun from(json: JsonMap): AccessibilityAction? {
            return try {
                AccessibilityAction(json)
            } catch (e: JsonException) {
                null
            }
        }

        @Throws(JsonException::class)
        fun fromList(jsonList: JsonList): List<AccessibilityAction> =
            jsonList.mapNotNull { from(it.requireMap()) }

        private fun parseActionsList(actionsList: JsonList): Map<String, JsonValue> {
            val actionsMap = mutableMapOf<String, JsonValue>()
            for (jsonValue in actionsList) {
                val actionMap = jsonValue.requireMap()
                for ((key, value) in actionMap.map) {
                    actionsMap[key] = value
                }
            }
            return actionsMap
        }
    }
}

internal class PagerItemInfo(
    json: JsonMap
) : ItemInfo(viewInfoFromJson(json.requireField("view"))), Identifiable by identifiable(json) {
    val displayOutcomes: List<Outcome> = OutcomeResolver.resolve(
        outcomes = json.optionalList("display_outcomes")?.let(Outcome::fromList),
        stateActions = json.optionalList("state_actions")?.map(StateAction::fromJson),
        actions = json.optionalMap("display_actions")?.map
    )
    val automatedActions = json.optionalList("automated_actions")
        ?.let { AutomatedAction.fromList(it) }
    val accessibilityActions = json.optionalList("accessibility_actions")
        ?.let { AccessibilityAction.fromList(it) }
    val branching = json["branching"]?.let(PageBranching::from)
}

internal class PagerIndicatorInfo(
    json: JsonMap
) : ViewInfo(), View by view(json) {
    val bindings: Bindings = Bindings(json.requireField("bindings"))
    val indicatorSpacing: Int = json.optionalField<Int>("spacing") ?: 4
    val automatedAccessibilityActions = json.optionalList("automated_accessibility_actions")
        ?.let { AutomatedAccessibilityAction.fromList(it) }

    internal class Bindings(json: JsonMap) {
        val selected: Binding = Binding(json.requireField("selected"))
        val unselected: Binding = Binding(json.requireField("unselected"))
    }

    internal class Binding(json: JsonMap) {
        val shapes: List<Shape> = json
            .requireField<JsonList>("shapes")
            .map(Shape::fromJson)

        val icon: Image.Icon? = json["icon"]?.let { Image.Icon.fromJson(it) }
    }
}

internal class StoryIndicatorInfo(json: JsonMap) : ViewInfo(), View by view(json) {
    val source: StoryIndicatorSource = json.requireField<JsonMap>("source")
        .requireField<String>("type")
        .let { StoryIndicatorSource.from(it) }
    val style = StoryIndicatorStyle.from(json.requireField("style"))
    val automatedAccessibilityActions = json.optionalList("automated_accessibility_actions")
        ?.let { AutomatedAccessibilityAction.fromList(it) }
}

internal class StateControllerInfo(json: JsonMap) : ViewGroupInfo<ViewItemInfo>(), View by view(json) {
    val view: ViewInfo = viewInfoFromJson(json.requireField("view"))
    val initialState: JsonMap? = json.optionalField("initial_state")
    val identifier: String? = json.optionalField("identifier")
    override val children: List<ViewItemInfo> = listOf(ViewItemInfo(view))

    companion object {
        const val IDENTIFIER = "default"
    }
}

internal class FormControllerInfo(json: JsonMap) : FormInfo(json) {
    override val view: ViewInfo = viewInfoFromJson(json.requireField("view"))
    override val children: List<ViewItemInfo> = listOf(ViewItemInfo(view))
}

internal class NpsFormControllerInfo(json: JsonMap) : FormInfo(json) {
    override val view: ViewInfo = viewInfoFromJson(json.requireField("view"))
    override val children: List<ViewItemInfo> = listOf(ViewItemInfo(view))

    val npsIdentifier: String = json.requireField("nps_identifier")
}

internal class PagerControllerInfo(json: JsonMap) : ViewGroupInfo<ViewItemInfo>(), Controller by controller(json) {
    override val view: ViewInfo = viewInfoFromJson(json.requireField("view"))
    override val children: List<ViewItemInfo> = listOf(ViewItemInfo(view))

    val branching = json["branching"]?.let(PagerControllerBranching::from)
}

internal class AsyncViewControllerInfo(json: JsonMap) : ViewInfo(), View by view(json),
    Identifiable by identifiable(json) {

    val placeholder: ViewInfo = viewInfoFromJson(json.requireField(PLACEHOLDER))

    val request: Request = Request.from(json.require(REQUEST))
    val retryPolicy: RetryPolicy = RetryPolicy.from(json[RETRY])

    internal class Request(
        val type: Type,
        val auth: Auth?,
        val url: String
    ) {

        internal enum class Type {
            CONTENT;

            companion object {
                private const val CONTENT_VALUE = "content"

                @Throws(JsonException::class)
                fun from(json: JsonValue): Type {
                    val content = json.requireString()
                    return when (content.lowercase()) {
                        CONTENT_VALUE -> CONTENT
                        else -> throw JsonException("Unknown async view request type: $content")
                    }
                }
            }
        }

        internal enum class Auth {
            APP,
            CHANNEL,
            CONTACT;

            companion object {
                private const val APP_VALUE = "app"
                private const val CHANNEL_VALUE = "channel"
                private const val CONTACT_VALUE = "contact"

                @Throws(JsonException::class)
                fun from(json: JsonValue): Auth {
                    val content = json.requireString()
                    return when (content.lowercase()) {
                        APP_VALUE -> APP
                        CHANNEL_VALUE -> CHANNEL
                        CONTACT_VALUE -> CONTACT
                        else -> throw JsonException("Unknown async view auth: $content")
                    }
                }
            }
        }

        companion object {
            private const val TYPE = "type"
            private const val AUTH = "auth"
            private const val URL = "url"

            @Throws(JsonException::class)
            fun from(json: JsonValue): Request {
                val content = json.requireMap()

                return Request(
                    type = Type.from(content.require(TYPE)),
                    auth = content[AUTH]?.let(Auth::from),
                    url = content.requireField(URL)
                )
            }
        }
    }

    internal class RetryPolicy(
        val maxRetries: Int,
        val initialBackoff: Duration,
        val maxBackoff: Duration,
    ) {
        companion object {
            private const val MAX_RETRIES = "max_retries"
            private const val INITIAL_BACKOFF_SECONDS = "initial_backoff_seconds"
            private const val MAX_BACKOFF_SECONDS = "max_backoff_seconds"

            private const val DEFAULT_MAX_RETRIES = 3
            private val DEFAULT_INITIAL_BACKOFF = 1.seconds
            private val DEFAULT_MAX_BACKOFF = 10.seconds

            fun from(json: JsonValue?): RetryPolicy {
                val content = json?.map ?: jsonMapOf()

                return RetryPolicy(
                    maxRetries = content.optionalField(MAX_RETRIES) ?: DEFAULT_MAX_RETRIES,
                    initialBackoff = content.optionalField<Int>(INITIAL_BACKOFF_SECONDS)?.seconds ?: DEFAULT_INITIAL_BACKOFF,
                    maxBackoff = content.optionalField<Int>(MAX_BACKOFF_SECONDS)?.seconds ?: DEFAULT_MAX_BACKOFF
                )
            }
        }
    }

    companion object {
        const val PLACEHOLDER = "placeholder"
        const val REQUEST = "request"
        const val RETRY = "retry"
    }
}

internal open class BaseToggleLayoutInfo(
    json: JsonMap
) : ViewGroupInfo<ViewItemInfo>(), Identifiable by identifiable(json), View by view(json), Accessible by accessible(json), HasBackgrounds by hasBackgrounds(json) {
    val onToggleOn: ToggleActions = ToggleActions(
        stateActions = json.requireMap("on_toggle_on")
            .optionalList("state_actions")
            ?.map { StateAction.fromJson(it.requireMap()) }
    )

    val onToggleOff: ToggleActions = ToggleActions(
        stateActions = json.requireMap("on_toggle_off")
            .optionalList("state_actions")
            ?.map { StateAction.fromJson(it.requireMap()) }
    )

    val attributeValue: AttributeValue? = json.optionalField("attribute_value")
    val view: ViewInfo = viewInfoFromJson(json.requireField("view"))

    internal class ToggleActions(
        val stateActions: List<StateAction>?
    )

    override val children: List<ViewItemInfo> = listOf(ViewItemInfo(view))
}

internal class BasicToggleLayoutInfo(json: JsonMap) : BaseToggleLayoutInfo(json), Validatable by validatable(json) {
    val attributeName: AttributeName? = AttributeName.attributeNameFromJson(json)
}

internal class CheckboxToggleLayoutInfo(json: JsonMap) : BaseToggleLayoutInfo(json) {
    val reportingValue: JsonValue = json.requireField("reporting_value")
}

internal class RadioInputToggleLayoutInfo(json: JsonMap) : BaseToggleLayoutInfo(json) {
    val reportingValue: JsonValue = json.requireField("reporting_value")
}

internal class ScoreToggleLayoutInfo(json: JsonMap) : BaseToggleLayoutInfo(json) {
    val reportingValue: JsonValue = json.requireField("reporting_value")
}

internal class CheckboxControllerInfo(
    json: JsonMap
) : ViewGroupInfo<ViewItemInfo>(), Controller by controller(json), Validatable by validatable(json),
    Accessible by accessible(json) {
    val minSelection: Int = json.optionalField<Int>("min_selection") ?: if (isRequired) 1 else 0
    val maxSelection: Int = json.optionalField<Int>("max_selection") ?: Int.MAX_VALUE

    override val children: List<ViewItemInfo> = listOf(ViewItemInfo(view))
}

internal class RadioInputControllerInfo(
    json: JsonMap
) : ViewGroupInfo<ViewItemInfo>(), Controller by controller(json), Validatable by validatable(json),
    Accessible by accessible(json) {
    val attributeName: AttributeName? = AttributeName.attributeNameFromJson(json)

    override val children: List<ViewItemInfo> = listOf(ViewItemInfo(view))
}

internal class ScoreControllerInfo(
    json: JsonMap
) : ViewGroupInfo<ViewItemInfo>(), Controller by controller(json), Validatable by validatable(json),
    Accessible by accessible(json) {
    val attributeName: AttributeName? = AttributeName.attributeNameFromJson(json)

    override val children: List<ViewItemInfo> = listOf(ViewItemInfo(view))
}

/** Loads the user's subscription lists and publishes them at `$subscriptions.current` for [view]. */
internal class SubscriptionsControllerInfo(
    json: JsonMap
) : ViewGroupInfo<ViewItemInfo>(), Controller by controller(json) {
    override val view: ViewInfo = viewInfoFromJson(json.requireField("view"))
    override val children: List<ViewItemInfo> = listOf(ViewItemInfo(view))
}

internal class VideoControllerInfo(
    json: JsonMap
) : ViewGroupInfo<ViewItemInfo>(), Controller by controller(json) {
    override val view: ViewInfo = viewInfoFromJson(json.requireField("view"))
    override val children: List<ViewItemInfo> = listOf(ViewItemInfo(view))

    val videoScope: List<String>? = json.optionalList("video_scope")?.map { it.optString() }
    val muteGroup: String? = json.optionalMap("mute_group")?.optionalField("identifier")
    val playGroup: String? = json.optionalMap("play_group")?.optionalField("identifier")
}
