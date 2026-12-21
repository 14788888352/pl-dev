// SPDX-License-Identifier: GPL-3.0-or-later
// Adapted from WeKit 1970, e09e52aabbfbf8370c1b149371821c76258c6c5d.
package t.mma.hooks.items.groupbar

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.ContextWrapper
import android.view.MotionEvent
import android.view.ViewGroup
import t.mma.utils.HLog

/** The home drawer and conversation decoration share the installed filter, never another list. */
internal object ConversationGrouping {
    const val CAPSULE_HORIZONTAL_INSET_DP = 12
    const val CAPSULE_VERTICAL_INSET_DP = 6
    @Volatile private var runtime: GroupBarRuntime? = null

    @Synchronized fun bind(value: GroupBarRuntime) { runtime = value }
    @Synchronized fun unbind(value: GroupBarRuntime) { if (runtime === value) runtime = null }
    val usesFloatingTabs: Boolean get() = runtime?.floating == true

    fun adapterPositionSnapshot(adapter: Any, currentRawPosition: Int): AdapterPositionSnapshot? =
        runtime?.snapshot(adapter, currentRawPosition)

    fun shouldDeferHomeSidePanel(root: ViewGroup, event: MotionEvent): Boolean =
        runtime?.ownsPreviousEdge(root, event) == true

    fun showFloatingTabsRecommendation(context: Context) {
        val prefs = GroupBarStore.prefs(context)
        if (!prefs.getBoolean(GroupBarStore.ENABLE, false) || prefs.getInt(GroupBarStore.STYLE, 0) == 1) return
        val activity = generateSequence<Context>(context) { (it as? ContextWrapper)?.baseContext }
            .filterIsInstance<Activity>().firstOrNull() ?: return
        if (activity.isDestroyed || activity.isFinishing) return
        runCatching {
            AlertDialog.Builder(activity).setTitle("推荐使用浮动岛")
                .setMessage("已开启对话列表的美化布局，推荐将对话分组的标签样式切换为浮动岛，与列表更协调。是否切换？")
                .setPositiveButton("切换到浮动岛") { _, _ ->
                    prefs.edit().putInt(GroupBarStore.STYLE, 1).apply()
                }.setNegativeButton("取消", null).show()
        }.onFailure { HLog.e("[Hchat:GroupBar] 浮动岛推荐显示失败", it) }
    }
}
