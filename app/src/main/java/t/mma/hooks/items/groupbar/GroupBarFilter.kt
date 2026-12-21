// SPDX-License-Identifier: GPL-3.0-or-later
// Adapted from WeKit 1970, e09e52aabbfbf8370c1b149371821c76258c6c5d.
package t.mma.hooks.items.groupbar

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.HeaderViewListAdapter
import android.widget.ListView
import androidx.core.view.OneShotPreDrawListener
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import t.mma.hooks.api.conversation.ConversationListViewBridge
import t.mma.utils.HLog
import t.mma.utils.KavaReflector

internal data class AdapterPositionSnapshot(
    val visiblePosition: Int,
    val itemCount: Int,
    val currentRawPosition: Int,
    val previousRawPosition: Int?,
    val nextRawPosition: Int?,
)

/** A preview belongs to a single list. It may never change the committed home filter. */
internal class GroupBarFilter(
    private val host: GroupBarHostProfile,
    private val hooks: GroupBarHooks,
    private val running: () -> Boolean,
    private val groups: () -> List<ChatGroup>,
    private val refreshOtherLists: () -> Unit,
) {
    private val isActive get() = running()
    private val activeId get() = activeFilter.group.id
    private fun groupById(id: String) = groups().firstOrNull { it.id == id }
    private fun getGroupMembers(group: ChatGroup) = GroupMembers.resolve(group)
    private fun isOfficialConversation(username: String) = GroupMembers.isOfficial(username)
    private fun refreshConversations() {
        refreshRecyclerData()
        refreshOtherLists()
    }

    fun attach(source: View) {
        val adapter = host.adapter(source) ?: return
        if (source is ListView) {
            if (source.onItemClickListener != null) hookListViewFooterClicks(source)
        } else if (host.recyclerAdapter.isInstance(adapter)) captureRecyclerList(adapter)
    }

    fun detach(source: View) {
        releasePagingFilter(source)
        cancelPreparation(source)
        val adapter = host.adapter(source) ?: return
        synchronized(adapterCaches) { adapterCaches.remove(adapter) }
        if (host.recyclerAdapter.isInstance(adapter)) recyclerLists.remove(host.mvvmList.get(adapter))
    }

    fun cancelPreparation(source: View) {
        pagingRequest?.takeIf { it.source === source }?.let { finishPagingRequest(it, false) }
    }

    fun reset() {
        val changed = !isAllTab(activeId) || pagingRequest != null
        activeFilter = GroupFilter(allTab(), emptySet())
        synchronized(pagingFilters) { pagingFilters.clear() }
        pagingRequest?.let { finishPagingRequest(it, false) }
        clearAdapterCaches()
        if (changed) refreshConversations()
    }

    private fun Method.hookBefore(priority: Int = 50, body: GroupBarHooks.Callback) =
        hooks.before(this, priority, body)
    private fun Method.hookAfter(priority: Int = 50, body: GroupBarHooks.Callback) =
        hooks.after(this, priority, body)
    private fun isAllTab(id: String?): Boolean = id == ALL_TAB_ID

    private fun allTab(): ChatGroup = ChatGroup(id = ALL_TAB_ID)

    private data class GroupFilter(val group: ChatGroup, val members: Set<String>)

    @Volatile
    private var activeFilter = GroupFilter(allTab(), emptySet())

    val selectedId get() = activeId

    private class PagingFilter(val source: WeakReference<View>, val filter: GroupFilter)
    private val pagingFilters = WeakHashMap<Any, PagingFilter>()

    private fun filterFor(owner: Any): GroupFilter = synchronized(pagingFilters) {
        pagingFilters[owner]?.filter ?: activeFilter
    }

    private fun installPagingFilter(request: PagingRequest) {
        val scoped = PagingFilter(WeakReference(request.source), request.filter)
        synchronized(pagingFilters) {
            pagingFilters[request.adapter] = scoped
            request.list?.let { pagingFilters[it] = scoped }
            request.dataSource?.let { pagingFilters[it] = scoped }
        }
        synchronized(adapterCaches) { adapterCaches.remove(request.adapter) }
    }

    fun commitPagingGroup(source: View, groupId: String): String {
        val filter = synchronized(pagingFilters) {
            pagingFilters.values.firstOrNull { it.source.get() === source }?.filter
        }?.takeIf { it.group.id == groupId } ?: groupFilter(groupId)
        activeFilter = filter
        return filter.group.id
    }

    fun releasePagingFilter(source: View) {
        synchronized(pagingFilters) {
            pagingFilters.entries.removeAll { it.value.source.get() === source }
        }
        // Releasing a visual after resize may happen again while the original group is restoring.
        // Cancel only an uncommitted candidate here; the restore must be allowed to finish.
        pagingRequest?.takeIf { it.source === source && it.filter.group.id != activeFilter.group.id }
            ?.let { finishPagingRequest(it, false) }
    }

    private data class AdapterCache(
        val visiblePositions: List<Int>,
        val rawToVisible: IntArray,
    )
    private data class AdapterMethods(
        val getCount: Method,
        val getItem: Method,
        val getView: Method,
    )
    private data class AdapterItemFields(
        val username: Field?,
        val unreadCounts: List<Field>,
    )

    private val adapterCaches = WeakHashMap<Any, AdapterCache>()
    private var adapterMethods: List<AdapterMethods> = emptyList()
    private val hookedListClickMethods = mutableSetOf<Method>()
    private val adapterSnapshotReader = ConversationAdapterSnapshotReader()
    private val adapterItemFields = ConcurrentHashMap<Class<*>, AdapterItemFields>()
    private val snapshotFailuresLogged = ConcurrentHashMap.newKeySet<Class<*>>()
    private val bindingAdapter = ThreadLocal<Any?>()
    private val recyclerLists = Collections.synchronizedSet(
        Collections.newSetFromMap(WeakHashMap<Any, Boolean>()),
    )
    private val hookedRecyclerAppliedMethods = mutableSetOf<Method>()
    private val releaseGetView = mutableListOf<() -> Unit>()
    @Volatile private var bindingEnabled = false
    private val pagingHandler by lazy { Handler(Looper.getMainLooper()) }
    private val pagingQueryRequest = ThreadLocal<PagingRequest?>()
    @SuppressLint("StaticFieldLeak")
    @Volatile
    private var pagingRequest: PagingRequest? = null

    private class PagingRequest(
        val source: View,
        val adapter: Any,
        val filter: GroupFilter,
        val list: Any?,
        val dataSource: Any?,
        val loadCounter: AtomicInteger?,
        val completed: (Boolean) -> Unit,
    ) {
        val deadline = SystemClock.uptimeMillis() + 8_000L
        @Volatile var issued = false
        @Volatile var loadId = 0
        @Volatile var expectedNames: Set<String>? = null
        @Volatile var queryCompletedAt = 0L
        var lastIssuedAt = 0L
        var applied = false
        var layoutListener: OneShotPreDrawListener? = null
        var retry: Runnable? = null
    }

    fun install() {
        adapterMethods = listOf(AdapterMethods(host.getCount, host.getItem, host.getView))
        adapterMethods.forEach { methods ->
            methods.getCount.hookAfter {
                val adapter = thisObject
                if (throwable != null || isAllTab(filterFor(adapter).group.id)) return@hookAfter
                // The inherited count method is also called by unrelated adapters.
                if (!methods.getView.declaringClass.isInstance(adapter)) return@hookAfter
                val boundCache = if (bindingAdapter.get() === adapter) {
                    synchronized(adapterCaches) { adapterCaches[adapter] }
                } else {
                    null
                }
                if (boundCache != null) {
                    result = boundCache.visiblePositions.size
                    return@hookAfter
                }
                rebuildAdapterCache(adapter, result as Int)?.let { result = it.visiblePositions.size }
            }
        }

        hookRecyclerDataSource()
    }

    fun close() {
        setBindingEnabled(false)
        bindingAdapter.remove()
    }

    @Synchronized fun setBindingEnabled(value: Boolean) {
        if (bindingEnabled == value) return
        bindingEnabled = value
        if (!value) {
            releaseGetView.asReversed().forEach { release -> runCatching { release() } }
            releaseGetView.clear()
            bindingAdapter.remove()
            return
        }
        adapterMethods.forEach { methods ->
            releaseGetView += ConversationListViewBridge.subscribe(
                methods.getView,
                filter = true,
                before = before@{ param ->
                    val adapter = param.thisObject
                    if (!isActive || isAllTab(filterFor(adapter).group.id)) return@before
                    val position = param.args[0] as Int
                    val cache = synchronized(adapterCaches) { adapterCaches[adapter] } ?: return@before
                    bindingAdapter.set(adapter)
                    if (position in cache.visiblePositions.indices) param.args[0] = cache.visiblePositions[position]
                },
                after = after@{ param ->
                    if (bindingAdapter.get() === param.thisObject) bindingAdapter.remove()
                },
            )
        }
    }

    private fun hookListViewFooterClicks(listView: ListView) {
        val clickMethod = KavaReflector.findMethodRecursive(
            listView.onItemClickListener?.javaClass, "onItemClick", AdapterView::class.java,
            View::class.java, Integer.TYPE, java.lang.Long.TYPE,
        ) ?: return
        if (clickMethod in hookedListClickMethods) return
        clickMethod.hookBefore {
            val clickedListView = args[0] as? ListView ?: return@hookBefore
            val adapter = clickedListView.adapter as? HeaderViewListAdapter ?: return@hookBefore
            if (isAllTab(filterFor(adapter.wrappedAdapter).group.id)) return@hookBefore
            if (adapterMethods.none { it.getView.declaringClass.isInstance(adapter.wrappedAdapter) }) {
                return@hookBefore
            }

            // Filtering moves the empty footer into the raw conversation index range. Stop its
            // click before WeChat pairs that tagless view with a real conversation. Host row
            // callbacks may pass raw positions, so locate the clicked view in the visible list.
            val position = clickedListView.getPositionForView(args[1] as View)
            if (position >= adapter.headersCount &&
                adapter.getItemViewType(position) == AdapterView.ITEM_VIEW_TYPE_HEADER_OR_FOOTER
            ) {
                result = null
            }
        }
        hookedListClickMethods += clickMethod
    }

    private fun hookRecyclerDataSource() {
        host.queryPage.hookBefore {
            val request = pagingRequest
            pagingQueryRequest.set(request?.takeIf {
                it.issued && it.dataSource === thisObject && it.loadCounter!!.get() == it.loadId
            })
        }
        host.queryPage.hookAfter {
            val request = pagingQueryRequest.get()
            pagingQueryRequest.remove()
            if (!host.recyclerSource.isInstance(thisObject)) return@hookAfter
            if (throwable != null) {
                request?.let { pagingHandler.post { finishPagingRequest(it, false) } }
                return@hookAfter
            }
            val page = result ?: return@hookAfter
            @Suppress("UNCHECKED_CAST")
            val rows = host.pageItems.get(page) as MutableList<Any>
            filterRecyclerRows(rows, filterFor(thisObject))
            if (request != null && pagingRequest === request && filterFor(request.adapter) === request.filter &&
                request.loadCounter!!.get() == request.loadId
            ) {
                request.expectedNames = rows.asSequence().filter { host.recyclerRow.isInstance(it) }
                    .map { adapterItemUsername(host.rowConversation.get(it))!! }.toSet()
                request.queryCompletedAt = SystemClock.uptimeMillis()
            }
        }

        KavaReflector.declaredConstructors(host.recyclerAdapter).forEach { constructor ->
            hooks.after(constructor) { captureRecyclerList(thisObject) }
        }
        // Filter the actor snapshot before emitToUI diffs it against the UI list. Filtering only the
        // submitted rows would leave the precomputed diff describing unfiltered positions, which
        // RecyclerView applies to the filtered rows (ghost rows, then an inconsistency crash).
        host.emitToUi.hookBefore {
            if (!recyclerLists.contains(thisObject)) return@hookBefore
            @Suppress("UNCHECKED_CAST")
            val rows = host.actorItems.get(thisObject) as MutableList<Any>
            filterRecyclerRows(rows, filterFor(thisObject))
        }
    }

    private fun captureRecyclerList(adapter: Any) {
        recyclerLists.add(host.mvvmList.get(adapter)!!)
        val applied = host.applied
        if (synchronized(hookedRecyclerAppliedMethods) { hookedRecyclerAppliedMethods.add(applied) }) {
            // This adapter callback only runs after ConcurrentMvvmList accepted the pending data.
            // A rejected stale submitUIChange returns before it, including when the group is empty.
            applied.hookAfter {
                if (throwable != null) return@hookAfter
                val request = pagingRequest ?: return@hookAfter
                if (thisObject !== request.adapter || !request.issued ||
                    filterFor(request.adapter) !== request.filter || request.loadCounter!!.get() != request.loadId
                ) return@hookAfter
                val expected = request.expectedNames ?: return@hookAfter
                @Suppress("UNCHECKED_CAST")
                val rows = host.pendingItems.get(args[0]) as List<Any>
                val conversations = rows.filter { host.recyclerRow.isInstance(it) }
                    .map { host.rowConversation.get(it)!! }
                val actual = conversations.map { adapterItemUsername(it)!! }.toSet()
                // The host may merge messages that arrived after the query. Accept those additions
                // only inside the intended group, and require the freshly queried rows to be present.
                if (!actual.containsAll(expected) || conversations.any { !adapterItemMatches(it, request.filter) }) {
                    return@hookAfter
                }
                request.applied = true
                awaitPagingLayout(request)
            }
        }
    }

    private fun filterRecyclerRows(rows: MutableList<Any>, filter: GroupFilter) {
        if (isAllTab(filter.group.id)) return
        rows.removeAll { row ->
            host.recyclerRow.isInstance(row) &&
                !adapterItemMatches(host.rowConversation.get(row), filter)
        }
    }

    private fun refreshRecyclerData(): Boolean {
        val lists = synchronized(recyclerLists) { recyclerLists.toList() }
        if (lists.isEmpty()) return false
        for (list in lists) {
            host.refreshAll.invoke(null, list, null, 1, null)
        }
        return true
    }

    private fun rebuildAdapterCache(adapter: Any, rawCount: Int): AdapterCache? {
        synchronized(adapterCaches) {
            // Never let a failed refresh leave an index built for an older backing dataset.
            adapterCaches.remove(adapter)
            val filter = filterFor(adapter)
            val methods = adapterMethods(adapter)
            val items: List<Any?>? = runCatching {
                adapterSnapshotReader.read(adapter, rawCount) { index ->
                    methods.getItem.invoke(adapter, index)
                }
            }.getOrElse { error ->
                if (snapshotFailuresLogged.add(adapter.javaClass)) {
                    HLog.e("[Hchat:GroupBar] adapter filter snapshot probe failed for ${adapter.javaClass.name}", error)
                }
                return null
            }
            if (items == null) {
                if (snapshotFailuresLogged.add(adapter.javaClass)) {
                    HLog.w("[Hchat:GroupBar] adapter filter backing list unresolved for ${adapter.javaClass.name}")
                }
                adapterCaches.remove(adapter)
                return null
            }
            val visible = runCatching {
                items.mapIndexedNotNull { index, item ->
                    if (adapterItemMatches(item, filter)) index else null
                }
            }.getOrElse { error ->
                if (snapshotFailuresLogged.add(adapter.javaClass)) {
                    HLog.e("[Hchat:GroupBar] adapter filter snapshot failed for ${adapter.javaClass.name}", error)
                }
                adapterCaches.remove(adapter)
                return null
            }
            val rawToVisible = IntArray(rawCount) { -1 }
            visible.forEachIndexed { visiblePosition, rawPosition ->
                if (rawPosition in rawToVisible.indices) rawToVisible[rawPosition] = visiblePosition
            }
            return AdapterCache(visible, rawToVisible).also { adapterCaches[adapter] = it }
        }
    }

    fun adapterPositionSnapshot(
        adapter: Any,
        currentRawPosition: Int,
    ): AdapterPositionSnapshot? = synchronized(adapterCaches) {
        val cache = adapterCaches[adapter] ?: return@synchronized null
        val visiblePosition = cache.rawToVisible.getOrNull(currentRawPosition) ?: return@synchronized null
        if (visiblePosition < 0) return@synchronized null
        AdapterPositionSnapshot(
            visiblePosition = visiblePosition,
            itemCount = cache.visiblePositions.size,
            currentRawPosition = currentRawPosition,
            previousRawPosition = cache.visiblePositions.getOrNull(visiblePosition - 1),
            nextRawPosition = cache.visiblePositions.getOrNull(visiblePosition + 1),
        )
    }

    private fun clearAdapterCaches() {
        synchronized(adapterCaches) { adapterCaches.clear() }
    }

    private fun adapterMethods(adapter: Any): AdapterMethods =
        adapterMethods.first { it.getView.declaringClass.isInstance(adapter) }

    private fun adapterItemMatches(item: Any?, filter: GroupFilter): Boolean {
        val group = filter.group
        if (isAllTab(group.id)) return true
        val username = adapterItemUsername(item) ?: return false
        if (t.mma.hooks.items.conversationgroup.ConversationGroupRuntime.isVirtualTalker(username)) return false
        return when (group.type) {
            GroupType.PRESET_UNREAD -> adapterItemUnread(item) > 0
            GroupType.PRESET_GROUPS -> username.endsWith("@chatroom")
            GroupType.PRESET_FRIENDS -> !username.endsWith("@chatroom") && !isOfficialConversation(username)
            GroupType.MANUAL, GroupType.SQL -> filter.members.contains(username)
            GroupType.PRESET_OFFICIALS -> isOfficialConversation(username)
        }
    }

    private fun adapterItemUsername(item: Any?): String? {
        if (item == null) return null
        if (item is Map<*, *>) return item["username"]?.toString()
        return itemFields(item).username?.get(item) as? String
    }

    private fun adapterItemUnread(item: Any?): Int {
        if (item == null) return 0
        if (item is Map<*, *>) {
            return listOf("field_unReadCount", "unReadCount", "field_unReadMuteCount", "unReadMuteCount")
                .sumOf { (item[it] as? Number)?.toInt() ?: 0 }
        }
        return itemFields(item).unreadCounts.sumOf { (it.get(item) as? Number)?.toInt() ?: 0 }
    }

    private fun itemFields(item: Any): AdapterItemFields =
        adapterItemFields.getOrPut(item.javaClass) {
            val fields = generateSequence(item.javaClass as Class<*>?) { it.superclass }
                .takeWhile { it != Any::class.java }
                .flatMap { KavaReflector.declaredFields(it).asSequence() }
                .toList()
            AdapterItemFields(
                username = fields.firstOrNull { it.name == "field_username" || it.name == "username" },
                unreadCounts = fields.filter {
                    it.name == "field_unReadCount" || it.name == "unReadCount" ||
                        it.name == "field_unReadMuteCount" || it.name == "unReadMuteCount"
                },
            )
        }
    private fun groupFilter(groupId: String?): GroupFilter {
        val group = if (groupId == null || isAllTab(groupId)) allTab()
            else groupById(groupId) ?: allTab()
        val members = when (group.type) {
            GroupType.MANUAL, GroupType.SQL -> getGroupMembers(group).toSet()
            else -> emptySet()
        }
        return GroupFilter(group, members)
    }

    fun selectTab(groupId: String?) {
        activeFilter = groupFilter(groupId)
        clearAdapterCaches()
        refreshConversations()
    }

    fun preparePagingGroup(source: View, groupId: String, completed: (Boolean) -> Unit) {
        check(pagingRequest == null) { "conversation group preparations must be serialized" }
        if (!isActive) {
            completed(true)
            return
        }
        // Cancelling restores the exact committed filter, including manual/SQL membership.
        // A preview never replaces the global selection seen by a newly created MainUI.
        val filter = activeFilter.takeIf { it.group.id == groupId } ?: groupFilter(groupId)
        if (filter.group.id != groupId) {
            completed(false)
            return
        }
        val adapter = if (source is ListView) {
            val installed = source.adapter
            (installed as? HeaderViewListAdapter)?.wrappedAdapter ?: installed
        } else {
            host.adapter(source)
        }
        if (adapter == null) {
            completed(false)
            return
        }
        val list = if (source is ListView) null else host.mvvmList.get(adapter)!!
        val dataSource = if (list == null) null else host.dataSource.get(adapter)
        if (list != null) check(host.recyclerSource.isInstance(dataSource))
        val counter = list?.let { host.loadCounter.get(it) as AtomicInteger }
        val request = PagingRequest(source, adapter, filter, list, dataSource, counter, completed)
        val retry = object : Runnable {
            override fun run() {
                if (pagingRequest !== request) return
                try {
                    val now = SystemClock.uptimeMillis()
                    if (now >= request.deadline || !isActive) {
                        HLog.w("[Hchat:GroupBar] conversation group page preparation timed out or stopped: $groupId")
                        finishPagingRequest(request, false)
                        return
                    }
                    if (request.list != null && !request.applied) {
                        val loading = host.loading.getBoolean(request.list)
                        val counterChanged = request.issued && request.loadCounter!!.get() != request.loadId
                        val completedWithoutApply = request.source.windowVisibility == View.VISIBLE &&
                            request.queryCompletedAt > 0L && now - request.queryCompletedAt > 500L
                        val startWasIgnored = request.issued && request.expectedNames == null && now - request.lastIssuedAt > 250L
                        if (!loading && (!request.issued || counterChanged || completedWithoutApply || startWasIgnored)) {
                            // The native actor ignores StartLoad while loading. Wait for idle before
                            // issuing/retrying; never increment its load ID on every gesture MOVE.
                            installPagingFilter(request)
                            request.expectedNames = null
                            request.queryCompletedAt = 0L
                            request.lastIssuedAt = now
                            request.loadId = request.loadCounter!!.get() + 1
                            request.issued = true
                            host.refreshAll.invoke(null, request.list, null, 1, null)
                            request.loadId = request.loadCounter.get()
                        }
                    }
                    pagingHandler.postDelayed(this, 32L)
                } catch (error: Exception) {
                    HLog.e("[Hchat:GroupBar] conversation page preparation failed: $groupId", error)
                    finishPagingRequest(request, false)
                }
            }
        }
        request.retry = retry
        pagingRequest = request
        try {
            if (list == null) {
                installPagingFilter(request)
                request.issued = true
                host.refreshContainer(source, resetListViewPosition = true)
                awaitPagingLayout(request)
            }
            if (pagingRequest === request) pagingHandler.post(retry)
        } catch (error: Exception) {
            HLog.e("[Hchat:GroupBar] conversation page initialization failed: $groupId", error)
            finishPagingRequest(request, false)
        }
    }

    private fun awaitPagingLayout(request: PagingRequest) {
        if (pagingRequest !== request || request.layoutListener != null) return
        if (!request.source.isAttachedToWindow || request.source.windowVisibility != View.VISIBLE) {
            finishPagingRequest(request, true)
            return
        }
        request.layoutListener = OneShotPreDrawListener.add(request.source) {
            request.layoutListener = null
            if (pagingRequest !== request) return@add
            // The laid-out adapter count is final here; the session's scroll restore waits for
            // the next layout, which applies the new filler height together with the position.
            if (request.list != null) host.updateRecyclerEmptyFooter(request.source)
            finishPagingRequest(request, true)
        }
        request.source.requestLayout()
        request.source.invalidate()
    }

    private fun finishPagingRequest(request: PagingRequest, success: Boolean) {
        if (pagingRequest !== request) return
        pagingRequest = null
        request.retry?.let(pagingHandler::removeCallbacks)
        request.layoutListener?.removeListener()
        request.layoutListener = null
        request.completed(success)
    }
}
