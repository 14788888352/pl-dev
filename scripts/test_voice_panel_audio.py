"""Compile the whole production Inspector with controlled JVM media/codec doubles.
No Gradle, JNI, APK, network, Android UI or copied Inspector implementation.
Toolchain discovery is imported from the definition-only lifecycle module.
"""
from pathlib import Path
import hashlib
import os
import subprocess
import tempfile
from test_voice_panel_lifecycle import JAVA, LIB, STDLIB
from test_voice_panel_encrypted import audio_model, compile_envelope, ENVELOPE, UI

ROOT = Path(__file__).resolve().parents[1]
INSPECTOR = ROOT / 'app/src/main/java/t/mma/hooks/items/voicepreview/VoicePanelAudioInspector.kt'
DEPENDENCIES = [INSPECTOR, ENVELOPE, UI, Path(__file__).resolve(), ROOT / 'scripts/test_voice_panel_lifecycle.py', ROOT / 'scripts/test_voice_panel_encrypted.py']

STUBS = {
    'Log.kt': '''package t.mma.utils
object HLog { fun e(message: String, error: Throwable) {} }
''',
    'Media.kt': r'''package android.media
object MediaFixture {
    var duration: Long? = 2500000L; var rate: Int? = 16000; var retrieved: String? = null
    var extractorError: Throwable? = null; var retrieverError: Throwable? = null
    var onRead: () -> Unit = {}; var releases = 0
    fun reset() { duration=2500000L;rate=16000;retrieved=null;extractorError=null;retrieverError=null;onRead={};releases=0 }
}
class MediaFormat {
    fun getString(key: String): String? = "audio/test"
    fun containsKey(key: String) = if(key==KEY_DURATION) MediaFixture.duration!=null else MediaFixture.rate!=null
    fun getLong(key: String) = MediaFixture.duration!!
    fun getInteger(key: String) = MediaFixture.rate!!
    companion object { const val KEY_MIME="mime"; const val KEY_DURATION="durationUs"; const val KEY_SAMPLE_RATE="sample-rate" }
}
class MediaExtractor {
    init { MediaFixture.extractorError?.let { throw it } }
    val trackCount=1
    fun setDataSource(path: String) { MediaFixture.onRead() }
    fun getTrackFormat(index: Int) = MediaFormat()
    fun release() { MediaFixture.releases++ }
}
class MediaMetadataRetriever {
    init { MediaFixture.retrieverError?.let { throw it } }
    fun setDataSource(path: String) {}
    fun extractMetadata(key: Int): String? = MediaFixture.retrieved
    fun release() { MediaFixture.releases++ }
    companion object { const val METADATA_KEY_DURATION=9 }
}
''',
    'Codec.kt': r'''package t.mma.media
import java.io.File
class AudioTransformBridge {
    data class PcmDecodeResult(val code: Int, val sampleRate: Int)
    fun silkToPcm(input: String, output: String, hz: Int): Int { silkCalls++; return decode(input,output,hz).code }
    fun autoToMonoPcmWithInfo(input: String, output: String, hz: Int): PcmDecodeResult { autoCalls++;return decode(input,output,hz) }
    companion object {
        var silkCalls=0;var autoCalls=0
        var decode: (String,String,Int)->PcmDecodeResult = { _,out,hz -> File(out).writeBytes(ByteArray(96000));PcmDecodeResult(0,hz) }
        fun reset() { silkCalls=0;autoCalls=0;decode={_,out,hz -> File(out).writeBytes(ByteArray(96000));PcmDecodeResult(0,hz)} }
    }
}
''',
    'Audio.kt': r'''package t.mma.ui.miuix
data class VoicePanelAudio(val playablePath:String,val sourcePath:String,val realDurationMillis:Int,
    val format:String,val sampleRate:Int,val sourceBytes:Long,val pcmPath:String="",val pcmSampleRate:Int=24000)
''',
}

TEST = r'''package t.mma.hooks.items.voicepreview
import android.media.MediaFixture as M
import t.mma.media.AudioTransformBridge as C
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile
import java.util.concurrent.CancellationException

fun main(args: Array<String>) {
    val root=File(args[0]).apply { mkdirs() }; var id=0
    val inspector=VoicePanelAudioInspector()
    val decodeError="语音文件解码失败或格式暂不支持"
    val writingError="语音文件仍在写入，请稍后重试"
    val pathError="语音文件路径读取失败，请稍后重试"
    fun reset() { M.reset();C.reset() }
    fun source(bytes: ByteArray="ID3payload".toByteArray()): File = File(root,"source-${id++}").apply { writeBytes(bytes) }
    fun work(): File = File(root,"work-${id++}")
    fun prepare(file: File, directory: File=work()) = inspector.prepare(file,directory){false}!!
    fun expectIo(message: String, block: ()->Unit) {
        val error=runCatching(block).exceptionOrNull()
        check(error is IOException && error !is InterruptedIOException && error.message==message) { "Unexpected error: $error" }
        check(!error.message.orEmpty().contains(root.absolutePath))
    }
    reset()
    val silk=source(byteArrayOf(2)+"#!SILK_V3".toByteArray()+byteArrayOf(2,0,1,2))
    val original=silk.readBytes();val audio=prepare(silk)
    check(audio.format=="SILK" && audio.sourcePath==silk.absolutePath && audio.sourceBytes==original.size.toLong())
    check(audio.realDurationMillis==2000 && audio.sampleRate==24000 && audio.pcmSampleRate==24000)
    check(audio.playablePath!=audio.sourcePath && audio.pcmPath.isNotEmpty() && silk.readBytes().contentEquals(original))
    check(VoicePanelAudioHeaders.wavInfo(File(audio.playablePath))==(2000 to 24000) && C.silkCalls==1 && C.autoCalls==0)
    println("PASS SILK decode, real PCM duration/WAV and original source bytes")

    val magic = "#!SILK_V3".toByteArray(Charsets.US_ASCII)
    for (payload in listOf(byteArrayOf(2,0,1,2), byteArrayOf(10,2,0,1,2), byteArrayOf(13,10,2,0,1,2))) {
        reset()
        val input03 = source(byteArrayOf(3) + magic + payload)
        val bytes03 = input03.readBytes()
        val modified03 = input03.lastModified()
        val directory03 = work()
        C.decode = { input, out, hz ->
            val canonical = File(input)
            check(canonical != input03 && canonical.parentFile == directory03)
            check(canonical.readBytes().contentEquals(byteArrayOf(2) + bytes03.copyOfRange(1, bytes03.size)))
            File(out).writeBytes(ByteArray(96000)); C.PcmDecodeResult(0,hz)
        }
        check(VoicePanelAudioHeaders.detect(input03) == "SILK")
        val prepared03 = prepare(input03, directory03)
        check(prepared03.format == "SILK" && prepared03.sourcePath == input03.absolutePath)
        check(prepared03.sourceBytes == bytes03.size.toLong() && prepared03.realDurationMillis == 2000)
        check(prepared03.sampleRate == 24000 && C.silkCalls == 1 && C.autoCalls == 0)
        check(input03.readBytes().contentEquals(bytes03) && input03.lastModified() == modified03)
        check(directory03.listFiles().orEmpty().none { it.name.startsWith("silk03_codec_") })
        check(VoicePanelAudioHeaders.wavInfo(File(prepared03.playablePath)) == (2000 to 24000))
    }
    for (prefix in listOf(byteArrayOf(), byteArrayOf(2))) {
        reset()
        val legacy = source(prefix + magic + byteArrayOf(2,0,1,2))
        C.decode = { input,out,hz ->
            check(File(input) == legacy)
            File(out).writeBytes(ByteArray(96000)); C.PcmDecodeResult(0,hz)
        }
        check(prepare(legacy).format == "SILK" && C.silkCalls == 1 && C.autoCalls == 0)
    }
    for (marker in listOf(0,1,4,127,255)) {
        val foreign = source(byteArrayOf(marker.toByte()) + magic + byteArrayOf(2,0,1,2))
        val bytes = foreign.readBytes()
        check(VoicePanelAudioHeaders.detect(foreign) == "未知格式")
        check(VoicePanelAudioHeaders.silkInputForCodec(foreign, work()) == foreign)
        check(foreign.readBytes().contentEquals(bytes))
    }
    reset()
    expectIo(decodeError) { prepare(source(byteArrayOf(3) + magic)) }
    check(C.silkCalls + C.autoCalls == 0)
    for (tail in listOf(byteArrayOf(10), byteArrayOf(10,2))) {
        reset()
        C.decode = { _,_,hz -> C.PcmDecodeResult(-2,hz) }
        expectIo(decodeError) { prepare(source(byteArrayOf(3) + magic + tail)) }
        check(C.silkCalls == 1 && C.autoCalls == 0)
    }
    reset()
    val cancelled03 = source(byteArrayOf(3) + magic + ByteArray(32768) { 7 })
    val cancelledBytes = cancelled03.readBytes()
    val cancelledWork = work().apply { mkdirs() }
    var copyChecks = 0
    check(VoicePanelAudioHeaders.silkInputForCodec(cancelled03, cancelledWork) { ++copyChecks >= 3 } == null)
    check(cancelledWork.listFiles().orEmpty().isEmpty() && cancelled03.readBytes().contentEquals(cancelledBytes))
    for (failure in listOf("code", "exception")) {
        reset()
        val failed03 = source(byteArrayOf(3) + magic + byteArrayOf(2,0,1,2))
        val failedBytes = failed03.readBytes()
        val failedWork = work()
        C.decode = { _,_,hz ->
            if (failure == "exception") throw IOException("raw/private/path")
            C.PcmDecodeResult(-2,hz)
        }
        expectIo(decodeError) { prepare(failed03, failedWork) }
        check(failed03.readBytes().contentEquals(failedBytes))
        check(failedWork.listFiles().orEmpty().none { it.name.startsWith("silk03_codec_") })
    }
    println("PASS 0x03 + SILK_V3: recognition, exact 0x02 codec copy, LF/CRLF payload preservation, original path/bytes/mtime, temp cleanup/cancellation; raw/0x02 retained; foreign/header-only/decode failures")

    reset();val compressed=source();val kept=prepare(compressed)
    check(kept.playablePath==compressed.absolutePath && kept.pcmPath.isEmpty() && kept.realDurationMillis==2500 && kept.sampleRate==16000)
    check(C.autoCalls==0)
    reset();M.duration=0;M.retrieved="3456";val retrieved=prepare(compressed)
    check(retrieved.realDurationMillis==3456 && retrieved.playablePath==compressed.absolutePath && C.autoCalls==0)
    reset();M.duration=0;M.retrieved=null
    C.decode={_,out,_->File(out).writeBytes(ByteArray(176400));C.PcmDecodeResult(0,44100)}
    val fallback=prepare(compressed)
    check(fallback.realDurationMillis==2000 && fallback.sampleRate==44100 && fallback.pcmSampleRate==44100)
    check(VoicePanelAudioHeaders.wavInfo(File(fallback.playablePath))==(2000 to 44100) && C.autoCalls==1)
    reset();M.rate=null
    C.decode={_,out,_->File(out).writeBytes(ByteArray(240000));C.PcmDecodeResult(0,48000)}
    check(prepare(compressed).let { it.realDurationMillis==2500 && it.sampleRate==48000 && it.playablePath!=compressed.absolutePath })
    reset();M.extractorError=IllegalStateException("constructor");M.retrieverError=IllegalStateException("constructor")
    check(prepare(compressed).realDurationMillis==2000 && C.autoCalls==1)
    reset();M.duration=null;M.rate=null
    val raw=source(ByteArray(32000));val wave=source();VoicePanelAudioHeaders.writeWav(raw,wave,16000)
    check(prepare(wave).let { it.realDurationMillis==1000 && it.sampleRate==16000 && it.playablePath==wave.absolutePath } && C.autoCalls==0)
    println("PASS compressed path preservation; missing/zero metadata and constructor fallback; actual 44100/48000 Hz; WAV headers")

    for(header in listOf("#!SILK_V3","\u0002#!SILK_V3","#!AMR\n","#!AMR-WB\n")) {
        reset();expectIo(decodeError) { prepare(source(header.toByteArray())) };check(C.silkCalls+C.autoCalls==0)
    }
    for(kind in listOf("odd","empty","missing","oversize","code","rate")) {
        reset();M.duration=0
        C.decode={_,out,_->
            when(kind) {
                "odd" -> File(out).writeBytes(ByteArray(3))
                "empty" -> File(out).writeBytes(byteArrayOf())
                "missing" -> Unit
                "oversize" -> RandomAccessFile(out,"rw").use { it.setLength(128L*1024*1024) }
                else -> File(out).writeBytes(ByteArray(96000))
            }
            C.PcmDecodeResult(if(kind=="code") -2 else 0,if(kind=="rate") 0 else 24000)
        }
        expectIo(decodeError) { prepare(source()) }
    }
    reset();C.decode={_,_,_->throw IOException("raw/private/path")}
    expectIo(decodeError) { prepare(silk) }
    reset();val tooLarge=source();RandomAccessFile(tooLarge,"rw").use { it.setLength(64L*1024*1024+1) }
    expectIo(decodeError) { prepare(tooLarge) };check(C.autoCalls==0)
    expectIo("语音文件尚未下载完成，请稍后重试") { prepare(File(root,"missing")) }
    expectIo("语音文件尚未下载完成，请稍后重试") { prepare(source(byteArrayOf())) }
    expectIo(pathError) { prepare(compressed,source()) }
    reset();val blocked=work().apply { mkdirs();File(this,"preview.wav").mkdirs() }
    expectIo(writingError) { prepare(silk,blocked) }
    println("PASS header-only SILK/AMR; odd/empty/missing/oversize PCM; decode/rate/input-size failures; exact sanitized IO stages")

    reset();check(inspector.prepare(File(root,"absent"),work()){true}==null)
    reset();var cancelled=false;M.duration=0
    C.decode={_,_,_->cancelled=true;C.PcmDecodeResult(-2,24000)}
    check(inspector.prepare(compressed,work()){cancelled}==null)
    for(stage in listOf("silk","auto","extractor","retriever")) {
        for(interrupted in listOf(false,true)) {
            reset();M.duration=0
            val marker=if(interrupted) InterruptedIOException("cancelled") else CancellationException("cancelled")
            when(stage) {
                "extractor" -> M.extractorError=marker
                "retriever" -> M.retrieverError=marker
                else -> C.decode={_,_,_->throw RuntimeException("wrapper",marker)}
            }
            val file=if(stage=="silk")silk else compressed
            check(runCatching { prepare(file) }.exceptionOrNull()===marker) { "Cancellation swallowed at $stage" }
        }
    }
    reset();M.extractorError=InterruptedException("thread")
    check(runCatching { prepare(compressed) }.exceptionOrNull() is CancellationException && Thread.interrupted())
    reset();val changing=source();M.duration=0
    C.decode={input,out,hz -> File(input).appendBytes(byteArrayOf(1));File(out).writeBytes(ByteArray(96000));C.PcmDecodeResult(0,hz)}
    expectIo(writingError) { prepare(changing) }
    reset();val touched=source();M.onRead={check(touched.setLastModified(touched.lastModified()+10000))}
    expectIo(writingError) { prepare(touched) }
    println("PASS initial/during-decode cancellation; wrapped cancellation/InterruptedIOException across codec/constructors; thread flag; source length/mtime races")
}
'''


def hashes():
    return {str(path.relative_to(ROOT)): hashlib.sha256(path.read_bytes()).hexdigest() for path in DEPENDENCIES}


def main():
    before = hashes()
    with tempfile.TemporaryDirectory(prefix='.voice-audio-test-', dir=ROOT) as temporary:
        target = Path(temporary)
        (target / 'classes').mkdir()
        compile_envelope(target / 'classes')
        for name, content in {**STUBS, 'Audio.kt': audio_model(), 'Test.kt': TEST}.items():
            (target / name).write_text(content, encoding='utf-8')
        subprocess.run([JAVA, '-Xmx384m', '-cp', str(LIB / '*'),
                        'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-nowarn', '-no-stdlib', '-no-reflect',
                        '-classpath', os.pathsep.join([str(target / 'classes'), str(STDLIB)]), '-d', str(target / 'classes'),
                        *map(str, target.glob('*.kt')), str(INSPECTOR)], check=True, timeout=90)
        subprocess.run([JAVA, '-cp', os.pathsep.join([str(target / 'classes'), str(STDLIB)]),
                        't.mma.hooks.items.voicepreview.TestKt', str(target / 'files')], check=True, timeout=20)
    assert before == hashes(), 'An actual audio-test dependency changed during validation'
    for name, digest in before.items():
        print(f'SHA256 {name} {digest}')
    print('PASS complete production Inspector; dependency hashes stable; temporary fixtures cleaned')


if __name__ == '__main__':
    main()
