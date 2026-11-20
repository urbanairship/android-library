/* Copyright Airship and Contributors */
package com.urbanairship.android.layout.util

import com.urbanairship.android.layout.info.DropdownInputInfo
import com.urbanairship.json.JsonValue

/** Built-in option lists a `dropdown_input` can name instead of listing its options inline. */
internal object DropdownOptionPresets {

    /** The options for a preset name, or `null` when the name is not bundled. */
    fun options(name: String): List<DropdownInputInfo.Option>? = when (name) {
        "us_states" -> usStates
        else -> null
    }

    /**
     * Postal abbreviation reported, full name shown: 50 states, DC, the five territories with USPS
     * codes, then the three armed-forces regions used in military addressing.
     */
    private val usStates: List<DropdownInputInfo.Option> = listOf(
        "AL" to "Alabama",
        "AK" to "Alaska",
        "AZ" to "Arizona",
        "AR" to "Arkansas",
        "CA" to "California",
        "CO" to "Colorado",
        "CT" to "Connecticut",
        "DE" to "Delaware",
        "FL" to "Florida",
        "GA" to "Georgia",
        "HI" to "Hawaii",
        "ID" to "Idaho",
        "IL" to "Illinois",
        "IN" to "Indiana",
        "IA" to "Iowa",
        "KS" to "Kansas",
        "KY" to "Kentucky",
        "LA" to "Louisiana",
        "ME" to "Maine",
        "MD" to "Maryland",
        "MA" to "Massachusetts",
        "MI" to "Michigan",
        "MN" to "Minnesota",
        "MS" to "Mississippi",
        "MO" to "Missouri",
        "MT" to "Montana",
        "NE" to "Nebraska",
        "NV" to "Nevada",
        "NH" to "New Hampshire",
        "NJ" to "New Jersey",
        "NM" to "New Mexico",
        "NY" to "New York",
        "NC" to "North Carolina",
        "ND" to "North Dakota",
        "OH" to "Ohio",
        "OK" to "Oklahoma",
        "OR" to "Oregon",
        "PA" to "Pennsylvania",
        "RI" to "Rhode Island",
        "SC" to "South Carolina",
        "SD" to "South Dakota",
        "TN" to "Tennessee",
        "TX" to "Texas",
        "UT" to "Utah",
        "VT" to "Vermont",
        "VA" to "Virginia",
        "WA" to "Washington",
        "WV" to "West Virginia",
        "WI" to "Wisconsin",
        "WY" to "Wyoming",
        "DC" to "District of Columbia",
        "AS" to "American Samoa",
        "GU" to "Guam",
        "MP" to "Northern Mariana Islands",
        "PR" to "Puerto Rico",
        "VI" to "U.S. Virgin Islands",
        "AA" to "Armed Forces Americas",
        "AE" to "Armed Forces Europe",
        "AP" to "Armed Forces Pacific",
    ).map { (code, name) -> DropdownInputInfo.Option(JsonValue.wrap(code), name) }
}
