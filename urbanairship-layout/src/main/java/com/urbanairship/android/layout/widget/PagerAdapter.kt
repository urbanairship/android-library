/* Copyright Airship and Contributors */
package com.urbanairship.android.layout.widget

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.core.view.ViewCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.urbanairship.android.layout.environment.ViewEnvironment
import com.urbanairship.android.layout.model.BaseModel
import com.urbanairship.android.layout.model.PagerModel
import com.urbanairship.android.layout.util.LayoutUtils

internal class PagerAdapter (
    private val pagerModel: PagerModel,
    private val viewEnvironment: ViewEnvironment
) : RecyclerView.Adapter<PagerAdapter.ViewHolder>() {

    private val items = mutableListOf<BaseModel<*, *, *>>()

    /**
     * Whether the pager takes its height from its pages. Each page then keeps its own height,
     * centred in the row, rather than filling it.
     */
    var hugsPages = false

    /** Lays out [holder]'s page to fill the row, or at its own height centred in it. */
    fun placePage(holder: ViewGroup) {
        val page = holder.getChildAt(0) ?: return
        page.layoutParams = pageLayoutParams()
    }

    private fun pageLayoutParams() = FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        if (hugsPages) ViewGroup.LayoutParams.WRAP_CONTENT else ViewGroup.LayoutParams.MATCH_PARENT,
        Gravity.CENTER_VERTICAL
    )

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        return ViewHolder(parent.context)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val model = getItemAtPosition(position)
        holder.container.id = pagerModel.getPageViewId(position)
        holder.bind(model, viewEnvironment, pageLayoutParams())
    }

    override fun onViewRecycled(holder: ViewHolder) {
        super.onViewRecycled(holder)
        holder.onRecycled()
    }

    override fun getItemCount(): Int {
        return items.size
    }

    override fun getItemViewType(position: Int): Int {
        return items[position].viewInfo.type.ordinal
    }

    fun getItemAtPosition(position: Int): BaseModel<*, *, *> {
        return items[position]
    }

    /**
     * Replaces the pages, animating what changed.
     *
     * @param items the pages, in order
     * @return `true` if the pages changed, `false` if they were already these
     */
    fun setItems(items: List<BaseModel<*, *, *>>): Boolean {
        if (this.items == items) {
            return false
        }

        val old = this.items.toList()
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize(): Int = old.size

            override fun getNewListSize(): Int = items.size

            override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
                old[oldItemPosition] === items[newItemPosition]

            override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
                old[oldItemPosition] === items[newItemPosition]
        })

        this.items.clear()
        this.items.addAll(items)
        diff.dispatchUpdatesTo(this)
        return true
    }

    class ViewHolder private constructor(
        internal val container: ViewGroup
    ) : RecyclerView.ViewHolder(container) {

        constructor(context: Context) : this(FrameLayout(context))

        fun bind(
            item: BaseModel<*, *, *>,
            viewEnvironment: ViewEnvironment,
            layoutParams: FrameLayout.LayoutParams
        ) {
            val view: View = item.createView(itemView.context, viewEnvironment, null)
            container.addView(view, layoutParams)

            // Register a listener, so we can request insets when the view is attached.
            LayoutUtils.doOnAttachToWindow(itemView, Runnable { ViewCompat.requestApplyInsets(itemView) })
        }

        fun onRecycled() = container.removeAllViews()
    }
}
