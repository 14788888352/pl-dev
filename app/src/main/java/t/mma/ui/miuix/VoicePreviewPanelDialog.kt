package t.mma.ui.miuix

import android.app.Activity
import android.content.SharedPreferences
import android.content.res.Configuration
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import t.mma.hooks.items.voicepreview.VoicePreviewSettings
import t.mma.preferences.HchatStorage
import t.mma.utils.HLog
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/** Metadata describes the original message file, never the transcoded playback cache. */
data class VoicePanelAudio(
    val playablePath: String,
    val sourcePath: String,
    val realDurationMillis: Int,
    val format: String,
    val sampleRate: Int,
    val sourceBytes: Long,
    val pcmPath: String = "",
    val pcmSampleRate: Int = 24000,
    val retain: () -> AutoCloseable = { AutoCloseable { } }
)

object VoicePreviewPanelDialog {
    @Suppress("UNUSED_PARAMETER") // Keep the runtime call API; the shared preference is authoritative.
    fun show(
        activity: Activity,
        declaredDurationMillis: Int,
        sender: String,
        sentAtMillis: Long,
        takeoverEnabled: Boolean,
        onTakeoverChanged: (Boolean) -> Unit,
        prepareAudio: () -> VoicePanelAudio?,
        onDismiss: () -> Unit,
        onForward: ((VoicePanelAudio) -> Unit)? = null
    ): VoiceForwardMiuixDialog.DialogHandle {
        return VoiceForwardMiuixDialog.show(activity, onDismiss) { close ->
            NavigationBackHandler(
                state = rememberNavigationEventState(currentInfo = NavigationEventInfo.None),
                isBackEnabled = true,
                onBackCompleted = close
            )
            Panel(activity, declaredDurationMillis, sender, sentAtMillis,
                onTakeoverChanged, prepareAudio, close, onForward)
        }
    }

    @Composable
    private fun Panel(
        activity: Activity,
        declared: Int,
        sender: String,
        sentAtMillis: Long,
        onTakeoverChanged: (Boolean) -> Unit,
        prepareAudio: () -> VoicePanelAudio?,
        close: () -> Unit,
        onForward: ((VoicePanelAudio) -> Unit)?
    ) {
        val night = activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
            Configuration.UI_MODE_NIGHT_YES
        val background = if (night) Color(0xFF262A39) else Color(0xFFE5E9FC)
        val tile = if (night) Color(0xFF303444) else Color(0xFFEBECF7)
        val ink = if (night) Color(0xFFF0F1F7) else Color(0xFF24252E)
        val secondary = if (night) Color(0xFFBFC2D0) else Color(0xFF636571)
        val blue = Color(0xFF075ACC)
        var audio by remember { mutableStateOf<VoicePanelAudio?>(null) }
        var loading by remember { mutableStateOf(true) }
        var failure by remember { mutableStateOf("") }
        val prefs = remember(activity) { HchatStorage.preferences(activity, VoicePreviewSettings.PREFS_NAME) }
        var takeover by remember(prefs) {
            mutableStateOf(prefs.getBoolean(VoicePreviewSettings.KEY_TAKEOVER_ENABLE, VoicePreviewSettings.DEFAULT_TAKEOVER_ENABLE))
        }
        var player by remember { mutableStateOf<MediaPlayer?>(null) }
        var ready by remember { mutableStateOf(false) }
        var playing by remember { mutableStateOf(false) }
        var position by remember { mutableStateOf(0) }
        var speed by remember { mutableStateOf(1f) }
        var busy by remember { mutableStateOf(false) }
        val alive = remember { AtomicBoolean(true) }
        val foreground = remember { AtomicBoolean(activity.hasWindowFocus()) }
        val scope = rememberCoroutineScope()
        DisposableEffect(Unit) { onDispose { alive.set(false) } }
        LaunchedEffect(Unit) {
            try {
                audio = withContext(Dispatchers.IO) { prepareAudio() }
                if (audio == null) failure = "语音文件尚未下载或解码失败"
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                HLog.e("[Hchat:VoicePanel] 准备音频失败", error)
                failure = "语音解析失败"
            } finally { loading = false }
        }
        DisposableEffect(audio?.playablePath) {
            var disposed = false
            val media = audio?.let { MediaPlayer() }
            if (media != null) {
                player = media
                try {
                    media.setDataSource(audio!!.playablePath)
                    media.setOnPreparedListener {
                        if (!disposed) {
                            ready = true
                            try {
                                if (foreground.get()) { it.start(); playing = true }
                            }
                            catch (error: Throwable) {
                                failure = "播放失败"; HLog.e("[Hchat:VoicePanel] 启动播放失败", error)
                            }
                        }
                    }
                    media.setOnCompletionListener {
                        if (!disposed) { playing = false; position = audio?.realDurationMillis ?: 0 }
                    }
                    media.setOnErrorListener { _, what, extra ->
                        if (!disposed) { ready = false; playing = false; failure = "播放失败 ($what/$extra)" }
                        true
                    }
                    media.prepareAsync()
                } catch (error: Throwable) {
                    HLog.e("[Hchat:VoicePanel] 初始化播放器失败", error)
                    failure = "播放器加载失败"
                }
            }
            onDispose {
                disposed = true
                ready = false; playing = false
                media?.setOnPreparedListener(null)
                media?.setOnCompletionListener(null)
                media?.setOnErrorListener(null)
                runCatching { media?.release() }
                player = null
            }
        }
        LaunchedEffect(player, playing) {
            while (isActive && playing) {
                position = runCatching { player?.currentPosition ?: 0 }.getOrDefault(position)
                delay(100)
            }
        }
        fun pause() {
            if (ready && playing) runCatching { player?.pause() }
            playing = false
        }
        fun syncTakeoverFromPreferences() {
            // Takeover controls the next native click, never the lifetime of this panel.
            takeover = prefs.getBoolean(VoicePreviewSettings.KEY_TAKEOVER_ENABLE, VoicePreviewSettings.DEFAULT_TAKEOVER_ENABLE)
        }
        DisposableEffect(prefs) {
            val observing = AtomicBoolean(true)
            val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                if (key == null || key == VoicePreviewSettings.KEY_TAKEOVER_ENABLE) {
                    activity.runOnUiThread {
                        if (observing.get() && alive.get()) syncTakeoverFromPreferences()
                    }
                }
            }
            prefs.registerOnSharedPreferenceChangeListener(listener)
            syncTakeoverFromPreferences() // Cover writes between initial read and listener registration.
            onDispose {
                observing.set(false)
                prefs.unregisterOnSharedPreferenceChangeListener(listener)
            }
        }
        DisposableEffect(activity) {
            val callbacks = object : android.app.Application.ActivityLifecycleCallbacks {
                override fun onActivityCreated(owner: Activity, state: android.os.Bundle?) = Unit
                override fun onActivityStarted(owner: Activity) = Unit
                override fun onActivityResumed(owner: Activity) { if (owner === activity) foreground.set(true) }
                override fun onActivityPaused(owner: Activity) {
                    if (owner === activity) { foreground.set(false); pause() }
                }
                override fun onActivityStopped(owner: Activity) = Unit
                override fun onActivitySaveInstanceState(owner: Activity, state: android.os.Bundle) = Unit
                override fun onActivityDestroyed(owner: Activity) { if (owner === activity) close() }
            }
            activity.application.registerActivityLifecycleCallbacks(callbacks)
            onDispose { activity.application.unregisterActivityLifecycleCallbacks(callbacks) }
        }
        fun seek(fraction: Float) {
            val duration = audio?.realDurationMillis ?: return
            if (ready && duration > 0) runCatching {
                position = (fraction.coerceIn(0f, 1f) * duration).toInt()
                player?.seekTo(position)
            }.onFailure { HLog.e("[Hchat:VoicePanel] 跳转失败", it) }
        }
        fun forward() {
            val source = audio ?: return
            val callback = onForward ?: return
            if (busy) return
            pause(); busy = true
            // Pass the original source metadata, not the disposable playback/PCM cache.
            // Close first so the contact picker never overlaps this panel.
            close()
            activity.window.decorView.postOnAnimation {
                if (!activity.isFinishing && !activity.isDestroyed) {
                    try {
                        callback(source)
                    } catch (error: Throwable) {
                        HLog.e("[Hchat:VoicePanel] 转发失败", error)
                        Toast.makeText(activity, "转发失败：${error.message.orEmpty()}", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
        fun export(kind: String) {
            val source = audio ?: return
            if (busy) return
            pause(); busy = true
            scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                val staged = java.util.concurrent.atomic.AtomicReference<java.io.File?>(null)
                var handedOff = false
                val lease = source.retain()
                try {
                    val file = withContext(Dispatchers.IO) {
                        VoicePanelFiles.stage(activity, source, kind).also { staged.set(it) }
                    }
                    handedOff = true
                    // The document picker receives an independent file only after full panel disposal.
                    close()
                    activity.window.decorView.postOnAnimation {
                        if (!activity.isFinishing && !activity.isDestroyed) VoicePanelFiles.export(activity, file, kind)
                        else file.delete()
                    }
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (error: Throwable) {
                    HLog.e("[Hchat:VoicePanel] 导出准备失败", error)
                    if (alive.get()) Toast.makeText(activity, "导出失败：${error.message.orEmpty()}", Toast.LENGTH_LONG).show()
                } finally {
                    lease.close()
                    if (!handedOff) staged.get()?.delete()
                    busy = false
                }
            }
        }
        val duration = audio?.realDurationMillis ?: 0
        val mismatch = duration > 0 && declared > 0 && abs(duration.toLong() - declared.toLong()) > 600L
        Box(
            Modifier.fillMaxSize().background(Color.Black.copy(alpha = .56f))
                .clickable { close() }.statusBarsPadding().navigationBarsPadding(),
            contentAlignment = Alignment.Center
        ) {
            Column(
                Modifier.padding(horizontal = 24.dp, vertical = 20.dp).widthIn(max = 520.dp)
                    .fillMaxWidth().clip(RoundedCornerShape(30.dp)).background(background)
                    .clickable { /* Consume taps inside the panel. */ }
                    .verticalScroll(rememberScrollState()).padding(16.dp)
            ) {
                Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("语音消息播放器", color = ink, fontSize = 19.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f))
                    Text("×", color = ink, fontSize = 28.sp, modifier = Modifier.size(40.dp)
                        .clickable(onClick = close).padding(start = 10.dp))
                }
                Divider(ink)
                if (mismatch) {
                    Row(Modifier.padding(top = 12.dp).fillMaxWidth().clip(RoundedCornerShape(15.dp))
                        .background(if (night) Color(0xFF622F34) else Color(0xFFFFDAD6)).padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text("⚠", color = Color(0xFFAE2531), fontSize = 24.sp, modifier = Modifier.padding(end = 10.dp))
                        Column {
                            Text("语音时长与声明不符", color = if (night) Color(0xFFFFC9CC) else Color(0xFF9F1323),
                                fontSize = 16.sp, fontWeight = FontWeight.Bold)
                            Text("气泡 ${seconds(declared)} 秒 · 真实 ${seconds(duration)} 秒",
                                color = if (night) Color(0xFFFFC9CC) else Color(0xFFA23742), fontSize = 13.sp)
                        }
                    }
                }
                if (loading || failure.isNotEmpty()) {
                    Text(if (loading) "正在解析真实语音时长…" else failure, color = secondary, fontSize = 13.sp,
                        modifier = Modifier.padding(vertical = 12.dp))
                }
                Column(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 10.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(46.dp).clip(CircleShape).background(blue.copy(alpha = .12f))
                            .semantics { contentDescription = if (playing) "暂停" else "播放" }
                            .clickable(enabled = ready, role = Role.Button) {
                                if (playing) pause() else runCatching {
                                    if (position >= duration) { player?.seekTo(0); position = 0 }
                                    player?.start(); playing = true
                                }.onFailure { failure = "播放失败" }
                            }, contentAlignment = Alignment.Center) {
                            Canvas(Modifier.size(24.dp)) { drawPlaybackGlyph(playing, blue) }
                        }
                        Spacer(Modifier.width(8.dp))
                        PlaybackTimes(position, duration, secondary, Modifier.weight(1f))
                    }
                    // A dedicated full-width row: neither time label participates in track measurement.
                    Canvas(Modifier.fillMaxWidth().height(40.dp).padding(horizontal = 12.dp)
                        .pointerInput(ready, duration) {
                            detectTapGestures { if (ready) seek(it.x / size.width.coerceAtLeast(1)) }
                        }.pointerInput(ready, duration) {
                            detectDragGestures { change, _ ->
                                if (ready) { change.consume(); seek(change.position.x / size.width.coerceAtLeast(1)) }
                            }
                        }) {
                        drawTimeline(clampedPosition(position, duration), duration, blue)
                    }
                }
                Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    listOf(.5f, .75f, 1f, 1.5f, 2f).forEach { rate ->
                        Box(Modifier.weight(1f).clip(RoundedCornerShape(20.dp))
                            .background(if (speed == rate) blue.copy(alpha = .10f) else tile)
                            .clickable(enabled = ready) {
                                val media = player ?: return@clickable
                                try {
                                    val wasPlaying = playing
                                    media.playbackParams = PlaybackParams().setSpeed(rate).setPitch(1f)
                                    if (!wasPlaying) media.pause()
                                    speed = rate
                                } catch (error: Throwable) { HLog.e("[Hchat:VoicePanel] 倍速调整失败", error) }
                            }.padding(vertical = 9.dp), contentAlignment = Alignment.Center) {
                            Text("${rate}×", color = if (speed == rate) blue else secondary, fontSize = 12.sp,
                                fontWeight = if (speed == rate) FontWeight.Bold else FontWeight.Normal)
                        }
                    }
                }
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(tile).padding(12.dp)) {
                    MetadataRow("真实时长", if (duration > 0) time(duration) else "—", "声明时长",
                        if (declared > 0) time(declared) else "未知", ink, secondary)
                    MetadataRow("格式", audio?.format ?: "—", "采样率",
                        audio?.sampleRate?.takeIf { it > 0 }?.let { "$it Hz" } ?: "—", ink, secondary)
                    MetadataRow("实际码率", if (duration > 0) "${audio!!.sourceBytes * 8 / duration} kbps" else "—",
                        "文件大小", audio?.sourceBytes?.let { String.format(Locale.US, "%.1f KB", it / 1024.0) } ?: "—", ink, secondary)
                    MetadataRow("发送者", sender.ifBlank { "未知" }, "发送时间",
                        if (sentAtMillis > 0) SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(sentAtMillis)) else "未知", ink, secondary)
                }
                Row(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 14.dp)
                    .clip(RoundedCornerShape(15.dp)).background(tile).padding(horizontal = 12.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("接管微信语音播放", color = ink, fontSize = 15.sp, modifier = Modifier.weight(1f))
                    Switch(checked = takeover, onCheckedChange = { value ->
                        if (value != takeover) {
                            try {
                                onTakeoverChanged(value)
                            } catch (error: Throwable) {
                                HLog.e("[Hchat:VoicePanel] 保存接管开关失败", error)
                                Toast.makeText(activity, "开关保存失败", Toast.LENGTH_SHORT).show()
                            } finally {
                                syncTakeoverFromPreferences()
                            }
                        }
                    })
                }
                Divider(ink)
                BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 4.dp)) {
                    val canExport = audio != null && !busy
                    val canForward = audio != null && !busy && onForward != null
                    if (maxWidth >= 320.dp) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Action("下载 WAV", blue, canExport, Modifier.weight(1f)) { export("wav") }
                            Action("下载 MP3", blue, canExport, Modifier.weight(1f)) { export("mp3") }
                            Action("转发", blue, canForward, Modifier.weight(1f)) { forward() }
                        }
                    } else {
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Action("下载 WAV", blue, canExport, Modifier.fillMaxWidth()) { export("wav") }
                            Action("下载 MP3", blue, canExport, Modifier.fillMaxWidth()) { export("mp3") }
                            Action("转发", blue, canForward, Modifier.fillMaxWidth()) { forward() }
                        }
                    }
                }
            }
        }
    }

    private fun DrawScope.drawPlaybackGlyph(playing: Boolean, color: Color) {
        if (playing) {
            val barSize = Size(size.width * .16f, size.height * .5f)
            drawRect(color, Offset(size.width * .28f, size.height * .25f), barSize)
            drawRect(color, Offset(size.width * .56f, size.height * .25f), barSize)
        } else {
            // The filled triangle's centroid, not its bounding box, is exactly at the canvas center.
            val triangle = Path().apply {
                moveTo(size.width * .36f, size.height * .25f)
                lineTo(size.width * .36f, size.height * .75f)
                lineTo(size.width * .78f, size.height * .5f)
                close()
            }
            drawPath(triangle, color)
        }
    }

    private fun clampedPosition(position: Int, duration: Int): Int {
        return position.coerceIn(0, duration.coerceAtLeast(0))
    }

    private fun DrawScope.drawTimeline(position: Int, duration: Int, color: Color) {
        val progress = if (duration > 0) clampedPosition(position, duration).toFloat() / duration else 0f
        val y = size.height / 2
        val x = size.width * progress.coerceIn(0f, 1f)
        drawLine(color.copy(alpha = .10f), Offset(0f, y), Offset(size.width, y), 12.dp.toPx())
        drawLine(color, Offset(0f, y), Offset(x, y), 12.dp.toPx())
        drawLine(color, Offset(x, y - 16.dp.toPx()), Offset(x, y + 16.dp.toPx()), 3.dp.toPx())
    }

    private fun timeSlotHeightPx(duration: Int, measureHeight: (String) -> Int): Int {
        // Equal-width decimal digits have identical wrapping opportunities for each minute-digit count.
        // Measure every possible formatted shape, including the actual duration, with real TextMeasurer.
        val minuteDigits = (duration.coerceAtLeast(0) / 60000).toString().length
        return (1..minuteDigits).maxOf { measureHeight("8".repeat(it) + ":88.8") }
            .coerceAtLeast(measureHeight(time(duration)))
    }

    @Composable private fun PlaybackTimes(position: Int, duration: Int, color: Color, modifier: Modifier) {
        val durationText = time(duration)
        val timeStyle = TextStyle(fontSize = 12.sp, lineHeight = 16.sp,
            fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Normal)
        val textMeasurer = rememberTextMeasurer()
        // Measured with the actual density/fontScale/resolved monospace font, never a character-width guess.
        // The only changing label is clamped to duration, so its formatted length cannot exceed this slot.
        val slotWidthPx = remember(durationText, timeStyle, textMeasurer) {
            maxOf(textMeasurer.measure(durationText, style = timeStyle, softWrap = false, maxLines = 1).size.width,
                textMeasurer.measure("0:00.0", style = timeStyle, softWrap = false, maxLines = 1).size.width)
        }
        val slotWidth = with(LocalDensity.current) { slotWidthPx.toDp() }
        val positionText = time(clampedPosition(position, duration))
        BoxWithConstraints(modifier) {
            if (slotWidth * 2 + 8.dp <= maxWidth) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(positionText, color = color, style = timeStyle, modifier = Modifier.width(slotWidth),
                        textAlign = TextAlign.Start, maxLines = 1, softWrap = false)
                    Text(durationText, color = color, style = timeStyle, modifier = Modifier.width(slotWidth),
                        textAlign = TextAlign.End, maxLines = 1, softWrap = false)
                }
            } else {
                // Reserve both wrapped slots independently of position, keeping the track's y stable too.
                val slotHeightPx = remember(duration, timeStyle, textMeasurer, constraints.maxWidth) {
                    timeSlotHeightPx(duration) { sample ->
                        textMeasurer.measure(sample, style = timeStyle, softWrap = true,
                            constraints = Constraints(maxWidth = constraints.maxWidth)).size.height
                    }
                }
                val slotHeight = with(LocalDensity.current) { slotHeightPx.toDp() }
                Column(Modifier.fillMaxWidth()) {
                    Text(positionText, color = color, style = timeStyle,
                        modifier = Modifier.fillMaxWidth().height(slotHeight),
                        textAlign = TextAlign.Start, softWrap = true)
                    Text(durationText, color = color, style = timeStyle,
                        modifier = Modifier.fillMaxWidth().height(slotHeight),
                        textAlign = TextAlign.End, softWrap = true)
                }
            }
        }
    }

    @Composable private fun Divider(ink: Color) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(ink.copy(alpha = .13f)))
    }
    @Composable private fun Action(label: String, color: Color, enabled: Boolean,
        modifier: Modifier = Modifier, click: () -> Unit) {
        Box(modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(percent = 50))
            .background(color.copy(alpha = if (enabled) .12f else .06f))
            .clickable(enabled = enabled, onClick = click).padding(horizontal = 12.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center) {
            Text(label, color = if (enabled) color else color.copy(alpha = .4f), fontSize = 12.sp)
        }
    }
    @Composable private fun MetadataRow(a: String, av: String, b: String, bv: String, ink: Color, secondary: Color) {
        Row(Modifier.fillMaxWidth().padding(vertical = 7.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(a, color = secondary, fontSize = 11.sp)
                Text(av, color = ink, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f))
            }
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(b, color = secondary, fontSize = 11.sp)
                Text(bv, color = ink, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f))
            }
        }
    }
    private fun time(ms: Int): String = String.format(Locale.US, "%d:%02d.%d",
        ms.coerceAtLeast(0) / 60000, ms.coerceAtLeast(0) / 1000 % 60, ms.coerceAtLeast(0) / 100 % 10)
    private fun seconds(ms: Int): String = String.format(Locale.US, "%.1f", ms / 1000.0)
}
