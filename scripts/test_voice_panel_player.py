"""Execute the complete production player DisposableEffect with a controllable JVM double.

No Gradle, Android device, network or Compose runtime.  The effect and failure-message
helper are extracted verbatim from VoicePreviewPanelDialog.kt.
"""
from pathlib import Path
import os
import subprocess
import tempfile

from test_voice_panel_lifecycle import JAVA, LIB, STDLIB, production_block

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / 'app/src/main/java/t/mma/ui/miuix/VoicePreviewPanelDialog.kt'


FAKE_MEDIA = r'''package android.media
class MediaPlayer {
    var dataSources = 0
    var prepares = 0
    var starts = 0
    var releases = 0
    var failPreparedDetach = false
    var failRelease = false
    var pauses = 0
    var seekPosition = -1
    var playbackParams = PlaybackParams()
    private var prepared: ((MediaPlayer) -> Unit)? = null
    private var completion: ((MediaPlayer) -> Unit)? = null
    private var error: ((MediaPlayer, Int, Int) -> Boolean)? = null
    private var capturedPrepared: ((MediaPlayer) -> Unit)? = null
    private var capturedCompletion: ((MediaPlayer) -> Unit)? = null
    private var capturedError: ((MediaPlayer, Int, Int) -> Boolean)? = null

    init {
        if (failConstruction) error("constructor path=/private/voice/cache")
        lastCreated = this
    }
    fun setDataSource(path: String) {
        dataSources++
        dataSourceFailure?.let { throw it }
    }
    fun setOnPreparedListener(callback: ((MediaPlayer) -> Unit)?) {
        if (callback == null && failPreparedDetach) error("injected detach failure")
        prepared = callback
        if (callback != null) capturedPrepared = callback
    }
    fun setOnCompletionListener(callback: ((MediaPlayer) -> Unit)?) {
        completion = callback
        if (callback != null) capturedCompletion = callback
    }
    fun setOnErrorListener(callback: ((MediaPlayer, Int, Int) -> Boolean)?) {
        error = callback
        if (callback != null) capturedError = callback
    }
    fun prepareAsync() {
        prepares++
        prepareFailure?.let { throw it }
    }
    fun start() { starts++ }
    fun pause() { pauses++ }
    fun seekTo(position: Int) { seekPosition = position }
    fun prepared() { (prepared ?: error("prepared listener missing"))(this) }
    fun complete() { (completion ?: error("completion listener missing"))(this) }
    fun fail(what: Int, extra: Int): Boolean = (error ?: error("error listener missing"))(this, what, extra)
    fun latePrepared() { capturedPrepared?.invoke(this) }
    fun lateCompletion() { capturedCompletion?.invoke(this) }
    fun lateError(what: Int, extra: Int) { capturedError?.invoke(this, what, extra) }
    fun release() { releases++; if (failRelease) error("injected release failure") }

    companion object {
        var failConstruction = false
        var dataSourceFailure: Throwable? = null
        var prepareFailure: Throwable? = null
        var lastCreated: MediaPlayer? = null
        fun reset() {
            failConstruction = false
            dataSourceFailure = null
            prepareFailure = null
            lastCreated = null
        }
    }
}
class PlaybackParams {
    private var value = 1f
    val speed get() = value
    fun setSpeed(speed: Float) = apply { value = speed }
    fun setPitch(value: Float) = this
}
'''

LOG = r'''package t.mma.utils
object HLog {
    val errors = mutableListOf<Throwable>()
    fun e(message: String, error: Throwable) { errors += error }
}
'''


def fixture(effect: str, helper: str, source: str) -> str:
    blocks = '\n'.join(production_block(source, anchor) for anchor in (
        'fun pause() {', 'fun selectTrack(index: Int) {', 'fun togglePlayback(index: Int) {',
        'fun seek(fraction: Float) {', 'private fun clampedPosition('))
    return '''package t.mma.ui.miuix
import android.media.MediaPlayer
import android.media.PlaybackParams
import t.mma.utils.HLog
import java.util.concurrent.atomic.AtomicBoolean

data class VoicePanelAudio(val playablePath: String, val realDurationMillis: Int = 2700,
    val retain: () -> AutoCloseable = { AutoCloseable {} })

class PlayerEffectFixture {
    val tracks = listOf(VoicePanelAudio("/private/cache/cover.silk"),VoicePanelAudio("/private/cache/real.wav",1200))
    var selectedIndex = 0
    val audio get() = tracks.getOrNull(selectedIndex)
    var player: MediaPlayer? = null
    var disposePlayer: (() -> Unit)? = null
    var ready = true
    var playing = true
    var failure = ""
    var position = 23
    var desiredPlaying = true
    var generation = 0L
    var speed = 1f
    var busy = false
    val alive = AtomicBoolean(true)
    val foreground = AtomicBoolean(true)
    private var cleanup: (() -> Unit)? = null
    fun onDispose(action: () -> Unit) { cleanup = action }
    fun DisposableEffect(key: String?, token: Long, effect: () -> Unit) { effect() }
    init { mount() }
    fun mount() { EFFECT }
    fun dispose() { cleanup?.invoke() }
    fun fireError(what: Int, extra: Int): Boolean = player?.fail(what, extra) ?: false
    BLOCKS
}

HELPER
fun failureMessage(error: Throwable): String = preparationFailureMessage(error)
'''.replace('EFFECT', effect).replace('HELPER', helper).replace('BLOCKS', blocks)


TEST = r'''package t.mma.ui.miuix
import android.media.MediaPlayer
import java.io.EOFException
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InterruptedIOException

fun main() {
    // Construction failure is contained, exposes no exception path, and leaves playback disabled.
    MediaPlayer.reset(); MediaPlayer.failConstruction = true
    val construction = PlayerEffectFixture()
    check(!construction.ready && !construction.playing && construction.player == null)
    check(construction.failure == "播放器加载失败")

    // Data-source and prepareAsync failures are caught and clear both player states.
    MediaPlayer.reset(); MediaPlayer.dataSourceFailure = IOException("/secret/private/recording.silk")
    val sourceFailure = PlayerEffectFixture()
    check(!sourceFailure.ready && !sourceFailure.playing && sourceFailure.failure == "播放器加载失败")
    check(sourceFailure.player === MediaPlayer.lastCreated && sourceFailure.player!!.releases == 0)
    sourceFailure.dispose()
    check(sourceFailure.player == null && MediaPlayer.lastCreated!!.releases == 1)

    MediaPlayer.reset(); MediaPlayer.prepareFailure = IllegalStateException("path=/secret/audio")
    val prepareFailure = PlayerEffectFixture()
    check(!prepareFailure.ready && !prepareFailure.playing && prepareFailure.failure == "播放器加载失败")
    check(MediaPlayer.lastCreated!!.dataSources == 1 && MediaPlayer.lastCreated!!.prepares == 1)
    prepareFailure.dispose()
    check(MediaPlayer.lastCreated!!.releases == 1)

    // The error listener handles a native error and immediately clears ready/playing.
    MediaPlayer.reset()
    val errored = PlayerEffectFixture()
    check(errored.player === MediaPlayer.lastCreated)
    check(errored.fireError(7, 11))
    check(!errored.ready && !errored.playing && errored.failure == "播放失败 (7/11)")
    errored.dispose()

    // Captured callbacks cannot mutate disposed state, even if listener detachment throws.
    MediaPlayer.reset()
    val late = PlayerEffectFixture()
    val media = late.player!!
    late.foreground.set(false)
    late.ready = false; late.playing = false
    media.prepared()
    check(late.ready && !late.playing && media.starts == 0)
    media.failPreparedDetach = true
    media.failRelease = true
    late.dispose()
    check(!late.ready && !late.playing && late.player == null)
    check(media.releases == 1)
    late.dispose()
    check(media.releases == 1) { "release must run exactly once" }
    media.latePrepared()
    media.lateCompletion()
    media.lateError(2, 9)
    check(!late.ready && !late.playing && late.position == 23 && late.failure.isEmpty()) {
        "captured callback mutated disposed fixture"
    }

    // Execute the production selection/pause/toggle/seek functions, not a mirrored state machine.
    MediaPlayer.reset()
    val switched = PlayerEffectFixture(); val old = switched.player!!
    old.prepared(); check(switched.playing && old.starts == 1 && switched.selectedIndex == 0)
    switched.pause(); check(!switched.desiredPlaying && !switched.playing)
    switched.selectTrack(1)
    check(switched.selectedIndex == 1 && switched.position == 0 && !switched.ready && !switched.playing && old.releases == 1)
    switched.seek(.75f); check(switched.position == 900)
    old.latePrepared(); old.lateCompletion(); old.lateError(8,9)
    check(!switched.ready && !switched.playing && switched.position == 900 && switched.failure.isEmpty())
    switched.dispose(); switched.mount(); switched.speed = 1.5f
    check(old.releases == 1) { "switch and effect disposal released the same player twice" }
    val current = switched.player!!; current.prepared()
    check(switched.ready && !switched.playing && current.starts == 0 && current.seekPosition == 900)
    check(current.playbackParams.speed == 1.5f && current.pauses == 1)
    switched.seek(Float.NaN); check(switched.position == 900)
    switched.seek(2f); check(switched.position == 1200 && current.seekPosition == 1200)
    switched.togglePlayback(1); check(switched.playing && switched.position == 0 && current.starts == 1)
    current.complete(); check(!switched.playing && !switched.desiredPlaying && switched.position == 1200)
    switched.togglePlayback(0); check(switched.selectedIndex == 0 && switched.desiredPlaying && !switched.playing)
    switched.dispose(); switched.mount(); switched.player!!.prepared(); check(switched.playing)
    val generation = switched.generation
    switched.busy = true; switched.selectTrack(1); switched.togglePlayback(1); switched.seek(.2f)
    check(switched.selectedIndex == 0 && switched.generation == generation && switched.playing)
    switched.dispose()
    println("PASS dual-track production callbacks: default cover; exclusive switch; paused intent; prepare-time seek; rate; stale generation callbacks; replay; busy guard")

    // Each known preparation message is whitelisted; unknown Throwable.message is never surfaced.
    check(failureMessage(FileNotFoundException("/secret/cache/missing.silk")) == "语音文件解码失败或格式暂不支持")
    check(failureMessage(EOFException("/secret/cache/partial.silk")) == "语音文件解码失败或格式暂不支持")
    check(failureMessage(IOException("/secret/private/path")) == "语音文件解码失败或格式暂不支持")
    check(failureMessage(IllegalArgumentException("/secret/private/path")) == "语音文件解码失败或格式暂不支持")
    check(failureMessage(InterruptedIOException("private path")) == "语音读取已取消")
    check(failureMessage(IOException("语音文件尚未下载完成，请稍后重试")) == "语音文件尚未下载完成，请稍后重试")
    check(failureMessage(IOException("语音文件仍在写入，请稍后重试")) == "语音文件仍在写入，请稍后重试")
    check(failureMessage(IOException("语音文件路径读取失败，请稍后重试")) == "语音文件路径读取失败，请稍后重试")
    check(failureMessage(IOException("语音文件解码失败或格式暂不支持")) == "语音文件解码失败或格式暂不支持")
    val secret = "C:/private/account/voice.silk"
    check(!failureMessage(IllegalStateException(secret)).contains(secret))

    println("PASS extracted player DisposableEffect: constructor/dataSource/prepare failures; native error state; isolated late callbacks; listener detach/release failures; release exactly once")
    println("PASS preparationFailureMessage: four whitelisted messages, InterruptedIOException cancellation, no unknown path leakage")
}
'''


def main():
    source = SOURCE.read_text(encoding='utf-8')
    effect = production_block(source, 'DisposableEffect(audio?.playablePath, generation)')
    helper = production_block(source, 'private fun preparationFailureMessage(error: Throwable)')
    assert 'setOnPreparedListener {' in effect
    assert 'setOnCompletionListener {' in effect and 'setOnErrorListener {' in effect
    assert 'runCatching { media?.release() }' in effect
    assert 'if (!disposed)' in effect
    assert 'preparationFailureMessage(error)' in source
    with tempfile.TemporaryDirectory(prefix='.voice-player-test-', dir=ROOT) as temporary:
        target = Path(temporary)
        classes = target / 'classes'
        classes.mkdir()
        files = {
            'MediaPlayer.kt': FAKE_MEDIA,
            'HLog.kt': LOG,
            'PlayerEffect.kt': fixture(effect, helper, source),
            'Test.kt': TEST,
        }
        sources = []
        for name, content in files.items():
            path = target / name
            path.write_text(content, encoding='utf-8')
            sources.append(path)
        subprocess.run([JAVA, '-Xmx256m', '-cp', str(LIB / '*'),
                        'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-nowarn', '-no-stdlib', '-no-reflect',
                        '-classpath', str(STDLIB), '-d', str(classes), *map(str, sources)],
                       check=True, timeout=90)
        subprocess.run([JAVA, '-cp', os.pathsep.join([str(classes), str(STDLIB)]),
                        't.mma.ui.miuix.TestKt'], check=True, timeout=20)


if __name__ == '__main__':
    main()
