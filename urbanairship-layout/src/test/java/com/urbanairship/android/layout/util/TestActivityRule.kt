/* Copyright Airship and Contributors */
package com.urbanairship.android.layout.util

import android.app.Activity
import org.junit.rules.ExternalResource
import org.robolectric.Robolectric
import org.robolectric.android.controller.ActivityController

/**
 * Starts Activities for a test and destroys them when it ends.
 *
 * Robolectric keeps an Activity a test leaves running, with its window, views and theme, until the
 * next test in the same sandbox. A test JVM keeps a sandbox per SDK level and graphics mode, so
 * Activities left running in each add up across the suite until it runs out of heap.
 */
internal class TestActivityRule : ExternalResource() {

    private val started = mutableListOf<ActivityController<out Activity>>()

    /**
     * Returns a resumed, visible Activity of [type].
     *
     * @param type the Activity class.
     * @param beforeCreate runs on the Activity before it is created, e.g. to set its theme.
     * @return the Activity.
     */
    fun <T : Activity> start(type: Class<T>, beforeCreate: (T) -> Unit = {}): T {
        val controller = Robolectric.buildActivity(type)
        started += controller
        beforeCreate(controller.get())
        return controller.setup().get()
    }

    /** Returns a resumed, visible [Activity]; see [start]. */
    fun start(beforeCreate: (Activity) -> Unit = {}): Activity = start(Activity::class.java, beforeCreate)

    override fun after() {
        started.asReversed().forEach { it.close() }
        started.clear()
    }
}
