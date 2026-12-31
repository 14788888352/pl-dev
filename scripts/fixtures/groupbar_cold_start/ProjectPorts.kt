package t.mma.hooks.items.groupbar

import android.content.Context
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.Composable

const val ALL_TAB_ID = "all"
data class ChatGroup(val id: String)
object GroupBarStore {
    const val ID = "groupbar"; const val ENABLE = "enabled"; const val STYLE = "style"
    const val PIN = "pin"; const val SWIPE = "swipe"; const val REMEMBER = "remember"; const val UNREAD = "unread"; const val OFFICIAL = "official"
    fun prefs(context: Context) = context.prefs
    fun load(context: Context) = listOf(ChatGroup(ALL_TAB_ID))
    fun reorder(context: Context, ids: List<String>) {}
}
internal object ConversationGrouping {
    var runtime: GroupBarRuntime? = null
    fun bind(value: GroupBarRuntime) { check(runtime == null); runtime = value }
    fun unbind(value: GroupBarRuntime) { if (runtime === value) runtime = null }
}
internal class GroupBarFilter(host: GroupBarHostProfile, hooks: GroupBarHooks, active: () -> Boolean,
                     groups: () -> List<ChatGroup>, changed: () -> Unit) {
    var selectedId = ALL_TAB_ID
    fun install() {}
    fun adapterPositionSnapshot(adapter: Any, raw: Int): Any? = null
    fun selectTab(id: String) { selectedId = id }
    fun setBindingEnabled(enabled: Boolean) {}
    fun attach(source: View) { attaches++ }
    fun detach(source: View) { detaches++ }
    fun preparePagingGroup(source: View, id: String, completed: (Boolean) -> Unit) {}
    fun cancelPreparation(source: View) {}
    fun commitPagingGroup(source: View, id: String) = id
    fun releasePagingFilter(source: View) {}
    fun reset() {}
    fun close() {}
    companion object { var attaches = 0; var detaches = 0 }
}
class ConversationGroupPagingProgress
class ConversationGroupTabs {
    var usesFloatingTabs = false
    val showUnreadState = androidx.compose.runtime.mutableStateOf(false)
    var countOfficialUnread = false
    val unreadRefreshVersion = kotlinx.coroutines.flow.MutableStateFlow(0L)
    @Composable fun ConversationTabs(sourceView: View, hasContentBehind: Boolean,
        pagingProgress: ConversationGroupPagingProgress?, onSortModeChanged: (Boolean) -> Unit,
        groups: List<ChatGroup>, selectedGroupId: String, containerColor: androidx.compose.ui.graphics.Color,
        monetSurface: androidx.compose.ui.graphics.Color?, onTabSelected: (String) -> Unit,
        onCreateGroup: () -> Unit, onEditGroup: (ChatGroup) -> Unit, onDeleteGroup: (ChatGroup) -> Unit,
        onBlockGroup: (ChatGroup) -> Unit, onReorder: suspend (List<String>) -> Unit) {}
}
class ConversationGroupTabsHost(host: GroupBarHostProfile, val source: ViewGroup, val compose: View, pinned: Boolean, overlap: (Boolean) -> Unit) {
    fun install() { installations++; live++; (source.parent as ViewGroup).addView(compose) }
    fun dispose() { disposals++; live--; compose.parent?.removeView(compose) }
    fun setPinned(value: Boolean) {}
    fun recentPageVisible() = false
    companion object { var installations = 0; var disposals = 0; var live = 0 }
}
class ConversationGroupSwipeSession(sourceView: ViewGroup, pager: ViewGroup, tabHost: ConversationGroupTabsHost,
    lifecycleOwner: t.mma.ui.miuix.EmbeddedComposeOwner, groupIds: () -> List<String>, selectedGroupId: () -> String,
    enabled: () -> Boolean, swipeEnabled: () -> Boolean, rememberScrollState: () -> Boolean, canStart: () -> Boolean,
    dispatchRecyclerScrolled: (View) -> Unit, prepareGroup: (String, (Boolean) -> Unit) -> Unit,
    cancelPreparation: () -> Unit, commitGroup: (String) -> Unit,
    onVisualState: (View?, ConversationGroupPagingProgress?) -> Unit, onFailure: () -> Unit) {
    fun ownsPreviousEdge(root: ViewGroup, event: android.view.MotionEvent) = false
    fun shouldDeferInterception(event: android.view.MotionEvent) = false
    fun beforeDispatch(event: android.view.MotionEvent) = false
    fun afterDispatch(event: android.view.MotionEvent, cancel: () -> Unit) = false
    fun onPagerViewportChanged() {}
    fun cancelImmediately() {}
    fun forgetScrollPositions() {}
    fun selectGroup(id: String, animate: Boolean) = false
    fun dispose() {}
}
