/* Copyright Airship and Contributors */
package com.urbanairship.android.layout.view

import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.text.Editable
import android.text.method.ScrollingMovementMethod
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.widget.AdapterView
import android.widget.LinearLayout
import android.widget.Spinner
import androidx.appcompat.widget.AppCompatEditText
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.children
import androidx.core.view.isVisible
import com.urbanairship.android.layout.R
import com.urbanairship.android.layout.environment.ThomasState
import com.urbanairship.android.layout.info.TextInputInfo
import com.urbanairship.android.layout.model.Background
import com.urbanairship.android.layout.model.TextInputModel
import com.urbanairship.android.layout.property.FormInputType
import com.urbanairship.android.layout.util.LayoutUtils
import com.urbanairship.android.layout.util.ResourceUtils.spToPx
import com.urbanairship.android.layout.util.findLabelTextFor
import com.urbanairship.android.layout.util.isActionUp
import com.urbanairship.android.layout.util.textChanges
import com.urbanairship.android.layout.widget.TappableView
import com.urbanairship.android.layout.widget.drawInsideStroke
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.Channel.Factory.UNLIMITED
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow

internal class TextInputView(
    context: Context,
    private val model: TextInputModel
) : LinearLayout(context), BaseView, TappableView, EnvironmentConditionsSensitive {

    private val clicksChannel = Channel<Unit>(UNLIMITED)

    /** The SMS country picker's adapter, which applies its colors as it binds each row. */
    private var smsLocaleAdapter: SmsLocaleAdapter? = null
    private val input: AppCompatEditText by lazy { makeTextInput(model) }

    private val touchListener = OnTouchListener { v: View, event: MotionEvent ->
        // Enables nested scrolling of this text view so that overflow can be scrolled
        // when inside a scroll layout.
        v.parent.requestDisallowInterceptTouchEvent(true)
        if (event.isActionUp) {
            v.parent.requestDisallowInterceptTouchEvent(false)

            // Also send an event to the clicks channel, for TAP event handling.
            clicksChannel.trySend(Unit)
        }
        false
    }

    init {
        background = null
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL

        LayoutUtils.applyTextInputModel(input, model)

        // The EditText, not this wrapper, is what TalkBack focuses.
        model.contentDescription(context)?.ifBlank { null }?.let { description ->
            input.contentDescription = description
            ViewCompat.setAccessibilityDelegate(input, object : AccessibilityDelegateCompat() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfoCompat) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    // Beside a label, the description follows the field's text rather than replacing it.
                    if (host.findLabelTextFor(host.id) != null) {
                        info.contentDescription = null
                        info.tooltipText = description
                    }
                }
            })
        }

        model.listener = object : TextInputModel.Listener {
            override fun restoreValue(value: String) {
                if (input.text.isNullOrEmpty()) input.setText(value)
            }

            override fun setVisibility(visible: Boolean) {
                this@TextInputView.isVisible = visible
            }

            override fun setEnabled(enabled: Boolean) {
                this@TextInputView.isEnabled = enabled
                children.forEach { it.isEnabled = enabled }
            }

            override fun setBackground(old: Background?, new: Background) {
                LayoutUtils.updateBackground(this@TextInputView, old, new, fillInsideStroke = true)
                setTag(
                    R.id.ua_border_radii,
                    new.border?.radii { LayoutUtils.dpToPx(context, it).toFloat() }
                )
                invalidate()
            }

            override fun onStateUpdated(state: ThomasState) {
                val resolved = state.resolveOptional(
                    overrides = model.viewInfo.viewOverrides?.iconEnd,
                    default = model.viewInfo.iconEnd
                )

                val endDrawable = when (resolved) {
                    is TextInputInfo.IconEnd.Floating ->
                        resolved.icon.getDrawable(context, isEnabled)
                    else -> null
                }

                endDrawable?.let {
                    val size = spToPx(context, model.viewInfo.textAppearance.fontSize).toInt()
                    it.setBounds(0, 0, size, size)
                }

                // Relative, so the platform puts it at the trailing edge in either direction.
                input.setCompoundDrawablesRelative(null, null, endDrawable, null)
            }
        }

        setOnTouchListener(touchListener)

        if (model.viewInfo.inputType == FormInputType.SMS && model.viewInfo.smsLocales != null) {
            addView(
                makeLocalePicker(context, model),
                LayoutParams(WRAP_CONTENT, MATCH_PARENT))
            addView(input, LayoutParams(0, MATCH_PARENT, 1f))
        } else {
            addView(input, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        // The text and the end icon stop at the curve inside the stroke, as on iOS.
        drawInsideStroke(canvas) { super.dispatchDraw(canvas) }
    }

    internal fun textChanges() = input.textChanges()
    internal val text: Editable?
        get() = input.text

    /** Applies its text and hint colors again; its end icon resolves with every state update already. */
    override fun onEnvironmentConditionsChanged() {
        LayoutUtils.applyTextColor(input, model.viewInfo.textAppearance)
        model.viewInfo.textAppearance.hintColor?.let { input.setHintTextColor(it.resolve(context)) }
        smsLocaleAdapter?.notifyDataSetChanged()
    }

    private fun makeTextInput(model: TextInputModel): AppCompatEditText {
        val isSingleLine = model.viewInfo.inputType != FormInputType.TEXT_MULTILINE
        return SingleLineFittingEditText(context, isSingleLine).also {
            it.movementMethod = ScrollingMovementMethod()
            it.background = null
            it.clipToOutline = true
            it.id = model.editTextViewId
        }
    }

    private fun makeLocalePicker(
        context: Context,
        model: TextInputModel
    ): View {

        val adapter = SmsLocaleAdapter(
            context = context,
            locales = model.viewInfo.smsLocales ?: emptyList(),
            appearance = model.viewInfo.textAppearance.localePickerAppearance)
        smsLocaleAdapter = adapter

        return Spinner(context).apply {
            background = null
            setBackgroundColor(android.R.color.transparent)

            setAdapter(adapter)

            adapter.getPosition(model.selectedLocale)?.let(::setSelection)

            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p0: AdapterView<*>?, p1: View?, p2: Int, p3: Long) {
                    val locale = adapter.getItem(p2)
                    input.hint = model.viewInfo.hintText ?: locale.prefix
                    model.onNewLocale(locale)
                }

                override fun onNothingSelected(p0: AdapterView<*>?) { }
            }
        }
    }

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        outAttrs.imeOptions = outAttrs.imeOptions or
                (EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_FLAG_NO_EXTRACT_UI)
        return super.onCreateInputConnection(outAttrs)
    }

    override fun taps(): Flow<Unit> = clicksChannel.receiveAsFlow()
}

/**
 * An edit text whose vertical padding gives way before a single line of text would be cut off.
 *
 * A field shorter than its line plus the padding otherwise draws the line from the top and
 * clips its bottom, where iOS centres it.
 *
 * @param fitsSingleLine whether to shrink the padding; a multiline field scrolls instead.
 */
internal class SingleLineFittingEditText(
    context: Context,
    private val fitsSingleLine: Boolean
) : AppCompatEditText(context) {

    /** The vertical padding the field asks for, captured before any of it gives way. */
    private var fullVerticalPadding = -1

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        if (!fitsSingleLine || MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) return

        if (fullVerticalPadding < 0) fullVerticalPadding = paddingTop
        val room = MeasureSpec.getSize(heightMeasureSpec) - lineHeight
        val vertical = (room / 2).coerceIn(0, fullVerticalPadding)
        if (vertical == paddingTop && vertical == paddingBottom) return

        setPadding(paddingLeft, vertical, paddingRight, vertical)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    // TextView reports its cursor, which sits far outside a centred single-line field until the
    // text first scrolls to it, and arrow-key focus search then starts from there.
    override fun getFocusedRect(r: Rect) {
        if (fitsSingleLine) getDrawingRect(r) else super.getFocusedRect(r)
    }
}
