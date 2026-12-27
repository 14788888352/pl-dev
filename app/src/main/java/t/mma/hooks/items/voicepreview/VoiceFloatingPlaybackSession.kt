package t.mma.hooks.items.voicepreview

import android.media.MediaPlayer
import android.media.PlaybackParams
import android.os.Handler
import android.os.Looper
import t.mma.ui.miuix.VoicePanelAudio
import t.mma.utils.HLog
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** One message owns one decoder, one player and one playback lease, never a View or Activity. */
class VoiceFloatingPlaybackSession(
    val messageId: Long,
    val declaredDurationMillis: Int,
    val sender: String,
    val sentAtMillis: Long,
    private val prepareAudio: () -> VoicePanelAudio?,
    private val releasePreparation: () -> Unit,
    private val accountIsCurrent: () -> Boolean,
    private val main: Handler = Handler(Looper.getMainLooper()),
    private val worker: ExecutorService = Executors.newSingleThreadExecutor { task ->
        Thread(task, "Hchat-VoiceFloating").apply { isDaemon = true }
    }
) : AutoCloseable {
    data class Snapshot(
        val preparedAudio: VoicePanelAudio? = null,
        val selectedIndex: Int = 0,
        val loading: Boolean = true,
        val ready: Boolean = false,
        val playing: Boolean = false,
        val position: Int = 0,
        val speed: Float = 1f,
        val failure: String = "",
        val completed: Boolean = false,
        val closed: Boolean = false
    ) {
        val tracks: List<VoicePanelAudio> get() = listOfNotNull(preparedAudio, preparedAudio?.alternative)
        val audio: VoicePanelAudio? get() = when (selectedIndex) {
            0 -> preparedAudio
            1 -> preparedAudio?.alternative
            else -> null
        }
        val duration: Int get() = audio?.realDurationMillis?.coerceAtLeast(0) ?: 0
    }

    var snapshot = Snapshot()
        private set
    private val listeners = LinkedHashSet<(Snapshot) -> Unit>()
    private var player: MediaPlayer? = null
    private var playbackLease: AutoCloseable? = null
    private var work: Future<*>? = null
    private var generation = 0L
    private var desiredPlaying = true
    private var prepared = false
    private var started = false
    private var foreground = true
    private var lastAccountCheck = 0L
    private val tick: Runnable = object : Runnable {
        override fun run() {
            if (snapshot.closed) return
            // Checking while paused as well also retires a collapsed player after account changes.
            val now = android.os.SystemClock.uptimeMillis()
            if (now - lastAccountCheck >= 1_000L) {
                lastAccountCheck = now
                if (!currentAccount()) { close(); return }
            }
            if (snapshot.playing) {
                val position = runCatching { player?.currentPosition ?: snapshot.position }.getOrDefault(snapshot.position)
                update(snapshot.copy(position = position.coerceIn(0, snapshot.duration)))
            }
            main.postDelayed(this, if (snapshot.playing) 100L else 500L)
        }
    }

    fun observe(listener: (Snapshot) -> Unit): AutoCloseable {
        checkMain()
        listeners.add(listener)
        listener(snapshot)
        return AutoCloseable { onMain { listeners.remove(listener) } }
    }

    fun start() {
        checkMain()
        if (started || snapshot.closed) return
        started = true
        if (!currentAccount()) { close(); return }
        main.post(tick)
        val token = generation
        try {
            work = worker.submit {
                var result: VoicePanelAudio? = null
                var failure = ""
                try {
                    result = prepareAudio()
                    if (result == null) failure = "语音文件尚未下载完成，请稍后重试"
                } catch (error: Throwable) {
                    if (error !is InterruptedException && error !is java.io.InterruptedIOException &&
                        error !is java.util.concurrent.CancellationException) {
                        HLog.e("[Hchat:VoiceFloating] 准备音频失败", error)
                        failure = error.message?.takeIf { it in PREPARATION_FAILURES }
                            ?: "语音文件解码失败或格式暂不支持"
                    }
                }
                main.post {
                    if (snapshot.closed || generation != token) return@post
                    if (!currentAccount()) { close(); return@post }
                    update(snapshot.copy(preparedAudio = result, loading = false, failure = failure))
                    if (result != null) preparePlayer()
                }
            }
        } catch (error: Throwable) {
            HLog.e("[Hchat:VoiceFloating] 提交音频准备失败", error)
            update(snapshot.copy(loading = false, failure = "语音文件读取失败，请重试"))
        }
    }

    fun selectTrack(index: Int, play: Boolean? = null) {
        checkMain()
        if (snapshot.closed || index !in snapshot.tracks.indices) return
        if (index == snapshot.selectedIndex) {
            if (play == true && !snapshot.playing) togglePlayback(index)
            return
        }
        releasePlayer()
        if (play != null) desiredPlaying = play
        update(snapshot.copy(selectedIndex = index, ready = false, playing = false, position = 0,
            failure = "", completed = false))
        preparePlayer()
    }

    fun togglePlayback(index: Int = snapshot.selectedIndex) {
        checkMain()
        if (snapshot.closed || !currentAccount()) { close(); return }
        if (index != snapshot.selectedIndex) { selectTrack(index, true); return }
        if (snapshot.audio == null) return
        if (snapshot.playing) { pause(); return }
        desiredPlaying = true
        if (snapshot.completed || (snapshot.duration > 0 && snapshot.position >= snapshot.duration)) {
            update(snapshot.copy(position = 0, completed = false))
            if (prepared) runCatching { player?.seekTo(0) }.onFailure {
                HLog.e("[Hchat:VoiceFloating] 从头播放定位失败", it)
            }
        }
        if (player == null) { preparePlayer(); return }
        if (!prepared || !foreground) return
        runCatching {
            player?.start()
            update(snapshot.copy(playing = true, failure = ""))
        }.onFailure { playbackFailed(it) }
    }

    fun pause() {
        checkMain()
        desiredPlaying = false
        if (prepared) runCatching { player?.pause() }.onFailure {
            HLog.e("[Hchat:VoiceFloating] 暂停失败", it)
        }
        update(snapshot.copy(playing = false))
    }

    fun seek(fraction: Float) {
        checkMain()
        if (snapshot.closed || !fraction.isFinite() || snapshot.duration <= 0) return
        val position = (fraction.coerceIn(0f, 1f) * snapshot.duration).toInt()
        update(snapshot.copy(position = position, completed = false))
        if (prepared) runCatching { player?.seekTo(position) }.onFailure {
            HLog.e("[Hchat:VoiceFloating] 跳转失败", it)
        }
    }

    fun setSpeed(speed: Float) {
        checkMain()
        if (snapshot.closed || !speed.isFinite() || speed !in .5f..2f) return
        runCatching {
            if (prepared) {
                player?.playbackParams = PlaybackParams().setSpeed(speed).setPitch(1f)
                // Android may implicitly start when assigning playbackParams.
                if (!snapshot.playing) player?.pause()
            }
            update(snapshot.copy(speed = speed))
        }.onFailure { HLog.e("[Hchat:VoiceFloating] 倍速调整失败", it) }
    }

    /** OFF preserves the original pause/no-auto-resume contract; ON survives owner transitions. */
    fun ownerPaused(keepPlaying: Boolean) {
        checkMain()
        if (!keepPlaying) { foreground = false; pause() }
    }

    fun ownerResumed() { checkMain(); foreground = true }

    private fun preparePlayer() {
        val track = snapshot.audio ?: return
        if (snapshot.closed) return
        releasePlayer()
        val token = generation
        try {
            playbackLease = track.retain()
            val media = MediaPlayer()
            player = media
            fun current() = !snapshot.closed && token == generation && player === media
            media.setDataSource(track.playablePath)
            media.setOnPreparedListener {
                if (current()) {
                    if (!currentAccount()) { close(); return@setOnPreparedListener }
                    prepared = true
                    try {
                        val shouldPlay = desiredPlaying && foreground
                        if (snapshot.speed != 1f) {
                            it.playbackParams = PlaybackParams().setSpeed(snapshot.speed).setPitch(1f)
                            if (!shouldPlay) it.pause()
                        }
                        if (snapshot.position > 0) it.seekTo(snapshot.position.coerceIn(0, snapshot.duration))
                        if (shouldPlay) it.start()
                        update(snapshot.copy(ready = true, playing = shouldPlay, failure = ""))
                    } catch (error: Throwable) { playbackFailed(error) }
                }
            }
            media.setOnCompletionListener {
                if (current()) {
                    desiredPlaying = false
                    releasePlayer()
                    update(snapshot.copy(ready = true, playing = false, position = snapshot.duration, completed = true))
                }
            }
            media.setOnErrorListener { _, what, extra ->
                if (current()) playbackFailed(IllegalStateException("MediaPlayer $what/$extra"))
                true
            }
            media.prepareAsync()
        } catch (error: Throwable) { playbackFailed(error) }
    }

    private fun playbackFailed(error: Throwable) {
        HLog.e("[Hchat:VoiceFloating] 播放失败", error)
        desiredPlaying = false
        releasePlayer()
        update(snapshot.copy(ready = false, playing = false, failure = "播放器加载失败"))
    }

    private fun releasePlayer() {
        generation++ // Invalidate stale prepared/completion/error callbacks before releasing the old player.
        prepared = false
        val media = player
        player = null
        runCatching { media?.setOnPreparedListener(null) }
        runCatching { media?.setOnCompletionListener(null) }
        runCatching { media?.setOnErrorListener(null) }
        runCatching { media?.release() }.onFailure { HLog.e("[Hchat:VoiceFloating] 释放播放器失败", it) }
        val lease = playbackLease
        playbackLease = null
        runCatching { lease?.close() }.onFailure { HLog.e("[Hchat:VoiceFloating] 释放播放文件失败", it) }
    }

    override fun close() = onMain {
        if (!snapshot.closed) {
            desiredPlaying = false
            main.removeCallbacks(tick)
            work?.cancel(true)
            work = null
            worker.shutdownNow()
            releasePlayer()
            // Preparation defers deletion until decode and export/forward leases have all finished.
            runCatching(releasePreparation).onFailure { HLog.e("[Hchat:VoiceFloating] 清理音频准备失败", it) }
            update(snapshot.copy(preparedAudio = null, loading = false, ready = false, playing = false, closed = true))
            listeners.clear()
        }
    }

    private fun currentAccount() = runCatching(accountIsCurrent).getOrDefault(false)
    private fun update(value: Snapshot) {
        if (value == snapshot) return
        val beganPlaying = value.playing && !snapshot.playing
        snapshot = value
        if (beganPlaying) { main.removeCallbacks(tick); main.post(tick) }
        listeners.toList().forEach { listener ->
            runCatching { listener(value) }.onFailure { HLog.e("[Hchat:VoiceFloating] 状态观察失败", it) }
        }
    }
    private fun checkMain() = check(Looper.myLooper() == Looper.getMainLooper()) { "语音播放状态只在主线程修改" }
    private fun onMain(action: () -> Unit) { if (Looper.myLooper() == Looper.getMainLooper()) action() else main.post(action) }
    private companion object {
        val PREPARATION_FAILURES = setOf("语音文件尚未下载完成，请稍后重试", "语音文件仍在写入，请稍后重试",
            "语音文件路径读取失败，请稍后重试", "语音文件解码失败或格式暂不支持")
    }
}
