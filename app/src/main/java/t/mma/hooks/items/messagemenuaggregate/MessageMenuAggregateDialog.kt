package t.mma.hooks.items.messagemenuaggregate

import android.app.Activity
import android.app.AlertDialog
import android.view.Gravity
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.TextView
import t.mma.hooks.api.message.SingleMessageMenuAggregateApi
import kotlin.math.roundToInt

/** A native scrolling choice list; no module resources are loaded through the host context. */
internal object MessageMenuAggregateDialog {
    fun show(activity: Activity, actions: List<MenuItem>, onDismiss: (MenuItem?) -> Unit): AutoCloseable {
        var selected: MenuItem? = null
        val adapter = object : BaseAdapter() {
            override fun getCount() = actions.size
            override fun getItem(position: Int) = actions[position]
            override fun getItemId(position: Int) = getItem(position).itemId.toLong()
            override fun areAllItemsEnabled() = false
            override fun isEnabled(position: Int) = getItem(position).isEnabled

            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val item = getItem(position)
                val context = parent.context
                fun dp(value: Int) = (value * context.resources.displayMetrics.density).roundToInt()
                val label = convertView as? TextView ?: TextView(context).apply {
                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                    textSize = 17f
                    minHeight = dp(52)
                    setPaddingRelative(dp(24), dp(12), dp(24), dp(12))
                    compoundDrawablePadding = dp(16)
                }
                label.text = item.title
                label.isEnabled = item.isEnabled
                label.alpha = if (label.isEnabled) 1f else 0.45f
                // Some host icons come from raw resources and cannot be decoded by getIcon().
                val icon = runCatching { item.icon }.getOrNull()
                    ?: context.getDrawable(android.R.drawable.ic_menu_manage)
                val drawable = icon?.constantState?.newDrawable(context.resources)?.mutate() ?: icon
                drawable?.setBounds(0, 0, dp(24), dp(24))
                label.setCompoundDrawablesRelative(drawable, null, null, null)
                return label
            }
        }
        val dialog = AlertDialog.Builder(activity)
            .setTitle(SingleMessageMenuAggregateApi.GROUP_TITLE)
            .setAdapter(adapter) { window, index ->
                if (adapter.isEnabled(index)) selected = adapter.getItem(index)
                window.dismiss()
            }
            .setNegativeButton("关闭", null)
            .setOnDismissListener { onDismiss(selected) }
            .show()
        return AutoCloseable {
            dialog.setOnDismissListener(null)
            dialog.dismiss()
        }
    }
}
