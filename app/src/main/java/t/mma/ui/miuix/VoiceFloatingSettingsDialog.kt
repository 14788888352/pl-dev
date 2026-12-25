package t.mma.ui.miuix

import android.app.Activity
import android.content.SharedPreferences
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import t.mma.hooks.items.voicepreview.VoiceFloatingPlaybackSession
import t.mma.hooks.items.voicepreview.VoiceFloatingPlayerView
import t.mma.hooks.items.voicepreview.VoiceFloatingStyle
import t.mma.hooks.items.voicepreview.VoiceFloatingArtwork
import t.mma.hooks.items.voicepreview.VoiceFloatingArtworkPicker
import t.mma.hooks.items.voicepreview.VoicePreviewSettings
import t.mma.preferences.HchatStorage
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** Uses the same embedded Miuix host as the player; it does not create an Activity or system window. */
object VoiceFloatingSettingsDialog {
    fun show(activity: Activity, onTakeoverChanged: (Boolean) -> Unit, onCollapse: () -> Unit,
             onDismiss: () -> Unit, onArtworkPicking: (Boolean) -> Unit = {}): VoiceForwardMiuixDialog.DialogHandle =
        VoiceForwardMiuixDialog.show(activity, onDismiss) { close ->
            NavigationBackHandler(rememberNavigationEventState(currentInfo = NavigationEventInfo.None),
                isBackEnabled = true, onBackCompleted = close)
            Settings(activity, onTakeoverChanged, { onCollapse(); close() }, close, onArtworkPicking)
        }

    @Composable
    private fun Settings(activity: Activity, onTakeoverChanged: (Boolean) -> Unit,
                         collapse: () -> Unit, close: () -> Unit, onArtworkPicking: (Boolean) -> Unit) {
        val prefs = remember(activity) { HchatStorage.preferences(activity, VoicePreviewSettings.PREFS_NAME) }
        var enabled by remember { mutableStateOf(false) }
        var takeover by remember { mutableStateOf(false) }
        var style by remember { mutableStateOf(VoiceFloatingStyle.STANDARD) }
        var artworkRevision by remember { mutableStateOf("") }
        var artwork by remember { mutableStateOf<VoiceFloatingArtwork.Image?>(null) }
        var hasArtwork by remember { mutableStateOf(false) }
        var busy by remember { mutableStateOf(false) }
        val picker = remember { arrayOfNulls<AutoCloseable>(1) }
        val alive = remember { java.util.concurrent.atomic.AtomicBoolean(true) }
        DisposableEffect(activity) {
            alive.set(true)
            onDispose { alive.set(false); picker[0]?.close(); onArtworkPicking(false) }
        }
        DisposableEffect(activity, artworkRevision) {
            hasArtwork = VoiceFloatingArtwork.hasImage(activity)
            val loading = VoiceFloatingArtwork.load(activity) { artwork = it }
            onDispose { loading.close(); artwork = null }
        }
        DisposableEffect(prefs) {
            var observing = true
            fun sync() {
                enabled = prefs.getBoolean(VoicePreviewSettings.KEY_FLOATING_ENABLE, VoicePreviewSettings.DEFAULT_FLOATING_ENABLE)
                takeover = prefs.getBoolean(VoicePreviewSettings.KEY_TAKEOVER_ENABLE, VoicePreviewSettings.DEFAULT_TAKEOVER_ENABLE)
                style = VoiceFloatingStyle.from(prefs.getString(VoicePreviewSettings.KEY_FLOATING_STYLE, VoicePreviewSettings.DEFAULT_FLOATING_STYLE))
                artworkRevision = prefs.getString(VoicePreviewSettings.KEY_FLOATING_ARTWORK, "").orEmpty()
            }
            val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
                activity.runOnUiThread { if (observing) sync() }
            }
            prefs.registerOnSharedPreferenceChangeListener(listener)
            sync()
            onDispose { observing = false; prefs.unregisterOnSharedPreferenceChangeListener(listener) }
        }
        val green = Color(0xFF07C160)
        val ink = MiuixTheme.colorScheme.onSurface
        val summary = MiuixTheme.colorScheme.onSurfaceVariantSummary
        val tile = ink.copy(alpha = .055f)
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .5f)).clickable(onClick = close)
            .statusBarsPadding().navigationBarsPadding(), contentAlignment = Alignment.Center) {
            Column(Modifier.padding(20.dp).widthIn(max = 520.dp).fillMaxWidth()
                .clip(RoundedCornerShape(28.dp)).background(MiuixTheme.colorScheme.surface)
                .clickable { }.verticalScroll(rememberScrollState()).padding(18.dp)) {
                Row(Modifier.fillMaxWidth().padding(bottom = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("语音悬浮窗设置", color = ink, fontSize = 19.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f))
                    Text("返回", color = summary, fontSize = 14.sp,
                        modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable(role = Role.Button, onClick = close).padding(10.dp))
                }
                SettingSwitch("悬浮窗播放", "收起面板或返回聊天列表后继续播放", enabled) {
                    prefs.edit().putBoolean(VoicePreviewSettings.KEY_FLOATING_ENABLE, it).apply()
                }
                Text("悬浮窗样式", color = summary, fontSize = 13.sp,
                    modifier = Modifier.padding(top = 18.dp, bottom = 10.dp))
                // Stable row-major 2×2 layout; selection only saves a style and never starts another player.
                VoiceFloatingStyle.entries.chunked(2).forEach { row ->
                    Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        row.forEach { option ->
                            val selected = style == option
                            Column(Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).background(tile)
                                .border(if (selected) 2.dp else 1.dp,
                                    if (selected) green else ink.copy(alpha = .10f), RoundedCornerShape(16.dp))
                                .semantics {
                                    contentDescription = "${option.label}样式"
                                    stateDescription = if (selected) "已选中" else "未选中"
                                }.clickable(role = Role.RadioButton) {
                                    prefs.edit().putString(VoicePreviewSettings.KEY_FLOATING_STYLE, option.key).apply()
                                }.padding(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                Box(Modifier.fillMaxWidth().height(82.dp), contentAlignment = Alignment.Center) {
                                    AndroidView(factory = { context -> VoiceFloatingPlayerView(context, preview = true) },
                                         update = { preview ->
                                             preview.style = option
                                             preview.recordArtwork = artwork?.bitmap
                                             preview.recordAnimation = artwork?.movie
                                            preview.state = VoiceFloatingPlaybackSession.Snapshot(
                                                preparedAudio = VoicePanelAudio("", "", 185_000, "", 0, 0),
                                                loading = false, ready = true, playing = true, position = 45_000)
                                        }, modifier = Modifier.aspectRatio(option.widthDp.toFloat() / option.heightDp,
                                            matchHeightConstraintsFirst = true))
                                }
                                Text(option.label, color = if (selected) green else ink, fontSize = 14.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                    modifier = Modifier.padding(top = 6.dp, bottom = 2.dp))
                            }
                        }
                    }
                }
                if (style == VoiceFloatingStyle.RECORD) {
                    Text("唱片图片", color = summary, fontSize = 13.sp,
                        modifier = Modifier.padding(top = 6.dp, bottom = 8.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(if (busy) "正在处理…" else if (hasArtwork) "更换图片" else "上传图片",
                            color = green, fontSize = 14.sp,
                            modifier = Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).background(tile)
                                .clickable(enabled = !busy, role = Role.Button) {
                                    busy = true
                                    onArtworkPicking(true)
                                    picker[0] = VoiceFloatingArtworkPicker.launch(activity) { success ->
                                        onArtworkPicking(false)
                                        if (alive.get()) {
                                             busy = false
                                             if (success == false) Toast.makeText(activity,
                                                 "图片导入失败，请检查图片格式、大小及下方 GIF 限制", Toast.LENGTH_LONG).show()
                                        }
                                    }
                                }.padding(13.dp))
                        Text("恢复默认", color = summary, fontSize = 14.sp,
                            modifier = Modifier.clip(RoundedCornerShape(12.dp)).background(tile)
                                .clickable(enabled = !busy && hasArtwork, role = Role.Button) {
                                    busy = true
                                    VoiceFloatingArtwork.clear(activity) { success ->
                                        if (alive.get()) {
                                            busy = false
                                            if (!success) Toast.makeText(activity, "恢复默认失败", Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                }.padding(13.dp))
                    }
                    Text("支持静态图片和 GIF 动图，居中裁切为圆形，仅保存在本机。图片不超过 16MB；GIF 画布不超过 2048×2048、256 帧，画布像素×帧数不超过 1677 万。点击唱臂播放／暂停。", color = summary,
                        fontSize = 11.sp, modifier = Modifier.padding(top = 7.dp, bottom = 12.dp))
                }
                Text("长按悬浮播放器后可自由拖动；仅点击播放时间胶囊返回完整面板。", color = summary,
                    fontSize = 12.sp, modifier = Modifier.padding(top = 3.dp, bottom = 14.dp))
                Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                    .background(green.copy(alpha = if (enabled) .16f else .06f))
                    .clickable(enabled = enabled, role = Role.Button, onClick = collapse).padding(15.dp),
                    contentAlignment = Alignment.Center) {
                    Text("收起到悬浮窗", color = green.copy(alpha = if (enabled) 1f else .4f), fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold)
                }
                Spacer(Modifier.height(16.dp))
                SettingSwitch("接管微信语音播放", "沿用现有语音气泡接管开关", takeover, onTakeoverChanged)
            }
        }
    }

    @Composable
    private fun SettingSwitch(title: String, description: String, checked: Boolean, changed: (Boolean) -> Unit) {
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
            .background(MiuixTheme.colorScheme.onSurface.copy(alpha = .055f)).padding(13.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 10.dp)) {
                Text(title, color = MiuixTheme.colorScheme.onSurface, fontSize = 15.sp)
                Text(description, color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
            }
            Switch(checked = checked, colors = HchatSwitchColors(), onCheckedChange = changed)
        }
    }
}
