package t.mma.hooks.items.homesidepanel.panel

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import t.mma.hooks.items.homesidepanel.SidePanelLunar
import t.mma.hooks.items.homesidepanel.panel.data.*
import t.mma.ui.miuix.SidePanelSettingsEditor.Session
import t.mma.ui.miuix.loadAvatarBitmap
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun <T> panelRequest(
    session: Session, key: Any, retry: Int = 0,
    request: ((PanelDataState<T>) -> Unit) -> PanelDataRequest,
): PanelDataState<T> {
    val active = session.active
    var state by remember(key) { mutableStateOf<PanelDataState<T>>(PanelDataState.Idle) }
    DisposableEffect(session, active, key, retry, session.revision) {
        var disposed = false
        val call = if (active) request { if (!disposed && session.active) state = it } else null
        onDispose { disposed = true; call?.cancel() }
    }
    return state
}

@Composable
internal fun <T> DataContent(state: PanelDataState<T>, content: @Composable (T) -> Unit) {
    when (state) {
        is PanelDataState.Ready -> content(state.value)
        is PanelDataState.Unavailable -> Hint(state.message)
        else -> Hint("正在加载…")
    }
}

@Composable
internal fun ProfileHeader(session: Session) {
    val result = panelRequest<PanelProfileSnapshot>(session, "profile") { session.data.loadProfile(it) }
    val who = (result as? PanelDataState.Ready)?.value
    val avatar by produceState<ImageBitmap?>(null, who, session.active) {
        value = if (who == null || !session.active) null else loadAvatarBitmap(who.wxId, who.avatarUrl, "")
    }
    val colors = MiuixTheme.colorScheme
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.size(50.dp).clip(CircleShape).background(colors.primary).clickable { session.profile(false) },
            contentAlignment = Alignment.Center) {
            val bitmap = avatar
            if (bitmap != null) Image(bitmap, "个人信息", Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            else Text(who?.nickname?.take(1).orEmpty().ifBlank { "我" }, color = colors.onPrimary, fontSize = 19.sp)
        }
        Column(Modifier.weight(1f).clickable { session.profile(true) }) {
            Text(who?.nickname.orEmpty().ifBlank { "微信" }, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = colors.onSurface, fontWeight = FontWeight.SemiBold, fontSize = 20.sp)
            Text(who?.signature.orEmpty().ifBlank { "＋ 设置状态" }, maxLines = 2, overflow = TextOverflow.Ellipsis,
                color = colors.onSurfaceVariantSummary, fontSize = 12.sp)
        }
        Chip("编辑") { session.update { edit() } }
        Chip("设置") { session.update { copy(page = PanelPage.SETTINGS) } }
    }
    if (result is PanelDataState.Unavailable) {
        Row(Modifier.clickable { session.refresh() }.padding(top = 8.dp)) { Hint("${result.message} · 重试") }
    }
}

@Composable
internal fun PanelCardBody(session: Session, card: PanelCard, drag: PanelSort?, preview: Boolean = false) {
    val interactive = !preview && drag == null
    val colors = MiuixTheme.colorScheme
    when (card.type) {
        PanelCardType.DATE_TIME -> {
            val now by produceState(Date(), session.active) {
                while (session.active) {
                    value = Date()
                    delay(60_000L - value.time % 60_000L)
                }
            }
            Text(SimpleDateFormat("HH:mm", Locale.CHINA).format(now), fontWeight = FontWeight.SemiBold,
                color = colors.onSurface, fontSize = 40.sp)
            Title(SimpleDateFormat("M月d日  EEEE", Locale.CHINA).format(now))
            if (card.showLunarCalendar) Hint(SidePanelLunar.today(now))
        }
        PanelCardType.WEATHER -> {
            var retry by remember(card.city, session.active, session.revision) { mutableIntStateOf(0) }
            val result = panelRequest<PanelWeatherSnapshot>(session, card.city, retry) {
                session.data.loadWeather(card.city, retry > 0, it)
            }
            CardHeading(card.city.name, "刷新", interactive) { retry++ }
            DataContent(result) { weather ->
                Text("${weather.temperature}°  ${weather.condition}", color = colors.onSurface, fontSize = 25.sp,
                    fontWeight = FontWeight.Medium)
                Hint("${weather.low}° 至 ${weather.high}°    体感 ${weather.feelsLike}°")
                Hint("湿度 ${weather.humidity}%    风速 ${weather.windSpeed} km/h")
                Hint("${weather.provider} · ${SimpleDateFormat("HH:mm", Locale.CHINA).format(Date(weather.fetchedAt))} 更新")
            }
        }
        PanelCardType.HITOKOTO -> {
            var retry by remember(card.settings.requestKey(), session.active, session.revision) { mutableIntStateOf(0) }
            val result = panelRequest<PanelHitokotoSnapshot>(session, card.settings.requestKey(), retry) {
                session.data.loadHitokoto(card.settings, retry > 0, it)
            }
            CardHeading("一言", "换一句", interactive) { retry++ }
            DataContent(result) { quote ->
                Title(quote.text)
                val source = listOfNotNull(quote.author?.takeIf { card.settings.showAuthor },
                    quote.source?.takeIf { card.settings.showSource }).filter { it.isNotBlank() }.joinToString(" · ")
                if (source.isNotEmpty()) Hint("— $source")
            }
        }
        PanelCardType.WALLET -> {
            var masked by remember(card.id, card.hideBalanceByDefault, session.active) {
                mutableStateOf(card.hideBalanceByDefault)
            }
            CardHeading("钱包", if (masked) "显示" else "隐藏", interactive) { masked = !masked }
            if (masked) Title("••••••")
            else DataContent(panelRequest<PanelWalletSnapshot>(session, card.id) { session.data.loadWallet(it) }) {
                Hint(it.officialEntryLabel)
            }
            if (interactive) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Chip("打开钱包", true) { session.runAction(PanelActionKind.WALLET) }
                Chip("收付款") { session.pay() }
            }
        }
        PanelCardType.IMAGE -> ImageCard(session, card)
        PanelCardType.HORIZONTAL_ACTIONS, PanelCardType.VERTICAL_ACTIONS -> ActionsCard(session, card, drag)
    }
}

@Composable
private fun CardHeading(title: String, button: String, enabled: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { Title(title) }
        if (enabled) Chip(button, click = onClick)
    }
}

@Composable
private fun ImageCard(session: Session, card: PanelCard) {
    if (card.imageAssetId == null) { Hint("在图片设置中选择图片"); return }
    val asset = card.imageAssetId
    val image by produceState<ImageBitmap?>(null, asset, session.active) {
        value = null
        if (session.active) value = withContext(Dispatchers.IO) { session.images.decode(card)?.asImageBitmap() }
    }
    val bitmap = image
    val shape = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
    if (bitmap == null) { Hint("图片尚未就绪"); return }
    val ratio = bitmap.width.toFloat() / bitmap.height
    val size = if (card.scaleMode == PanelScale.AUTO_RATIO) shape.heightIn(max = 800.dp).aspectRatio(ratio)
        else shape.height(card.heightDp.dp)
    Image(bitmap, "自选图片", modifier = size, contentScale = when (card.scaleMode) {
        PanelScale.CROP -> ContentScale.Crop
        PanelScale.FILL_BOUNDS -> ContentScale.FillBounds
        PanelScale.FIT, PanelScale.AUTO_RATIO -> ContentScale.Fit
    })
}

@Composable
private fun ActionsCard(session: Session, card: PanelCard, drag: PanelSort?) {
    val horizontal = card.type == PanelCardType.HORIZONTAL_ACTIONS
    val colors = MiuixTheme.colorScheme
    FlowRow(Modifier.fillMaxWidth(), maxItemsInEachRow = if (horizontal) 3 else 1,
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        card.actions.forEach { action ->
            key(action.id) {
                val move = if (drag == null) Modifier.clickable { session.runAction(action.kind) }
                else drag.source(PanelMove.Action(card.id, action)).then(drag.target(action.id, card.id))
                Box(Modifier.weight(1f).clip(RoundedCornerShape(15.dp)).background(colors.surfaceContainerHighest)
                    .then(move).padding(horizontal = 6.dp, vertical = if (horizontal) 16.dp else 12.dp)) {
                    ActionLabel(action.kind, horizontal, if (drag == null && !horizontal) "›" else "")
                    if (drag != null) {
                        Text("×", color = colors.onSurface, modifier = Modifier.align(if (horizontal) Alignment.TopEnd else Alignment.CenterEnd)
                            .clip(CircleShape).background(colors.surfaceContainer).clickable {
                                session.update { change { update(card.copy(actions = card.actions - action)) } }
                            }.padding(horizontal = 8.dp, vertical = 2.dp))
                    }
                }
            }
        }
    }
    if (drag != null) Box(drag.target("add:${card.id}", card.id).fillMaxWidth()) {
        Chip("＋ 添加操作") { session.update { actions(card.id) } }
    } else if (card.actions.isEmpty()) Hint("编辑卡片以添加快捷操作")
}

@Composable
internal fun ActionLabel(kind: PanelActionKind, horizontal: Boolean, trailing: String) {
    val colors = MiuixTheme.colorScheme
    val symbol = when (kind) {
        PanelActionKind.ADD_FRIEND -> "＋"
        PanelActionKind.SCAN -> "⌗"
        PanelActionKind.MOMENTS -> "◎"
        PanelActionKind.WALLET -> "¥"
        PanelActionKind.CHANNELS -> "▷"
        PanelActionKind.WECHAT_SETTINGS -> "⚙︎"
        PanelActionKind.FAVORITES -> "☆"
        PanelActionKind.WEKIT_SETTINGS -> "H"
        PanelActionKind.RESTART_WECHAT -> "↻"
        PanelActionKind.FORCE_STOP_WECHAT -> "□"
        PanelActionKind.MARK_ALL_READ -> "✓"
    }
    val icon: @Composable () -> Unit = {
        Box(Modifier.size(32.dp).clip(CircleShape).background(colors.primary.copy(alpha = 0.12f)),
            contentAlignment = Alignment.Center) {
            Text(symbol, fontSize = 19.sp, color = colors.primary, fontWeight = FontWeight.SemiBold)
        }
    }
    if (horizontal) Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        icon()
        Text(kind.title, fontSize = 12.sp, color = colors.onSurface)
    } else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        icon()
        Text(kind.title, modifier = Modifier.weight(1f), color = colors.onSurface, fontSize = 15.sp)
        Text(trailing, color = colors.onSurfaceVariantSummary, fontSize = 19.sp)
    }
}
