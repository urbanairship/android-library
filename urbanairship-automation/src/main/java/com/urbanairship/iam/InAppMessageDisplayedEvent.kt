/* Copyright Airship and Contributors */

package com.urbanairship.iam

import com.urbanairship.json.JsonValue

/**
 * An in-app message that became visible on screen.
 *
 * Emitted each time the message is shown, not once per display: a banner or Scene that returns
 * after the app is foregrounded, or an embedded view that scrolls back on screen, emits again.
 * Holdouts never emit, since nothing is shown.
 */
public class InAppMessageDisplayedEvent(
    /**
     * The schedule ID.
     */
    public val scheduleId: String,

    /**
     * The displayed message. Its custom key-value pairs are in [InAppMessage.extras].
     */
    public val message: InAppMessage,

    /**
     * The campaigns the message belongs to, as sent by Airship, including any categories.
     * `null` for app-defined messages and for messages that have none.
     */
    public val campaigns: JsonValue?
) {

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false

        other as InAppMessageDisplayedEvent

        if (scheduleId != other.scheduleId) return false
        if (message != other.message) return false
        if (campaigns != other.campaigns) return false

        return true
    }

    override fun hashCode(): Int {
        var result = scheduleId.hashCode()
        result = 31 * result + message.hashCode()
        result = 31 * result + (campaigns?.hashCode() ?: 0)
        return result
    }

    override fun toString(): String {
        return "InAppMessageDisplayedEvent(scheduleId='$scheduleId', message=$message, campaigns=$campaigns)"
    }
}
