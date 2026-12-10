package t.mma.ui.miuix

import android.app.Activity
import android.content.SharedPreferences
import android.content.res.Configuration
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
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
        val background = if (night) Color(0xF2232428) else Color(0xF2F7F8FB)
        val tile = if (night) Color.White.copy(alpha = .045f) else Color.Black.copy(alpha = .035f)
        val ink = if (night) Color(0xFFF5F5F7) else Color(0xFF22252D)
        val secondary = if (night) Color(0xFFC0C1C8) else Color(0xFF595F6B)
        val outline = ink.copy(alpha = if (night) .22f else .16f)
        val blue = if (night) Color(0xFF8DB8FF) else Color(0xFF155CC5)
        val selectedBlue = if (night) Color(0xFF3D609C) else Color(0xFF2365CA)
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
        val panelVisible by rememberPanelVisible(activity)
        val scope = rememberCoroutineScope()
        DisposableEffect(Unit) { onDispose { alive.set(false) } }
        LaunchedEffect(Unit) {
            try {
                audio = withContext(Dispatchers.IO) { prepareAudio() }
                if (audio == null) failure = "语音文件尚未下载完成，请稍后重试"
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                HLog.e("[Hchat:VoicePanel] 准备音频失败", error)
                failure = preparationFailureMessage(error)
            } finally { loading = false }
        }
        DisposableEffect(audio?.playablePath) {
            var disposed = false
            val media = audio?.let {
                try { MediaPlayer() }
                catch (error: Throwable) {
                    HLog.e("[Hchat:VoicePanel] 创建播放器失败", error)
                    ready = false; playing = false
                    failure = "播放器加载失败"
                    null
                }
            }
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
                    ready = false; playing = false
                    failure = "播放器加载失败"
                }
            }
            onDispose {
                if (!disposed) {
                    disposed = true
                    ready = false; playing = false
                    runCatching { media?.setOnPreparedListener(null) }
                    runCatching { media?.setOnCompletionListener(null) }
                    runCatching { media?.setOnErrorListener(null) }
                    runCatching { media?.release() }
                    player = null
                }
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
                    .border(1.dp, outline, RoundedCornerShape(30.dp))
                    .clickable { /* Consume taps inside the panel. */ }
                    .verticalScroll(rememberScrollState()).padding(16.dp)
            ) {
                Row(Modifier.fillMaxWidth().padding(bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("语音消息播放器", color = ink, fontSize = 19.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f))
                    Box(Modifier.size(38.dp).clip(CircleShape).background(tile)
                        .border(1.dp, outline, CircleShape)
                        .semantics { contentDescription = "关闭语音消息播放器" }
                        .clickable(role = Role.Button, onClick = close), contentAlignment = Alignment.Center) {
                        Canvas(Modifier.size(18.dp)) {
                            drawLine(ink, Offset(size.width * .2f, size.height * .2f),
                                Offset(size.width * .8f, size.height * .8f), 2.dp.toPx(), StrokeCap.Round)
                            drawLine(ink, Offset(size.width * .8f, size.height * .2f),
                                Offset(size.width * .2f, size.height * .8f), 2.dp.toPx(), StrokeCap.Round)
                        }
                    }
                }
                Divider(ink)
                if (mismatch) {
                    val warning = if (night) Color(0xFFFF747D) else Color(0xFFB32035)
                    Row(Modifier.padding(top = 12.dp).fillMaxWidth().clip(RoundedCornerShape(15.dp))
                        .background(if (night) Color(0x994F202B) else Color(0xFFFFE2E5)).padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Canvas(Modifier.padding(end = 10.dp).size(24.dp)) {
                            val triangle = Path().apply {
                                moveTo(size.width / 2f, 1.dp.toPx())
                                lineTo(size.width - 1.dp.toPx(), size.height - 2.dp.toPx())
                                // Panel.close is a lexical function value; close this Path explicitly.
                                lineTo(1.dp.toPx(), size.height - 2.dp.toPx()); this.close()
                            }
                            drawPath(triangle, warning, style = Stroke(1.5.dp.toPx()))
                            drawLine(warning, Offset(size.width / 2f, size.height * .35f),
                                Offset(size.width / 2f, size.height * .62f), 1.5.dp.toPx(), StrokeCap.Round)
                            drawCircle(warning, 1.dp.toPx(), Offset(size.width / 2f, size.height * .77f))
                        }
                        Column(Modifier.weight(1f)) {
                            Text("语音时长与声明不符", color = warning, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                            Text("气泡 ${seconds(declared)} 秒 · 真实 ${seconds(duration)} 秒",
                                color = warning, fontSize = 12.sp)
                        }
                    }
                }
                if (loading || failure.isNotEmpty()) {
                    Text(if (loading) "正在解析真实语音时长…" else failure, color = secondary, fontSize = 13.sp,
                        modifier = Modifier.padding(vertical = 12.dp))
                }
                Column(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 10.dp)
                    .clip(RoundedCornerShape(18.dp)).background(tile)
                    .border(1.dp, outline, RoundedCornerShape(18.dp)).padding(12.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(46.dp).clip(CircleShape).background(ink.copy(alpha = .10f))
                            .semantics { contentDescription = if (playing) "暂停" else "播放" }
                            .clickable(enabled = ready, role = Role.Button) {
                                if (playing) pause() else runCatching {
                                    if (position >= duration) { player?.seekTo(0); position = 0 }
                                    player?.start(); playing = true
                                }.onFailure { failure = "播放失败" }
                            }, contentAlignment = Alignment.Center) {
                            Canvas(Modifier.size(24.dp)) { drawPlaybackGlyph(playing, ink) }
                        }
                        Spacer(Modifier.width(12.dp))
                        PlaybackTimeline(position, duration, ready, panelVisible, blue, secondary, Modifier.weight(1f)) { seek(it) }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    listOf(.5f, .75f, 1f, 1.5f, 2f).forEach { rate ->
                        Box(Modifier.weight(1f).clip(RoundedCornerShape(20.dp))
                            .background(if (speed == rate) selectedBlue else ink.copy(alpha = .08f))
                            .border(1.dp, if (speed == rate) blue.copy(alpha = .3f) else Color.Transparent, RoundedCornerShape(20.dp))
                            .clickable(enabled = ready, role = Role.Button) {
                                val media = player ?: return@clickable
                                try {
                                    val wasPlaying = playing
                                    media.playbackParams = PlaybackParams().setSpeed(rate).setPitch(1f)
                                    if (!wasPlaying) media.pause()
                                    speed = rate
                                } catch (error: Throwable) { HLog.e("[Hchat:VoicePanel] 倍速调整失败", error) }
                            }.padding(vertical = 9.dp), contentAlignment = Alignment.Center) {
                            Text("${rate}×", color = if (speed == rate) Color.White else ink, fontSize = 12.sp,
                                fontWeight = if (speed == rate) FontWeight.Bold else FontWeight.Normal)
                        }
                    }
                }
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(tile)
                    .border(1.dp, outline, RoundedCornerShape(18.dp)).padding(10.dp)) {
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
                Row(Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val canExport = audio != null && !busy
                    val canForward = audio != null && !busy && onForward != null
                    Action("下载 WAV", blue, canExport, Modifier.weight(1f)) { export("wav") }
                    Action("下载 MP3", blue, canExport, Modifier.weight(1f)) { export("mp3") }
                    Action("转发", blue, canForward, Modifier.weight(1f)) { forward() }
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

    private fun timelineProgress(position: Int, duration: Int): Float {
        return if (duration > 0) clampedPosition(position, duration).toFloat() / duration else 0f
    }

    private fun seekFraction(x: Float, width: Float): Float {
        return if (x.isFinite() && width.isFinite() && width > 0f) (x / width).coerceIn(0f, 1f) else 0f
    }

    private fun waveAnimationEnabled(visible: Boolean, ready: Boolean, position: Int, duration: Int): Boolean {
        return visible && ready && duration > 0 && clampedPosition(position, duration) < duration
    }

    private fun wavePhaseAfterFrame(phase: Float, elapsedNanos: Long): Float {
        val start = if (phase.isFinite()) phase.toDouble() else 0.0
        val turns = elapsedNanos.coerceAtLeast(0L).toDouble() / 1_600_000_000.0
        return (((start + turns) % 1.0 + 1.0) % 1.0).toFloat()
    }

    /** Decorative sine, never audio analysis; both ends taper to the straight center line. */
    private fun timelineWavePoints(
        width: Float, height: Float, progress: Float, phase: Float,
        amplitude: Float, wavelength: Float, stroke: Float
    ): List<Offset> {
        if (!width.isFinite() || !height.isFinite() || width <= 0f || height <= 0f) return emptyList()
        val fraction = if (progress.isFinite()) progress.coerceIn(0f, 1f) else 0f
        val startX = width * fraction
        val remaining = width - startX
        if (remaining <= 0f) return emptyList()
        val safeStroke = if (stroke.isFinite()) stroke.coerceIn(0f, height) else 0f
        val limit = minOf((height - safeStroke) / 2f, remaining / 4f)
        val peak = if (amplitude.isFinite()) amplitude.coerceIn(0f, limit) else 0f
        val period = if (wavelength.isFinite() && wavelength > 0f) wavelength else 1f
        val turn = if (phase.isFinite()) phase.toDouble() else 0.0
        val segments = kotlin.math.ceil(remaining.toDouble() / 2.0).toInt().coerceIn(1, 2048)
        val ramp = minOf(12f, remaining / 2f)
        return (0..segments).map { index ->
            val distance = remaining * (index.toFloat() / segments)
            val edge = minOf(distance / ramp, (remaining - distance) / ramp, 1f).coerceIn(0f, 1f)
            val envelope = edge * edge * (3f - 2f * edge)
            val sine = kotlin.math.sin(((startX + distance).toDouble() / period - turn) * 2.0 * Math.PI)
            val y = if (index == 0 || index == segments) height / 2f
                else height / 2f + (peak * envelope * sine).toFloat()
            Offset(startX + distance, y)
        }
    }

    private fun DrawScope.drawTimeline(position: Int, duration: Int, phase: Float, color: Color) {
        if (!size.width.isFinite() || !size.height.isFinite() || size.width <= 0f || size.height <= 0f) return
        val progress = timelineProgress(position, duration)
        val y = size.height / 2f
        val x = size.width * progress
        val stroke = minOf(2.5.dp.toPx(), size.height)
        // Played audio is exclusively straight; no background sine leaks into [0, x].
        drawLine(color, Offset(0f, y), Offset(x, y), stroke, StrokeCap.Butt)
        val points = timelineWavePoints(size.width, size.height, progress, phase,
            5.dp.toPx(), 36.dp.toPx(), stroke)
        if (points.isNotEmpty()) {
            val wave = Path().apply {
                moveTo(points.first().x, points.first().y)
                points.drop(1).forEach { lineTo(it.x, it.y) }
            }
            drawPath(wave, color.copy(alpha = .72f), style = Stroke(stroke, cap = StrokeCap.Butt))
        }
        val halfTick = minOf(8.dp.toPx(), (size.height - stroke) / 2f)
        // This marker is position-only: phase never changes its x coordinate.
        drawLine(color, Offset(x, y - halfTick), Offset(x, y + halfTick), stroke, StrokeCap.Butt)
    }

    @Composable private fun rememberPanelVisible(activity: Activity): State<Boolean> {
        val view = LocalView.current
        val visible = remember(activity, view) { mutableStateOf(false) }
        DisposableEffect(activity, view) {
            // A newly shown overlay can steal Activity focus without a new onResume.
            var ownerActive = !activity.isFinishing && !activity.isDestroyed
            var observing = true
            var ownerDestroyed = false
            fun updateVisibility() {
                visible.value = observing && !ownerDestroyed && !activity.isFinishing && !activity.isDestroyed &&
                    ownerActive && view.isAttachedToWindow && view.isShown &&
                    view.windowVisibility == android.view.View.VISIBLE
            }
            val visibilityCallbacks = object : android.app.Application.ActivityLifecycleCallbacks {
                override fun onActivityCreated(owner: Activity, state: android.os.Bundle?) = Unit
                override fun onActivityStarted(owner: Activity) = Unit
                override fun onActivityResumed(owner: Activity) {
                    if (owner === activity) { ownerActive = true; updateVisibility() }
                }
                override fun onActivityPaused(owner: Activity) {
                    if (owner === activity) { ownerActive = false; updateVisibility() }
                }
                override fun onActivityStopped(owner: Activity) {
                    if (owner === activity) { ownerActive = false; updateVisibility() }
                }
                override fun onActivitySaveInstanceState(owner: Activity, state: android.os.Bundle) = Unit
                override fun onActivityDestroyed(owner: Activity) {
                    if (owner === activity) { ownerDestroyed = true; ownerActive = false; updateVisibility() }
                }
            }
            val layoutListener = android.view.ViewTreeObserver.OnGlobalLayoutListener { updateVisibility() }
            val focusListener = android.view.ViewTreeObserver.OnWindowFocusChangeListener { updateVisibility() }
            val attachListener = object : android.view.View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: android.view.View) { updateVisibility() }
                override fun onViewDetachedFromWindow(v: android.view.View) { visible.value = false }
            }
            val observer = view.viewTreeObserver
            observer.addOnGlobalLayoutListener(layoutListener)
            observer.addOnWindowFocusChangeListener(focusListener)
            view.addOnAttachStateChangeListener(attachListener)
            activity.application.registerActivityLifecycleCallbacks(visibilityCallbacks)
            updateVisibility()
            onDispose {
                observing = false
                visible.value = false
                activity.application.unregisterActivityLifecycleCallbacks(visibilityCallbacks)
                view.removeOnAttachStateChangeListener(attachListener)
                if (observer.isAlive) {
                    observer.removeOnGlobalLayoutListener(layoutListener)
                    observer.removeOnWindowFocusChangeListener(focusListener)
                }
            }
        }
        return visible
    }

    @Composable private fun PlaybackTimeline(
        position: Int, duration: Int, ready: Boolean, visible: Boolean, blue: Color, secondary: Color,
        modifier: Modifier, onSeek: (Float) -> Unit
    ) {
        val durationText = time(duration)
        val positionText = time(clampedPosition(position, duration))
        val timeStyle = TextStyle(fontSize = 12.sp, lineHeight = 16.sp,
            fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Medium)
        val timeLabelsHeight = with(LocalDensity.current) { timeStyle.lineHeight.toDp() }
        val seek by rememberUpdatedState(onSeek)
        var phase by remember { mutableFloatStateOf(0f) }
        val animateWave = waveAnimationEnabled(visible, ready, position, duration)
        LaunchedEffect(animateWave) {
            if (!animateWave) return@LaunchedEffect
            var previousFrame = 0L
            while (isActive) {
                withFrameNanos { now ->
                    if (previousFrame != 0L) phase = wavePhaseAfterFrame(phase, now - previousFrame)
                    previousFrame = now
                }
            }
        }
        Column(modifier) {
            // Balance the lower time labels so the track and play button share the card's center.
            Spacer(Modifier.height(timeLabelsHeight))
            // The parent width alone sizes this track. Neither changing time text nor phase measures it.
            Canvas(Modifier.fillMaxWidth().height(40.dp)
                .semantics {
                    contentDescription = "语音播放进度"
                    stateDescription = "$positionText / $durationText"
                    progressBarRangeInfo = ProgressBarRangeInfo(timelineProgress(position, duration), 0f..1f)
                    if (!ready || duration <= 0) disabled()
                    setProgress { value ->
                        if (ready && duration > 0 && value.isFinite()) { seek(value.coerceIn(0f, 1f)); true } else false
                    }
                }
                .pointerInput(ready, duration) {
                    detectTapGestures { if (ready && duration > 0) seek(seekFraction(it.x, size.width.toFloat())) }
                }.pointerInput(ready, duration) {
                    detectDragGestures { change, _ ->
                        if (ready && duration > 0) {
                            change.consume(); seek(seekFraction(change.position.x, size.width.toFloat()))
                        }
                    }
                }) {
                drawTimeline(clampedPosition(position, duration), duration, phase, blue)
            }
            Row(Modifier.fillMaxWidth().height(timeLabelsHeight), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(positionText, color = secondary, style = timeStyle, modifier = Modifier.weight(1f),
                    textAlign = TextAlign.Start, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                Text(durationText, color = secondary, style = timeStyle, modifier = Modifier.weight(1f),
                    textAlign = TextAlign.End, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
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
            .clickable(enabled = enabled, role = Role.Button, onClick = click).padding(horizontal = 6.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center) {
            Text(label, color = if (enabled) color else color.copy(alpha = .4f), fontSize = 12.sp,
                maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
        }
    }
    @Composable private fun MetadataRow(a: String, av: String, b: String, bv: String, ink: Color, secondary: Color) {
        Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            MetadataCell(a, av, ink, secondary, Modifier.weight(1f))
            MetadataCell(b, bv, ink, secondary, Modifier.weight(1f))
        }
    }
    @Composable private fun MetadataCell(label: String, value: String, ink: Color, secondary: Color, modifier: Modifier) {
        Row(modifier.clip(RoundedCornerShape(10.dp))
            .border(1.dp, ink.copy(alpha = .16f), RoundedCornerShape(10.dp))
            .padding(horizontal = 8.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            // Measure the field label first; only the value consumes the remaining width.
            // A long nickname is ellipsized rather than squeezing the label into a fractional slot.
            Text(label, color = secondary, fontSize = 11.sp,
                maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
            Text(value, color = ink, fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f), textAlign = TextAlign.End,
                maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
        }
    }
    private fun time(ms: Int): String = String.format(Locale.US, "%d:%02d.%d",
        ms.coerceAtLeast(0) / 60000, ms.coerceAtLeast(0) / 1000 % 60, ms.coerceAtLeast(0) / 100 % 10)
    private fun seconds(ms: Int): String = String.format(Locale.US, "%.1f", ms / 1000.0)

    private fun preparationFailureMessage(error: Throwable): String = when {
        error is java.io.InterruptedIOException -> "语音读取已取消"
        error.message == "语音文件尚未下载完成，请稍后重试" -> "语音文件尚未下载完成，请稍后重试"
        error.message == "语音文件仍在写入，请稍后重试" -> "语音文件仍在写入，请稍后重试"
        error.message == "语音文件路径读取失败，请稍后重试" -> "语音文件路径读取失败，请稍后重试"
        error.message == "语音文件解码失败或格式暂不支持" -> "语音文件解码失败或格式暂不支持"
        else -> "语音文件解码失败或格式暂不支持"
    }
}
