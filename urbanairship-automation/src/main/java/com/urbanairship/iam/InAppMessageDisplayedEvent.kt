/* Copyright Airship and Contributors */

package com.urbanairship.iam

import com.urbanairship.json.JsonValue

/**
 * An in-app message that became visible on screen.
 *
 * Emitted every time the message becomes visible, for any reason, not once per display, so it
 * does not count impressions. Holdouts never emit, since nothing is shown.
 */
public class InAppMessageDisplayedEvent internal constructor(
    /**
     * The schedule ID.
     */
    public val scheduleId: String,

    /**
     * The message as scheduled. Its custom key-value pairs are in [InAppMessage.extras].
     *
     * Its display content is from before [InAppMessageContentExtender] runs, so it may differ
     * from what was rendered.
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
