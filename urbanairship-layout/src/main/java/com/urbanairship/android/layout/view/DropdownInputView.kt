/* Copyright Airship and Contributors */
package com.urbanairship.android.layout.view

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.view.ViewOutlineProvider
import androidx.core.content.res.use
import androidx.core.graphics.ColorUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.PopupWindow
import android.widget.TextView
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.isVisible
import com.urbanairship.android.layout.R
import com.urbanairship.android.layout.info.DropdownInputInfo
import com.urbanairship.android.layout.model.Background
import com.urbanairship.android.layout.model.DropdownInputModel
import com.urbanairship.android.layout.util.LayoutUtils
import com.urbanairship.android.layout.util.nameFormController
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
    private var popup: PopupWindow? = null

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
                info.nameFormController(
                    host = host,
                    id = host.id,
                    description = model.contentDescription(context),
                    fallback = null
                )
                // The selection is read after the name; with no name, the field's own text is read.
                info.contentDescription?.takeIf { it.isNotBlank() }?.let { name ->
                    val selection = selectedOption?.let { model.label(context, it) }
                    info.contentDescription = listOfNotNull(name, selection).joinToString(", ")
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
        val corner = popupCornerRadius()
        val list = ListView(context).apply {
            adapter = OptionsAdapter(rows)
            divider = null
            // Clip the rows to the rounded corners.
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, corner)
                }
            }
        }
        val window = PopupWindow(list, width, visibleRowsHeight(list)).apply {
            isFocusable = true
            isOutsideTouchable = true
            // A rounded surface with a soft shadow.
            setBackgroundDrawable(
                GradientDrawable().apply {
                    setColor(popupSurfaceColor())
                    cornerRadius = corner
                }
            )
            elevation = LayoutUtils.dpToPx(context, POPUP_ELEVATION_DP).toFloat()
            setOnDismissListener { popup = null }
        }
        list.setOnItemClickListener { _, _, position, _ ->
            model.select(rows[position])
            window.dismiss()
        }
        popup = window
        window.showAsDropDown(this, 0, LayoutUtils.dpToPx(context, 4))
    }

    /**
     * The height of the first few rows as they lay out at the field's width, so rows that wrap or
     * grow with the font size are not clipped. Longer lists scroll.
     */
    private fun visibleRowsHeight(list: ListView): Int {
        val adapter = list.adapter
        val widthSpec = MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY)
        val heightSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        var height = 0
        for (index in 0 until minOf(adapter.count, POPUP_MAX_ROWS)) {
            val row = adapter.getView(index, null, list)
            row.measure(widthSpec, heightSpec)
            height += row.measuredHeight
        }
        return height
    }

    private fun popupCornerRadius() = LayoutUtils.dpToPx(context, POPUP_CORNER_RADIUS_DP).toFloat()

    /**
     * The theme's window background color. Reading it as a styled color resolves a color selector
     * to its default color, and a theme without the attribute gets an opaque surface for the
     * current light or dark mode rather than a transparent popup.
     */
    private fun popupSurfaceColor(): Int {
        val isNight = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val fallback = if (isNight) Color.parseColor("#1C1B1F") else Color.WHITE
        return context.obtainStyledAttributes(intArrayOf(android.R.attr.colorBackground)).use {
            it.getColor(0, fallback)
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
                    // A soft tint of the text color highlights the selected row.
                    setBackgroundColor(ColorUtils.setAlphaComponent(appearance.color.resolve(context), SELECTED_ROW_ALPHA))
                    compoundDrawablesRelative[2]?.mutate()?.setTint(appearance.color.resolve(context))
                    compoundDrawablesRelative[2]?.setBounds(0, 0, textSize.toInt(), textSize.toInt())
                    setCompoundDrawablesRelative(null, null, compoundDrawablesRelative[2], null)
                }
            }
        }
    }

    override fun taps(): Flow<Unit> = clicksChannel.receiveAsFlow()

    private companion object {
        const val POPUP_CORNER_RADIUS_DP = 16
        const val POPUP_ELEVATION_DP = 4
        const val POPUP_MAX_ROWS = 6
        const val SELECTED_ROW_ALPHA = 30
    }
}
