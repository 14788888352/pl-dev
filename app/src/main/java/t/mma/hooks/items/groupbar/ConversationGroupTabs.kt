// SPDX-License-Identifier: GPL-3.0-or-later
// Adapted from WeKit 1970, e09e52aabbfbf8370c1b149371821c76258c6c5d.
@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package t.mma.hooks.items.groupbar

import android.view.View
import android.widget.Toast
import androidx.compose.material3.Badge
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.material3.IconButton
import androidx.compose.runtime.mutableIntStateOf
import t.mma.hooks.api.core.WeChatApis
import t.mma.ui.miuix.rememberViewBackdrop
import t.mma.utils.HLog
import top.yukonga.miuix.kmp.blur.blur
import top.yukonga.miuix.kmp.blur.drawBackdrop
import top.yukonga.miuix.kmp.blur.isRuntimeShaderSupported
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.TabIndicatorScope
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.runtime.Stable
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Small outline actions built in module space so they survive the host's resource loader. */
private object TabIcons {
    private fun path(name: String, d: String): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            addPath(PathParser().parsePathString(d).toNodes(), fill = SolidColor(Color.Black))
        }.build()
    val Add by lazy { path("add", "M11 5h2v6h6v2h-6v6h-2v-6H5v-2h6Z") }
    val Edit by lazy { path("edit", "M3 17L16 4l4 4L7 21H3ZM5 18v1h1L15 10l-1-1Z M17 3l1-1 4 4-1 1Z") }
    val Swap_vert by lazy { path("order", "M3 8l5-5 5 5H9v9H7V8ZM11 16h4V7h2v9h4l-5 5Z") }
    val Block by lazy { path("block", "M12 2a10 10 0 1 1 0 20a10 10 0 0 1 0-20ZM7.1 5.7l11.2 11.2A8 8 0 0 0 7.1 5.7ZM5.7 7.1a8 8 0 0 0 11.2 11.2Z") }
    val Delete by lazy { path("delete", "M5 7h14v14H5ZM7 9v10h10V9ZM4 4h5V2h6v2h5v2H4Z") }
    val Check by lazy { path("check", "M2 13l1.5-1.5L9 17 20.5 5.5 22 7 9 20Z") }
}

internal class ConversationGroupTabs {
    private val noUnread = ConversationUnreadState()
    var usesFloatingTabs by mutableStateOf(false)
    var countOfficialUnread by mutableStateOf(false)
    val showUnreadState = mutableStateOf(true)
    val unreadRefreshVersion = MutableStateFlow(0L)
    private fun isAllTab(id: String) = id == ALL_TAB_ID
    private fun groupDisplayName(group: ChatGroup) = group.displayName
    private val groupTabHorizontalPadding = 16.dp
    private val selectionPillEasing = CubicBezierEasing(0.23f, 1f, 0.32f, 1f)
    @OptIn(ExperimentalFoundationApi::class)
    @Composable
    fun ConversationTabs(
        sourceView: View,
        hasContentBehind: Boolean,
        pagingProgress: ConversationGroupPagingProgress?,
        onSortModeChanged: (Boolean) -> Unit,
        groups: List<ChatGroup>,
        selectedGroupId: String,
        onTabSelected: (String) -> Unit,
        onCreateGroup: () -> Unit,
        onEditGroup: (ChatGroup) -> Unit,
        onDeleteGroup: (ChatGroup) -> Unit,
        onBlockGroup: (ChatGroup) -> Unit,
        onReorder: suspend (List<String>) -> Unit,
        modifier: Modifier = Modifier,
        containerColor: Color,
        monetSurface: Color?,
    ) {
        val localizedContext = LocalContext.current
        fun showToast(text: String) = Toast.makeText(localizedContext, text, Toast.LENGTH_SHORT).show()
        val commitScope = rememberCoroutineScope()
        var savingOrder by remember { mutableStateOf(false) }
        val capsuleStyle = usesFloatingTabs
        val darkTheme = isSystemInDarkTheme()
        val shadowProgress = animateFloatAsState(
            targetValue = if (capsuleStyle && (!darkTheme || hasContentBehind)) 1f else 0f,
            animationSpec = tween(durationMillis = 180),
            label = "groupIslandShadow",
        )
        val tabContainerColor = if (capsuleStyle) Color.Transparent else containerColor
        // The native list is a sibling of this overlay, so its capture contains the conversations
        // behind the bar without sampling the bar itself. Full-width tabs need no backdrop capture.
        val backdrop = if (capsuleStyle && isRuntimeShaderSupported()) {
            rememberViewBackdrop(sourceView)
        } else null
        val glassTint = if (darkTheme) (monetSurface ?: Color(0xFF1C1C1E)).copy(alpha = 0.55f)
            else (monetSurface ?: Color.White).copy(alpha = 0.58f)
        val glassSurface = if (backdrop != null) {
            Modifier.drawBackdrop(
                backdrop = backdrop,
                shape = { CircleShape },
                effects = { blur(18.dp.toPx(), 18.dp.toPx()) },
                onDrawSurface = { drawRect(glassTint) },
            )
        } else {
            // Older Android releases retain translucency without requiring RuntimeShader.
            Modifier.background(glassTint, CircleShape)
        }
        val showUnreadEnabled = showUnreadState.value
        val includeOfficial = countOfficialUnread
        var unreadCounts by remember(groups, showUnreadEnabled, includeOfficial) {
            mutableStateOf<Map<String, ConversationUnreadState>>(emptyMap())
        }
        LaunchedEffect(groups, showUnreadEnabled, includeOfficial) {
            if (!showUnreadEnabled) return@LaunchedEffect
            var initial = true
            unreadRefreshVersion.collect {
                // Read a changed setting immediately; coalesce only subsequent database events.
                if (!initial) delay(150L)
                initial = false
                if (WeChatApis.database() != null) {
                    val counts = withContext(Dispatchers.IO) {
                        runCatching { GroupMembers.unread(groups, includeOfficial) }
                            .onFailure { HLog.e("[Hchat:GroupBar] failed to refresh group unread counts", it) }
                            .getOrNull()
                    }
                    if (counts != null) unreadCounts = counts
                }
            }
        }
        var menuForGroupId by remember { mutableStateOf<String?>(null) }
        val pillBounds = remember { GroupPillBounds() }
        // Sort (edit) mode: long-press a tab to drag-reorder.
        var sortMode by remember { mutableStateOf(false) }
        LaunchedEffect(sortMode) { onSortModeChanged(sortMode) }
        // The working order while sorting. Seeded from `groups` on entry and mutated live as the
        // user drags; committed via onReorder only when the check button is tapped.
        var order by remember { mutableStateOf(groups.map { it.id }) }

        // Keep the working order in sync while NOT sorting (groups added/removed/edited elsewhere).
        LaunchedEffect(groups, sortMode) {
            if (!sortMode) order = groups.map { it.id }
        }

        val orderedGroups = remember(order, groups) {
            val byId = groups.associateBy { it.id }
            order.mapNotNull { byId[it] }
        }

        Box(
            modifier = modifier
                .fillMaxWidth()
                .then(
                    if (capsuleStyle) {
                        Modifier
                            .padding(
                                horizontal = ConversationGrouping.CAPSULE_HORIZONTAL_INSET_DP.dp,
                                vertical = ConversationGrouping.CAPSULE_VERTICAL_INSET_DP.dp,
                            )
                            .then(
                                if (backdrop != null) {
                                    Modifier.groupIslandShadow(darkTheme) { shadowProgress.value }
                                } else {
                                    Modifier.shadow(4.dp * shadowProgress.value, CircleShape, clip = false)
                                },
                            )
                            .clip(CircleShape)
                            .then(glassSurface)
                            .border(
                                0.5.dp,
                                Color.White.copy(alpha = if (darkTheme) 0.10f else 0.35f),
                                CircleShape,
                            )
                            .padding(3.dp)
                    } else {
                        Modifier.background(containerColor)
                    }
                )
        ) {
            if (sortMode) {
                SortableTabsRow(
                    enabled = !savingOrder,
                    groups = orderedGroups,
                    unreadCounts = unreadCounts,
                    selectedGroupId = selectedGroupId,
                    capsuleStyle = capsuleStyle,
                    onMove = { from, to ->
                        if (!savingOrder) order = order.toMutableList().apply { add(to, removeAt(from)) }
                    }
                )
            } else {
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val tabWidths = groupTabWidths(orderedGroups, maxWidth, capsuleStyle)
                    val tabs: @Composable () -> Unit = {
                        orderedGroups.forEachIndexed { index, group ->
                            key(group.id) {
                                val allTab = isAllTab(group.id)
                                val label = groupDisplayName(group)
                                Box(Modifier.width(tabWidths[index])) {
                                    GroupTab(
                                        label = label,
                                        unread = unreadCounts[group.id] ?: noUnread,
                                        selected = selectedGroupId == group.id,
                                        capsuleStyle = capsuleStyle,
                                        pillMask = if (capsuleStyle) pillBounds else null,
                                        enabled = pagingProgress == null,
                                        onClick = { onTabSelected(group.id) },
                                        onLongClick = { menuForGroupId = group.id }
                                    )

                                    DropdownMenu(
                                        expanded = menuForGroupId == group.id,
                                        onDismissRequest = { menuForGroupId = null }
                                    ) {
                                        DropdownMenuItem(
                                            text = { Text("新建") },
                                            leadingIcon = {
                                                Icon(
                                                    imageVector = TabIcons.Add,
                                                    contentDescription = "新建分组",
                                                    modifier = Modifier.size(20.dp)
                                                )
                                            },
                                            onClick = {
                                                menuForGroupId = null
                                                onCreateGroup()
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("编辑") },
                                            leadingIcon = {
                                                Icon(
                                                    imageVector = TabIcons.Edit,
                                                    contentDescription = "编辑",
                                                    modifier = Modifier.size(20.dp)
                                                )
                                            },
                                            onClick = {
                                                menuForGroupId = null
                                                onEditGroup(group)
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("排序") },
                                            leadingIcon = {
                                                Icon(
                                                    imageVector = TabIcons.Swap_vert,
                                                    contentDescription = "排序",
                                                    modifier = Modifier.size(20.dp)
                                                )
                                            },
                                            onClick = {
                                                menuForGroupId = null
                                                order = groups.map { it.id }
                                                sortMode = true
                                            }
                                        )
                                        if (!allTab) {
                                            DropdownMenuItem(
                                                text = { Text("屏蔽消息") },
                                                leadingIcon = {
                                                    Icon(
                                                        imageVector = TabIcons.Block,
                                                        contentDescription = "屏蔽消息",
                                                        modifier = Modifier.size(20.dp)
                                                    )
                                                },
                                                onClick = {
                                                    menuForGroupId = null
                                                    onBlockGroup(group)
                                                }
                                            )
                                            DropdownMenuItem(
                                                text = { Text("删除") },
                                                leadingIcon = {
                                                    Icon(
                                                        imageVector = TabIcons.Delete,
                                                        contentDescription = "删除",
                                                        modifier = Modifier.size(20.dp)
                                                    )
                                                },
                                                onClick = {
                                                    menuForGroupId = null
                                                    onDeleteGroup(group)
                                                }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    val selectedTabIndex = orderedGroups.indexOfFirst { it.id == selectedGroupId }
                        .coerceAtLeast(0)
                    val indicator: @Composable TabIndicatorScope.() -> Unit = {
                        if (capsuleStyle) {
                            AnimatedGroupSelectionPill(
                                tabWidths, selectedTabIndex, orderedGroups.map { it.id }, pagingProgress, pillBounds,
                            )
                        } else {
                            TabRowDefaults.PrimaryIndicator(
                                modifier = Modifier.tabIndicatorOffset(selectedTabIndex, matchContentSize = true),
                                width = Dp.Unspecified,
                            )
                        }
                    }
                    // Plain tabs keep their natural width. Capsules use the assigned proportional
                    // widths when they fit, and retain natural widths with scrolling when they overflow.
                    PrimaryScrollableTabRow(
                        selectedTabIndex = selectedTabIndex,
                        containerColor = tabContainerColor,
                        edgePadding = if (capsuleStyle) 0.dp else {
                            ((maxWidth - tabWidths.fold(0.dp) { total, width -> total + width }) / 2)
                                .coerceAtLeast(12.dp)
                        },
                        minTabWidth = 48.dp,
                        indicator = indicator,
                        divider = {},
                        tabs = tabs,
                    )
                }
            }

            // In sort mode the trailing "+" turns into a "✓" that commits the new order. Overlaid on
            // the right so it stays put regardless of how far the row scrolls.
            if (sortMode) {
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .padding(end = if (capsuleStyle) 0.dp else 12.dp)
                        .background(if (capsuleStyle) glassTint else tabContainerColor, CircleShape)
                ) {
                    IconButton(
                        modifier = Modifier.size(if (capsuleStyle) 36.dp else 48.dp),
                        enabled = !savingOrder,
                        onClick = {
                            savingOrder = true
                            commitScope.launch {
                                try {
                                    onReorder(order)
                                    sortMode = false
                                    showToast("已保存排序")
                                } catch (error: Exception) {
                                    if (error is kotlinx.coroutines.CancellationException) throw error
                                    HLog.e("[Hchat:GroupBar] Failed to reorder groups", error)
                                    showToast("保存失败!")
                                } finally { savingOrder = false }
                            }
                        },
                        colors = androidx.compose.material3.IconButtonDefaults.filledTonalIconButtonColors()
                    ) {
                        if (savingOrder) androidx.compose.material3.CircularProgressIndicator(Modifier.size(22.dp))
                        else Icon(
                            imageVector = TabIcons.Check,
                            contentDescription = "保存排序",
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
            }
        }
    }

    private fun Modifier.groupIslandShadow(darkTheme: Boolean, progress: () -> Float): Modifier = drawWithCache {
        val interior = Path().apply {
            addOutline(CircleShape.createOutline(size, layoutDirection, this@drawWithCache))
        }
        val shadowContext = obtainShadowContext()
        val softShadow = shadowContext.createDropShadowPainter(
            CircleShape,
            Shadow(
                radius = 4.dp,
                offset = DpOffset(0.dp, 1.dp),
                color = Color.Black,
                alpha = if (darkTheme) 0.32f else 0.16f,
            ),
        )
        val contactShadow = shadowContext.createDropShadowPainter(
            CircleShape,
            Shadow(
                radius = 1.dp,
                offset = DpOffset(0.dp, 1.dp),
                color = Color.Black,
                alpha = if (darkTheme) 0.16f else 0.08f,
            ),
        )
        onDrawBehind {
            val alpha = progress()
            if (alpha > 0f) {
                // A drop shadow includes a filled silhouette. Keep that fill out of the glass,
                // including the frame where paging hands its backdrop back to the native list.
                clipPath(interior, ClipOp.Difference) {
                    with(softShadow) { draw(size, alpha = alpha) }
                    with(contactShadow) { draw(size, alpha = alpha) }
                }
            }
        }
    }
    /** Widths include the label and its existing side padding, which also houses the badge. */
    @Composable
    private fun groupTabWidths(
        groups: List<ChatGroup>,
        availableWidth: Dp,
        capsuleStyle: Boolean,
    ): List<Dp> {
        val textMeasurer = rememberTextMeasurer()
        val density = LocalDensity.current
        val textStyle = MaterialTheme.typography.titleSmall
        val naturalWidths = groups.map { group ->
            val textWidth = textMeasurer.measure(
                text = groupDisplayName(group),
                style = textStyle,
                maxLines = 1,
                softWrap = false,
            ).size.width
            with(density) {
                (textWidth + groupTabHorizontalPadding.roundToPx() * 2)
                    .coerceAtLeast(48.dp.roundToPx())
            }
        }
        val totalWidth = naturalWidths.sum()
        val availablePixels = with(density) { availableWidth.roundToPx() }
        val expand = capsuleStyle && totalWidth in 1 until availablePixels
        var contentEnd = 0L
        var previousEnd = 0
        return naturalWidths.map { width ->
            // Cumulative pixel boundaries preserve the proportions and fill the row exactly,
            // without rounding each tab into an extra sliver of horizontal scroll.
            contentEnd += width
            val end = if (expand) (contentEnd * availablePixels / totalWidth).toInt()
                else contentEnd.toInt()
            val assignedWidth = end - previousEnd
            previousEnd = end
            with(density) { assignedWidth.toDp() }
        }
    }

    /**
     * Long-press a tab to drag it into a new position. The working order is persisted only when
     * the check button is tapped.
     */
    @OptIn(ExperimentalFoundationApi::class)
    @Composable
    private fun SortableTabsRow(
        enabled: Boolean,
        groups: List<ChatGroup>,
        unreadCounts: Map<String, ConversationUnreadState>,
        selectedGroupId: String,
        capsuleStyle: Boolean,
        onMove: (from: Int, to: Int) -> Unit,
    ) {
        val listState = rememberLazyListState()
        val scope = rememberCoroutineScope()

        // Drag state, all read live inside a single row-level gesture detector so nothing captures a
        // stale `groups` snapshot:
        //  - draggingIndex: the position of the picked-up tab, updated as it swaps past neighbours.
        //  - initialOffset: the tab's layout offset at pickup (fixed for the whole drag).
        //  - draggedDelta: raw accumulated finger movement on X since pickup.
        // The tab's visual translation is initialOffset + draggedDelta - itsCurrentLayoutOffset, so a
        // swap that shifts the layout is compensated automatically without rebasing draggedDelta.
        var draggingIndex by remember { mutableIntStateOf(-1) }
        var initialOffset by remember { mutableIntStateOf(0) }
        var draggedDelta by remember { mutableFloatStateOf(0f) }

        // Drop-settle animation: on release the tab keeps its visual offset and springs it back to 0
        // (its slot), instead of teleporting. settleIndex marks which slot owns settleAnim.
        var settleIndex by remember { mutableIntStateOf(-1) }
        val settleAnim = remember { Animatable(0f) }

        // The dragged tab's live layout info (found by its current index, which we keep updated).
        fun offsetForIndex(index: Int): Float {
            val item = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }
                ?: return 0f
            return initialOffset + draggedDelta - item.offset
        }

        // Reserve space for the save button outside the scrolling and drag-hit-test area.
        BoxWithConstraints(
            Modifier.fillMaxWidth().padding(end = if (capsuleStyle) 44.dp else 56.dp),
        ) {
            val tabWidths = groupTabWidths(groups, maxWidth, capsuleStyle)
            LazyRow(
                state = listState,
                // Keep normal horizontal scrolling while nothing is picked up, so an overflowing tab
                // row can be swiped left/right. Once a tab is picked up the drag consumes the gesture,
                // and the auto-scroll below handles scrolling near the edges.
                userScrollEnabled = enabled && draggingIndex == -1,
                modifier = Modifier
                    .fillMaxWidth()
                    .pointerInput(enabled) {
                        if (!enabled) return@pointerInput
                        detectDragGesturesAfterLongPress(
                            onDragStart = { offset ->
                                // Hit-test the touch against the live layout to pick up the right tab.
                                val hit = listState.layoutInfo.visibleItemsInfo.firstOrNull {
                                    offset.x.toInt() in it.offset..it.offset + it.size
                                }
                                if (hit != null) {
                                    draggingIndex = hit.index
                                    initialOffset = hit.offset
                                    draggedDelta = 0f
                                }
                            },
                            onDragEnd = {
                                val landed = draggingIndex
                                val from = offsetForIndex(landed)
                                draggingIndex = -1
                                // Spring the residual offset back to the slot so the tab glides home.
                                if (landed >= 0) scope.launch {
                                    settleIndex = landed
                                    settleAnim.snapTo(from)
                                    settleAnim.animateTo(
                                        0f,
                                        spring(
                                            dampingRatio = Spring.DampingRatioLowBouncy,
                                            stiffness = Spring.StiffnessMedium
                                        )
                                    )
                                    settleIndex = -1
                                }
                            },
                            onDragCancel = { draggingIndex = -1 },
                            onDrag = { change, amount ->
                                change.consume()
                                if (draggingIndex < 0) return@detectDragGesturesAfterLongPress
                                draggedDelta += amount.x
                                val info = listState.layoutInfo.visibleItemsInfo
                                val cur = info.firstOrNull { it.index == draggingIndex }
                                    ?: return@detectDragGesturesAfterLongPress
                                // Center of the dragged tab as it currently sits under the finger.
                                val center = (cur.offset + offsetForIndex(draggingIndex) + cur.size / 2f).toInt()
                                val target = info.firstOrNull { other ->
                                    other.index != draggingIndex &&
                                            center in other.offset..other.offset + other.size
                                }
                                if (target != null) {
                                    onMove(draggingIndex, target.index)
                                    draggingIndex = target.index
                                }
                            }
                        )
                    },
                contentPadding = PaddingValues(
                    horizontal = if (capsuleStyle) 0.dp else 12.dp,
                ),
                horizontalArrangement = Arrangement.spacedBy(0.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically
            ) {
                items(groups.size, key = { groups[it].id }) { index ->
                    val group = groups[index]
                    val dragging = index == draggingIndex
                    val settling = index == settleIndex

                    val scale by animateFloatAsState(
                        targetValue = if (dragging || settling) 1.1f else 1f,
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioNoBouncy,
                            stiffness = Spring.StiffnessMedium,
                        ),
                        label = "dragScale",
                    )
                    Box(
                        modifier = Modifier
                            .width(tabWidths[index])
                            .zIndex(if (dragging || settling) 1f else 0f)
                            .graphicsLayer {
                                translationX = when {
                                    dragging -> offsetForIndex(index)
                                    settling -> settleAnim.value
                                    else -> 0f
                                }
                                scaleX = scale
                                scaleY = scale
                            }
                            .then(if (dragging || settling) Modifier else Modifier.animateItem()),
                    ) {
                        // Sorting keeps the same active group. Its sole pill shares the keyed
                        // item's drag, placement and settle transforms so they cannot drift apart.
                        if (capsuleStyle && selectedGroupId == group.id) {
                            GroupSelectionPill(Modifier.matchParentSize())
                        }
                        GroupTabContent(
                            label = groupDisplayName(group),
                            unread = unreadCounts[group.id] ?: noUnread,
                            selected = selectedGroupId == group.id,
                            capsuleStyle = capsuleStyle,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }

        // Auto-scroll the row when the dragged tab is pushed near either edge.
        LaunchedEffect(Unit) {
            snapshotFlow { if (draggingIndex >= 0) draggedDelta else Float.NaN }.collect { delta ->
                if (delta.isNaN()) return@collect
                val info = listState.layoutInfo
                val cur = info.visibleItemsInfo.firstOrNull { it.index == draggingIndex } ?: return@collect
                val center = cur.offset + offsetForIndex(draggingIndex) + cur.size / 2f
                val edge = 64
                when {
                    center < info.viewportStartOffset + edge && listState.canScrollBackward ->
                        scope.launch { listState.scrollBy(-12f) }

                    center > info.viewportEndOffset - edge && listState.canScrollForward ->
                        scope.launch { listState.scrollBy(12f) }
                }
            }
        }
    }

    /** Live bounds of the capsule selection pill, in root coordinates. */
    @Stable
    private class GroupPillBounds {
        var rect by mutableStateOf(Rect.Zero)
    }

    private class CoordinatesHolder {
        var coordinates: LayoutCoordinates? = null
    }

    /** Draws only the part of this node that lies under the selection pill. */
    private fun Modifier.clipToPill(bounds: GroupPillBounds): Modifier = composed {
        val holder = remember { CoordinatesHolder() }
        onPlaced { holder.coordinates = it }.drawWithContent {
            val coordinates = holder.coordinates?.takeIf { it.isAttached } ?: return@drawWithContent
            val pill = bounds.rect.translate(-coordinates.positionInRoot())
            if (pill.isEmpty) return@drawWithContent
            val path = Path().apply { addRoundRect(RoundRect(pill, CornerRadius(pill.height / 2f))) }
            clipPath(path) { this@drawWithContent.drawContent() }
        }
    }

    @Composable
    private fun GroupSelectionPill(modifier: Modifier) {
        Box(modifier.background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f), CircleShape))
    }

    @Composable
    private fun TabIndicatorScope.AnimatedGroupSelectionPill(
        widths: List<Dp>,
        selectedIndex: Int,
        groupIds: List<String>,
        pagingProgress: ConversationGroupPagingProgress?,
        bounds: GroupPillBounds,
    ) {
        if (pagingProgress != null) {
            val from = groupIds.indexOf(pagingProgress.fromGroupId)
            val to = groupIds.indexOf(pagingProgress.toGroupId)
            if (from >= 0 && to >= 0) {
                val fromLeft = widths.take(from).fold(0.dp) { left, width -> left + width }
                val toLeft = widths.take(to).fold(0.dp) { left, width -> left + width }
                val left = fromLeft + (toLeft - fromLeft) * pagingProgress.progress
                val width = widths[from] + (widths[to] - widths[from]) * pagingProgress.progress
                PositionedGroupSelectionPill(selectedIndex, { left }, { width }, bounds)
                return
            }
        }
        val targetLeft = widths.take(selectedIndex).fold(0.dp) { left, width -> left + width }
        val left = animateDpAsState(
            targetValue = targetLeft,
            animationSpec = tween(durationMillis = 320, easing = selectionPillEasing),
            label = "groupSelectionLeft",
        )
        val width = animateDpAsState(
            targetValue = widths[selectedIndex],
            animationSpec = tween(durationMillis = 320, easing = selectionPillEasing),
            label = "groupSelectionWidth",
        )
        PositionedGroupSelectionPill(selectedIndex, { left.value }, { width.value }, bounds)
    }

    @Composable
    private fun TabIndicatorScope.PositionedGroupSelectionPill(
        selectedIndex: Int,
        left: () -> Dp,
        width: () -> Dp,
        bounds: GroupPillBounds,
    ) {
        GroupSelectionPill(
            Modifier
                .zIndex(-1f)
                .tabIndicatorLayout { measurable, constraints, positions ->
                    val animatedWidth = width().roundToPx()
                    val pill = measurable.measure(
                        constraints.copy(minWidth = animatedWidth, maxWidth = animatedWidth),
                    )
                    // Report the target tab width, not the animated width: ScrollableTabRow's
                    // centering compensation must not shift the pill while its width animates.
                    layout(positions[selectedIndex].width.roundToPx(), pill.height) {
                        pill.placeRelative(left().roundToPx(), 0)
                    }
                }
                // After tabIndicatorLayout, so these are the offset pill's coordinates rather
                // than the indicator slot's, which stays at the row start.
                .onGloballyPositioned { bounds.rect = Rect(it.positionInRoot(), it.size.toSize()) }
                .fillMaxHeight(),
        )
    }

    @OptIn(ExperimentalFoundationApi::class)
    @Composable
    private fun GroupTab(
        label: String,
        unread: ConversationUnreadState,
        selected: Boolean,
        capsuleStyle: Boolean,
        pillMask: GroupPillBounds?,
        enabled: Boolean,
        onClick: () -> Unit,
        onLongClick: () -> Unit,
    ) {
        GroupTabContent(
            label = label,
            unread = unread,
            selected = selected,
            capsuleStyle = capsuleStyle,
            pillMask = pillMask,
            modifier = Modifier
                .fillMaxWidth()
                .then(if (capsuleStyle) Modifier.clip(CircleShape) else Modifier)
                .semantics { this.selected = selected }
                .combinedClickable(
                    enabled = enabled,
                    role = Role.Tab,
                    onClick = onClick,
                    onLongClick = onLongClick,
                ),
        )
    }

    @Composable
    private fun GroupTabContent(
        label: String,
        unread: ConversationUnreadState,
        selected: Boolean,
        capsuleStyle: Boolean,
        modifier: Modifier = Modifier,
        pillMask: GroupPillBounds? = null,
    ) {
        Box(
            modifier = modifier
                .heightIn(min = if (capsuleStyle) 36.dp else 48.dp)
                .padding(
                    horizontal = groupTabHorizontalPadding,
                    vertical = if (capsuleStyle) 8.dp else 12.dp,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Layout(
                content = {
                    val labelText = @Composable { color: Color, textModifier: Modifier ->
                        Text(
                            text = label,
                            color = color,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = textModifier,
                        )
                    }
                    if (pillMask == null) {
                        labelText(
                            if (selected) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                            Modifier,
                        )
                    } else {
                        // Two-layer mask, as on the floating bottom bar: the base label stays
                        // unselected everywhere, and its primary twin only shows through where
                        // the moving pill covers it, so the color travels with the pill.
                        Box {
                            labelText(MaterialTheme.colorScheme.onSurfaceVariant, Modifier)
                            labelText(MaterialTheme.colorScheme.primary, Modifier.clipToPill(pillMask))
                        }
                    }
                    if (showUnreadState.value) {
                        if (unread.normalCount > 0) {
                            UnreadBadge(unread.normalCount)
                        } else if (unread.hasMutedUnread) {
                            UnreadBadge()
                        }
                    }
                },
            ) { measurables, constraints ->
                val text = measurables[0].measure(constraints)
                val badge = measurables.getOrNull(1)?.measure(
                    constraints.copy(minWidth = 0, minHeight = 0),
                )
                // Only the label determines content size. Center the badge on its top-right corner.
                layout(text.width, text.height) {
                    text.place(0, 0)
                    badge?.place(text.width - badge.width / 2, -badge.height / 2)
                }
            }
        }
    }

}

/** Shared unread count/dot for the injected navigation bar and conversation groups. */
@Composable
private fun UnreadBadge(count: Long = 0) {
    val background = Color(0xFFFF3B30)
    val foreground = Color.White
    Badge(
        containerColor = background,
        contentColor = foreground,
        content = if (count > 0) {
            {
                Text(
                    text = if (count <= 99) count.toString() else "99+",
                    color = foreground,
                    fontSize = 10.sp,
                )
            }
        } else null,
    )
}
