package t.mma.ui.miuix

import android.app.Activity
import android.app.Application
import android.media.MediaPlayer
import android.os.Bundle
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import t.mma.hooks.items.chatinputmenu.TiantianMusicLinks
import t.mma.hooks.items.tiantianmusic.TiantianMusicAudioProcessor as Audio
import t.mma.utils.HLog
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** Local editor, intentionally independent from the old script and group manager. */
internal object TiantianMusicDialog {
    fun show(
        activity: Activity,
        talker: String,
        isAllowed: () -> Boolean,
        onPickAudio: (((Audio.Track?) -> Unit) -> Unit),
        onFindChorus: (Audio.Track, (Audio.Clip?) -> Unit) -> Unit,
        onPreview: (Audio.Track, Long, Long, Boolean, (File?) -> Unit) -> Unit,
        onReleaseFile: (File) -> Unit,
        onSendVoice: (Audio.Track, Long, Long, Boolean, (Boolean) -> Unit) -> Unit,
        onSendAudioFile: (Audio.Track, String, (Boolean) -> Unit) -> Unit,
        onSendMusicLink: (String, String, String, String, (Boolean) -> Unit) -> Unit,
        onDismiss: () -> Unit
    ): VoiceForwardMiuixDialog.DialogHandle = VoiceForwardMiuixDialog.showPanel(
        activity, "天天动听", 0.76f, onDismiss
    ) { close ->
        var track by remember { mutableStateOf<Audio.Track?>(null) }
        var start by remember { mutableLongStateOf(0) }
        var end by remember { mutableLongStateOf(0) }
        var dynamic by remember { mutableStateOf(false) }
        var status by remember { mutableStateOf("请选择本地或你提供的音频 · 最大 64 MiB / 1 小时") }
        var busy by remember { mutableStateOf("") }
        var title by remember { mutableStateOf("") }
        var artist by remember { mutableStateOf("") }
        var webpageUrl by remember { mutableStateOf("") }
        var musicDataUrl by remember { mutableStateOf("") }
        var player by remember { mutableStateOf<MediaPlayer?>(null) }
        var previewFile by remember { mutableStateOf<File?>(null) }
        var playing by remember { mutableStateOf(false) }
        val alive = remember { AtomicBoolean(true) }
        val foreground = remember { AtomicBoolean(true) }
        val generation = remember { AtomicLong() }

        fun stop() {
            generation.incrementAndGet()
            runCatching { player?.release() }.onFailure { HLog.e("[Hchat:TiantianMusic] 释放试听失败", it) }
            player = null; playing = false
            previewFile?.let(onReleaseFile); previewFile = null
        }
        fun ready() = alive.get() && foreground.get() && isAllowed()

        DisposableEffect(activity) {
            val lifecycle = object : Application.ActivityLifecycleCallbacks {
                override fun onActivityCreated(owner: Activity, state: Bundle?) = Unit
                override fun onActivityStarted(owner: Activity) = Unit
                override fun onActivityResumed(owner: Activity) { if (owner === activity) foreground.set(true) }
                override fun onActivityPaused(owner: Activity) { if (owner === activity) { foreground.set(false); stop() } }
                override fun onActivityStopped(owner: Activity) = Unit
                override fun onActivitySaveInstanceState(owner: Activity, state: Bundle) = Unit
                override fun onActivityDestroyed(owner: Activity) { if (owner === activity) close() }
            }
            activity.application.registerActivityLifecycleCallbacks(lifecycle)
            onDispose {
                alive.set(false); stop(); track?.file?.let(onReleaseFile)
                activity.application.unregisterActivityLifecycleCallbacks(lifecycle)
            }
        }

        fun pick() {
            if (busy.isNotEmpty() || !ready()) return
            stop(); busy = "导入"
            onPickAudio { selected ->
                if (!alive.get()) { selected?.file?.let(onReleaseFile); return@onPickAudio }
                busy = ""
                if (selected == null) { status = "未导入音频：已取消或格式/时长不受支持"; return@onPickAudio }
                track?.file?.let(onReleaseFile); track = selected
                start = 0; end = minOf(60_000, selected.durationMs); title = selected.title
                status = "已载入 ${selected.format} · ${time(selected.durationMs)}"
            }
        }
        fun preview() {
            if (playing) { stop(); return }
            val selected = track ?: return
            if (busy.isNotEmpty() || !ready()) return
            stop(); busy = "试听"
            val token = generation.get()
            onPreview(selected, start, end, dynamic) { file ->
                if (alive.get()) busy = ""
                if (file == null) { if (alive.get()) status = "试听生成失败"; return@onPreview }
                if (!ready() || generation.get() != token) { onReleaseFile(file); return@onPreview }
                previewFile = file
                runCatching {
                    MediaPlayer().also { next ->
                        player = next
                        next.setDataSource(file.absolutePath)
                        next.setOnPreparedListener {
                            if (ready() && generation.get() == token) { it.start(); playing = true } else stop()
                        }
                        next.setOnCompletionListener { stop() }
                        next.setOnErrorListener { _, _, _ -> status = "试听失败"; stop(); true }
                        next.prepareAsync()
                    }
                }.onFailure { HLog.e("[Hchat:TiantianMusic] 试听失败", it); status = "试听失败"; stop() }
            }
        }
        fun sent(ok: Boolean, label: String) {
            if (!alive.get()) return
            busy = ""; status = if (ok) "${label}已提交" else "${label}发送失败"
            if (ok) close()
        }

        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("本地音频编辑与发送", fontWeight = FontWeight.Medium)
            Text("不内置搜索或音源解析；卡片使用你提供的 HTTPS 链接。", fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            Text(if (busy.isEmpty()) status else "正在${busy}…", fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            ActionRow("选择音频 / 自定义语音包", track?.title ?: "系统文件选择器", busy.isEmpty(), ::pick)
            track?.let { selected ->
                CardBlock {
                    Text("${selected.format} · ${time(selected.durationMs)}", fontWeight = FontWeight.Medium)
                    Text("选段 ${time(start)} — ${time(end)} · 最长 60 秒", fontSize = 12.sp)
                    val maxStart = (selected.durationMs - 1).coerceAtLeast(0)
                    Slider(start.toFloat(), onValueChange = {
                        stop(); start = it.toLong().coerceIn(0, maxStart)
                        end = end.coerceIn(start + 1, minOf(selected.durationMs, start + 60_000))
                    }, valueRange = 0f..maxStart.coerceAtLeast(1).toFloat(),
                        enabled = busy.isEmpty() && maxStart > 0)
                    val maxEnd = minOf(selected.durationMs, start + 60_000)
                    val endRangeMax = maxOf(maxEnd, start + 2)
                    Slider(end.toFloat(), onValueChange = {
                        stop(); end = it.toLong().coerceIn(start + 1, maxEnd)
                    }, valueRange = (start + 1).toFloat()..endRangeMax.toFloat(),
                        enabled = busy.isEmpty() && maxEnd > start + 1)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TextButton(text = "智能找副歌", enabled = busy.isEmpty(), modifier = Modifier.weight(1f), onClick = {
                            if (ready()) {
                                stop(); busy = "分析副歌"
                                onFindChorus(selected) { clip ->
                                    if (alive.get()) {
                                        busy = ""
                                        if (clip == null) status = "分析失败" else {
                                            start = clip.startMs; end = clip.endMs
                                            status = "已按能量/纹理定位片段（启发式，可手动调整）"
                                        }
                                    }
                                }
                            }
                        })
                        TextButton(text = if (playing) "停止" else "试听选段", enabled = busy.isEmpty(), modifier = Modifier.weight(1f), onClick = ::preview)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TextButton(text = if (!dynamic) "不额外增强 ✓" else "不额外增强", enabled = busy.isEmpty(), modifier = Modifier.weight(1f), onClick = { stop(); dynamic = false })
                        TextButton(text = if (dynamic) "动态增强 ✓" else "动态增强", enabled = busy.isEmpty(), modifier = Modifier.weight(1f), onClick = { stop(); dynamic = true })
                    }
                    Text("原音不额外增强；试听和语音同选段/效果，转语音仍会编码为 24 kHz 单声道 Silk。", fontSize = 11.sp)
                }
                ActionRow("发送语音", if (dynamic) "当前选段 · 动态增强" else "当前选段 · 不额外增强", busy.isEmpty()) {
                    if (ready()) { stop(); busy = "发送语音"; onSendVoice(selected, start, end, dynamic) { sent(it, "语音") } }
                }
                ActionRow("发送本地音频", "完整原文件 · 不受选段影响", busy.isEmpty()) {
                    if (ready()) { stop(); busy = "发送文件"; onSendAudioFile(selected, selected.title) { sent(it, "文件") } }
                }
            }
            CardBlock {
                Text("音乐卡片（可选）", fontWeight = FontWeight.Medium)
                Field("标题", title, busy.isEmpty()) { title = it }
                Field("歌手/描述", artist, busy.isEmpty()) { artist = it }
                Field("音乐分享页 HTTPS 地址", webpageUrl, busy.isEmpty(), KeyboardType.Uri) { webpageUrl = it }
                Field("音频播放 HTTPS 地址", musicDataUrl, busy.isEmpty(), KeyboardType.Uri) { musicDataUrl = it }
                Text("两项都填写你明确提供的地址；不会探测、抓取或猜测播放链接。", fontSize = 11.sp)
                TextButton(text = "发送音乐卡片", enabled = busy.isEmpty() && TiantianMusicLinks.valid(webpageUrl.trim()) &&
                    TiantianMusicLinks.valid(musicDataUrl.trim()) && title.isNotBlank(), modifier = Modifier.fillMaxWidth(), onClick = {
                    if (ready()) { stop(); busy = "发送卡片"; onSendMusicLink(webpageUrl.trim(), musicDataUrl.trim(), title.trim(), artist.trim()) { sent(it, "卡片") } }
                })
            }
            TextButton(text = "关闭", modifier = Modifier.fillMaxWidth(), onClick = close)
        }
    }

    @Composable private fun CardBlock(content: @Composable ColumnScope.() -> Unit) {
        Column(Modifier.fillMaxWidth().background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.06f), RoundedCornerShape(16.dp)).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp), content = content)
    }
    @Composable private fun ActionRow(label: String, summary: String, enabled: Boolean, onClick: () -> Unit) {
        Row(Modifier.fillMaxWidth().background(MiuixTheme.colorScheme.primary.copy(alpha = if (enabled) 0.08f else 0.03f), RoundedCornerShape(14.dp))
            .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(label, color = MiuixTheme.colorScheme.onSurface, fontWeight = FontWeight.Medium)
                Text(summary, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, fontSize = 12.sp)
            }
            Text("›", color = MiuixTheme.colorScheme.primary, fontSize = 22.sp)
        }
    }
    @Composable private fun Field(label: String, value: String, enabled: Boolean, keyboard: KeyboardType = KeyboardType.Text, onChange: (String) -> Unit) {
        Text(label, fontSize = 12.sp)
        BasicTextField(value, onChange, enabled = enabled, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = keyboard),
            textStyle = TextStyle(color = MiuixTheme.colorScheme.onSurface, fontSize = 13.sp),
            modifier = Modifier.fillMaxWidth().background(MiuixTheme.colorScheme.background, RoundedCornerShape(8.dp)).padding(8.dp))
    }
    private fun time(value: Long) = String.format(Locale.ROOT, "%d:%02d", value / 60_000, value / 1_000 % 60)
}
