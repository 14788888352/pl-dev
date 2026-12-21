package t.mma.hooks.items.homesidepanel.panel

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import t.mma.hooks.items.homesidepanel.panel.data.*
import t.mma.ui.miuix.InputRow
import t.mma.ui.miuix.PanelToolbarOptions
import t.mma.ui.miuix.SidePanelSettingsEditor.Session
import t.mma.ui.miuix.SwitchRow
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.roundToInt

@Composable
internal fun PanelContent(session: Session) {
    val colors = MiuixTheme.colorScheme
    Box(Modifier.fillMaxSize().clip(RoundedCornerShape(topEnd = 28.dp, bottomEnd = 28.dp))
        .background(colors.background).windowInsetsPadding(WindowInsets.safeDrawing).imePadding()) {
        val state = session.editor
        if (state == null) {
            Text("正在打开负一屏…", modifier = Modifier.align(Alignment.Center), color = colors.onSurfaceVariantSummary)
            return@Box
        }
        val home = rememberLazyListState()
        val edit = rememberLazyListState()
        val detail = remember(state.selected) { LazyListState() }
        val other = remember(state.page) { LazyListState() }
        val list = when (state.page) {
            PanelPage.HOME -> home
            PanelPage.EDIT -> edit
            PanelPage.DETAIL -> detail
            else -> other
        }
        val drag = remember(session) { PanelSort() }
        PanelSortArea(drag, list, session) {
            Column(Modifier.fillMaxSize()) {
                if (state.page != PanelPage.HOME) EditorBar(session, state)
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f), state = list,
                    contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    when (state.page) {
                        PanelPage.HOME, PanelPage.EDIT -> {
                            val editing = state.page == PanelPage.EDIT
                            if (!editing) item("profile") { ProfileHeader(session) }
                            if (state.cards.isEmpty()) item("empty") {
                                PanelSurface { Hint(if (editing) "点「添加」选择第一张卡片" else "还没有卡片，点「编辑」开始添加") }
                            }
                            items(state.cards, key = { "card:${it.id}" }) { card ->
                                val move = if (editing) drag.target(card.id) else Modifier
                                PanelSurface(Modifier.animateItem().then(move)) {
                                    if (editing) {
                                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                            Text("≡  ${card.type.title}", modifier = Modifier.weight(1f)
                                                .then(drag.source(PanelMove.Card(card))).padding(vertical = 12.dp),
                                                color = colors.onSurface, fontWeight = FontWeight.Medium, fontSize = 14.sp)
                                            Chip("编辑") { session.update { copy(selected = card.id, page = PanelPage.DETAIL) } }
                                            Spacer(Modifier.width(6.dp))
                                            Chip("移除") { session.update { change { remove(card.id) } } }
                                        }
                                    }
                                    PanelCardBody(session, card, if (editing) drag else null)
                                }
                            }
                        }
                        PanelPage.SETTINGS -> {
                            item { PanelSurface { PanelToolbarOptions(session.activity, true) } }
                            item { PanelSurface { Chip("编辑卡片", true) { session.update { edit() } } } }
                        }
                        PanelPage.ADD_CARD -> {
                            item { Hint("轻点添加并设置，或长按拖到布局中的指定位置") }
                            items(PanelCardType.entries, key = { it.name }) { type ->
                                val candidate = remember(type) { PanelCard(type) }
                                PanelSurface(drag.source(PanelMove.NewCard(candidate)).clickable {
                                    session.update { add(candidate) }
                                }) {
                                    Title("＋  ${type.title}")
                                    if (type == PanelCardType.IMAGE) Hint("从相册选择图片，可调整高度和缩放方式")
                                    else if (type == PanelCardType.HORIZONTAL_ACTIONS || type == PanelCardType.VERTICAL_ACTIONS) {
                                        Hint(if (type == PanelCardType.HORIZONTAL_ACTIONS) "每行最多三项，适合常用操作" else "每行一个操作，长按可调整顺序")
                                    } else PanelCardBody(session, candidate, null, preview = true)
                                }
                            }
                        }
                        PanelPage.ADD_ACTION -> {
                            item { Hint("轻点添加到末尾，或长按拖到指定位置") }
                            items(PanelActionKind.entries, key = { it.name }) { kind ->
                                PanelSurface(drag.source(PanelMove.NewAction(kind)).clickable { session.update { addAction(kind) } }) {
                                    ActionLabel(kind, horizontal = false, trailing = "＋")
                                }
                            }
                        }
                        PanelPage.DETAIL -> state.current?.let { card ->
                            item("detail:${card.id}") {
                                PanelSurface {
                                    PanelCardBody(session, card, drag, preview = true)
                                    PanelDetail(session, card)
                                }
                            }
                            item { Chip("删除「${card.type.title}」") {
                                session.update { change { remove(card.id) }.copy(page = PanelPage.EDIT, selected = null) }
                            } }
                        }
                        PanelPage.DISCARD -> item {
                            PanelSurface {
                                Title("要放弃本次编辑吗？")
                                Hint("卡片、排序和新选的图片都将恢复到编辑前。")
                                Chip("继续编辑", true) { session.handleBack() }
                                Chip("放弃修改") { session.discard() }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EditorBar(session: Session, state: PanelEditor) {
    val edit = state.page == PanelPage.EDIT
    val label = when (state.page) {
        PanelPage.HOME -> "负一屏"
        PanelPage.SETTINGS -> "负一屏设置"
        PanelPage.EDIT -> if (session.importing) "正在导入" else "编辑"
        PanelPage.DETAIL -> state.current?.type?.title.orEmpty()
        PanelPage.ADD_CARD -> "添加卡片"
        PanelPage.ADD_ACTION -> "添加操作"
        PanelPage.DISCARD -> "取消编辑"
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Chip(if (edit) "取消" else "返回") { session.handleBack() }
        Text(label, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
            color = MiuixTheme.colorScheme.onSurface, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        if (edit) {
            Chip("添加") { session.update { copy(page = PanelPage.ADD_CARD) } }
            Chip(if (state.saving) "保存中" else "保存", true, !state.saving && !session.importing) { session.save() }
        }
    }
}

@Composable
internal fun PanelSurface(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).then(modifier)
        .background(MiuixTheme.colorScheme.surfaceContainer).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
}

@Composable
internal fun Title(text: String) {
    Text(text, color = MiuixTheme.colorScheme.onSurface, fontSize = 17.sp, fontWeight = FontWeight.Medium)
}

@Composable
internal fun Hint(text: String) {
    Text(text, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, fontSize = 13.sp)
}

@Composable
internal fun Chip(title: String, primary: Boolean = false, enabled: Boolean = true, click: () -> Unit) {
    val colors = MiuixTheme.colorScheme
    Text(title, modifier = Modifier.clip(RoundedCornerShape(14.dp))
        .background(if (primary && enabled) colors.primary else colors.surfaceContainerHighest)
        .clickable(enabled = enabled, onClick = click).padding(horizontal = 12.dp, vertical = 10.dp),
        fontSize = 13.sp, fontWeight = FontWeight.Medium,
        color = if (primary && enabled) colors.onPrimary else colors.onSurface.copy(alpha = if (enabled) 1f else 0.45f))
}

@Composable
private fun PanelDetail(session: Session, card: PanelCard) {
    fun replace(value: PanelCard) = session.update { change { update(value) } }
    when (card.type) {
        PanelCardType.DATE_TIME -> SwitchRow(card.showLunarCalendar, "显示农历", "同时显示农历日期") {
            replace(card.copy(showLunarCalendar = it))
        }
        PanelCardType.WALLET -> SwitchRow(card.hideBalanceByDefault, "默认遮住余额", "每次打开负一屏时生效") {
            replace(card.copy(hideBalanceByDefault = it))
        }
        PanelCardType.WEATHER -> {
            var query by remember(card.id) { mutableStateOf("") }
            var search by remember(card.id) { mutableStateOf("") }
            var attempt by remember { mutableIntStateOf(0) }
            InputRow("当前城市：${card.city.name}", "搜索城市或区县，点击结果应用", query) { query = it.take(80) }
            Chip("搜索城市", true, query.isNotBlank()) { search = query.trim(); attempt++ }
            if (search.isNotEmpty()) {
                val result = panelRequest<List<PanelWeatherCity>>(session, search, attempt) {
                    session.data.searchCities(search, it)
                }
                DataContent(result) { cities ->
                    if (cities.isEmpty()) Hint("没有找到匹配的城市")
                    cities.forEach { city ->
                        Column(Modifier.fillMaxWidth().clickable {
                            replace(card.copy(city = city)); search = ""; query = ""
                        }.padding(vertical = 8.dp)) {
                            Title(city.name)
                            Hint("${city.latitude}°  ·  ${city.longitude}°")
                        }
                    }
                }
            }
        }
        PanelCardType.HITOKOTO -> {
            val options = card.settings
            fun set(new: PanelHitokotoSettings) = replace(card.copy(settings = new))
            val names = listOf("动画", "漫画", "游戏", "文学", "原创", "网络", "其他", "影视", "诗词", "网易云", "哲学", "抖机灵")
            Title("一言分类")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                PANEL_HITOKOTO_CATEGORIES.forEachIndexed { index, key ->
                    val checked = key in options.categories
                    Chip(names[index], checked) {
                        val selected = if (checked) options.categories - key else options.categories + key
                        if (selected.isNotEmpty()) set(options.copy(categories = selected))
                    }
                }
            }
            InputRow("最少字数", "0–1000；留空不限", options.minLength?.toString().orEmpty()) {
                if (it.isEmpty() || it.toIntOrNull() in 0..1000) set(options.copy(minLength = it.toIntOrNull()))
            }
            InputRow("最多字数", "0–1000；留空不限", options.maxLength?.toString().orEmpty()) {
                if (it.isEmpty() || it.toIntOrNull() in 0..1000) set(options.copy(maxLength = it.toIntOrNull()))
            }
            options.validationMessage()?.let { Hint(it) }
            SwitchRow(options.showSource, "显示出处", "") { set(options.copy(showSource = it)) }
            SwitchRow(options.showAuthor, "显示作者", "") { set(options.copy(showAuthor = it)) }
        }
        PanelCardType.IMAGE -> {
            Chip(if (session.importing) "正在导入…" else "选择图片", true, !session.importing) { session.pick(card) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                PanelScale.entries.forEach { scale ->
                    Chip(scale.title, card.scaleMode == scale) { replace(card.copy(scaleMode = scale)) }
                }
            }
            if (card.scaleMode != PanelScale.AUTO_RATIO) {
                Hint("卡片高度  ${card.heightDp} dp")
                Slider(value = card.heightDp.toFloat(), onValueChange = {
                    replace(card.copy(heightDp = (it / 8f).roundToInt().coerceIn(10, 100) * 8))
                }, valueRange = 80f..800f, modifier = Modifier.fillMaxWidth())
            }
        }
        PanelCardType.HORIZONTAL_ACTIONS, PanelCardType.VERTICAL_ACTIONS -> Hint("长按操作可拖动排序，点 × 删除")
    }
}
