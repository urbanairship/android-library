/* Copyright Airship and Contributors */
package com.urbanairship.android.layout.view

import android.content.Context
import android.graphics.Canvas
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.ListPopupWindow
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.isVisible
import com.urbanairship.android.layout.R
import com.urbanairship.android.layout.info.DropdownInputInfo
import com.urbanairship.android.layout.model.Background
import com.urbanairship.android.layout.model.DropdownInputModel
import com.urbanairship.android.layout.util.LayoutUtils
import com.urbanairship.android.layout.util.ResourceUtils.spToPx
import com.urbanairship.android.layout.widget.TappableView
import com.urbanairship.android.layout.widget.drawInsideStroke
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.Channel.Factory.UNLIMITED
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow

/**
 * A field that shows the selected option, or the placeholder, and opens a list of the options
 * when tapped.
 */
internal class DropdownInputView(
    context: Context,
    private val model: DropdownInputModel
) : LinearLayout(context), BaseView, TappableView, EnvironmentConditionsSensitive {

    private val clicksChannel = Channel<Unit>(UNLIMITED)
    private val appearance = model.viewInfo.textAppearance

    private val textView = TextView(context).apply {
        includeFontPadding = false
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
        LayoutUtils.applyTextAppearance(this, appearance)
    }

    private val chevron = ImageView(context).apply {
        setImageResource(R.drawable.ua_layout_ic_chevron_up_down)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        scaleType = ImageView.ScaleType.FIT_CENTER
    }

    private var selectedOption: DropdownInputInfo.Option? = null
    private var popup: ListPopupWindow? = null

    init {
        background = null
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL

        val padding = LayoutUtils.dpToPx(context, 8)
        setPadding(padding, 0, padding, 0)

        addView(textView, LayoutParams(0, WRAP_CONTENT, 1f))
        val iconSize = spToPx(context, appearance.fontSize).toInt()
        addView(chevron, LayoutParams(iconSize, iconSize).apply {
            marginStart = LayoutUtils.dpToPx(context, 8)
        })

        isFocusable = true
        isClickable = true
        setOnClickListener {
            clicksChannel.trySend(Unit)
            showOptions()
        }

        // Announced as a drop down, named by the description or the label for it, with the
        // selection as its value.
        ViewCompat.setAccessibilityDelegate(this, object : AccessibilityDelegateCompat() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfoCompat) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = android.widget.Spinner::class.java.name
                model.contentDescription(context)?.ifBlank { null }?.let {
                    info.text = listOfNotNull(it, selectedOption?.let { o -> model.label(context, o) })
                        .joinToString(", ")
                }
            }
        })

        model.listener = object : DropdownInputModel.Listener {
            override fun setSelected(option: DropdownInputInfo.Option?) = this@DropdownInputView.setSelected(option)

            override fun setVisibility(visible: Boolean) {
                this@DropdownInputView.isVisible = visible
            }

            override fun setEnabled(enabled: Boolean) {
                this@DropdownInputView.isEnabled = enabled
                alpha = if (enabled) 1f else 0.5f
            }

            override fun setBackground(old: Background?, new: Background) {
                LayoutUtils.updateBackground(this@DropdownInputView, old, new, fillInsideStroke = true)
                setTag(
                    R.id.ua_border_radii,
                    new.border?.radii { LayoutUtils.dpToPx(context, it).toFloat() }
                )
                invalidate()
            }
        }

        setSelected(model.selectedOption)
    }

    override fun dispatchDraw(canvas: Canvas) {
        drawInsideStroke(canvas) { super.dispatchDraw(canvas) }
    }

    override fun onDetachedFromWindow() {
        popup?.dismiss()
        popup = null
        super.onDetachedFromWindow()
    }

    fun setSelected(option: DropdownInputInfo.Option?) {
        selectedOption = option
        val text = option?.let { model.label(context, it) } ?: model.viewInfo.placeholder.orEmpty()
        textView.text = text
        applyColors()
    }

    /** The placeholder reads in its own color until an option is chosen. */
    private fun applyColors() {
        val hint = appearance.hintColor
        if (selectedOption == null && hint != null) {
            textView.setTextColor(hint.resolve(context))
            chevron.setColorFilter(hint.resolve(context))
        } else {
            LayoutUtils.applyTextColor(textView, appearance)
            chevron.setColorFilter(appearance.color.resolve(context))
        }
    }

    override fun onEnvironmentConditionsChanged() = applyColors()

    private fun showOptions() {
        if (!isEnabled) return

        val rows = buildList<DropdownInputInfo.Option?> {
            if (model.showsPlaceholderRow) add(null)
            addAll(model.options)
        }
        if (rows.isEmpty()) return

        popup?.dismiss()
        popup = ListPopupWindow(context).apply {
            anchorView = this@DropdownInputView
            width = this@DropdownInputView.width
            isModal = true
            setAdapter(OptionsAdapter(rows))
            setOnItemClickListener { _, _, position, _ ->
                model.select(rows[position])
                dismiss()
            }
            setOnDismissListener { popup = null }
            show()
        }
    }

    private inner class OptionsAdapter(private val rows: List<DropdownInputInfo.Option?>) : BaseAdapter() {
        override fun getCount() = rows.size
        override fun getItem(position: Int) = rows[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val option = rows[position]
            val isSelected = option == selectedOption
            val padding = LayoutUtils.dpToPx(context, 12)

            return TextView(context).apply {
                // A row for the placeholder clears the answer.
                text = option?.let { model.label(context, it) } ?: model.viewInfo.placeholder.orEmpty()
                LayoutUtils.applyTextAppearance(this, appearance)
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                minHeight = LayoutUtils.dpToPx(context, 48)
                setPadding(padding, padding / 2, padding, padding / 2)
                if (option == null) appearance.hintColor?.let { setTextColor(it.resolve(context)) }
                // A check marks the selected row.
                setCompoundDrawablesRelativeWithIntrinsicBounds(
                    0, 0, if (isSelected) R.drawable.ua_layout_ic_check else 0, 0
                )
                compoundDrawablePadding = padding
                if (isSelected) {
                    compoundDrawablesRelative[2]?.mutate()?.setTint(appearance.color.resolve(context))
                    compoundDrawablesRelative[2]?.setBounds(0, 0, textSize.toInt(), textSize.toInt())
                    setCompoundDrawablesRelative(null, null, compoundDrawablesRelative[2], null)
                }
            }
        }
    }

    override fun taps(): Flow<Unit> = clicksChannel.receiveAsFlow()
}
