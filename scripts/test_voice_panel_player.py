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
'''

LOG = r'''package t.mma.utils
object HLog {
    val errors = mutableListOf<Throwable>()
    fun e(message: String, error: Throwable) { errors += error }
}
'''


def fixture(effect: str, helper: str) -> str:
    return '''package t.mma.ui.miuix
import android.media.MediaPlayer
import t.mma.utils.HLog
import java.util.concurrent.atomic.AtomicBoolean

data class VoicePanelAudio(val playablePath: String, val realDurationMillis: Int = 2700)

class PlayerEffectFixture {
    var audio: VoicePanelAudio? = VoicePanelAudio("/private/cache/voice.silk")
    var player: MediaPlayer? = null
    var ready = true
    var playing = true
    var failure = ""
    var position = 23
    val foreground = AtomicBoolean(true)
    private var cleanup: (() -> Unit)? = null
    fun onDispose(action: () -> Unit) { cleanup = action }
    fun DisposableEffect(key: String?, effect: () -> Unit) { effect() }
    init { mount() }
    fun mount() { EFFECT }
    fun dispose() { cleanup?.invoke() }
    fun fireError(what: Int, extra: Int): Boolean = player?.fail(what, extra) ?: false
}

HELPER
fun failureMessage(error: Throwable): String = preparationFailureMessage(error)
'''.replace('EFFECT', effect).replace('HELPER', helper)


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
    effect = production_block(source, 'DisposableEffect(audio?.playablePath)')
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
            'PlayerEffect.kt': fixture(effect, helper),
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
