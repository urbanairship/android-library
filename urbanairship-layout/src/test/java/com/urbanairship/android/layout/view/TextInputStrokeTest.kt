/* Copyright Airship and Contributors */
package com.urbanairship.android.layout.view

import android.content.Context
import android.view.View.MeasureSpec
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
public class TextInputStrokeTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    public fun testASingleLineIsNotCutOffInAShortField() {
        val field = SingleLineFittingEditText(context, fitsSingleLine = true).apply {
            textSize = 16f
            setPadding(PADDING, PADDING, PADDING, PADDING)
        }
        val height = field.lineHeight + PADDING
        field.measure(
            MeasureSpec.makeMeasureSpec(BOX, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY)
        )

        assertEquals(PADDING / 2, field.paddingTop)
        assertEquals(PADDING / 2, field.paddingBottom)
        assertEquals(PADDING, field.paddingLeft)
    }

    @Test
    public fun testATallFieldKeepsItsPadding() {
        val field = SingleLineFittingEditText(context, fitsSingleLine = true).apply {
            textSize = 16f
            setPadding(PADDING, PADDING, PADDING, PADDING)
        }
        field.measure(
            MeasureSpec.makeMeasureSpec(BOX, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(BOX, MeasureSpec.EXACTLY)
        )

        assertEquals(PADDING, field.paddingTop)
    }

    private companion object {
        private const val BOX = 100
        private const val PADDING = 10
    }
}
