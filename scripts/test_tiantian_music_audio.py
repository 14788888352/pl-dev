"""Execute production crop/resampler/effects/energy analysis/cache leases, without Gradle.

Android metadata and native codec I/O are explicit doubles; no protected music is used.
The JVM is limited to 48 MiB, including a sparse one-hour decode case.
"""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
LIB = Path(os.environ.get('KOTLIN_LIB_DIR', '/tmp/pl-kotlin-libs'))
STD = next(LIB.glob('kotlin-stdlib-[0-9]*.jar'))
MAIN = ROOT / 'app/src/main/java/t/mma/hooks/items/tiantianmusic'
STUBS = {
    'Context.kt': '''package android.content
class Context(val cacheDir:java.io.File)
''',
    'Metadata.kt': '''package android.media
class MediaMetadataRetriever {
    fun setDataSource(path:String) { if(fail) error("metadata failure") }
    fun extractMetadata(key:Int):String = if(key==METADATA_KEY_DURATION) duration.toString() else if(audio) "yes" else "no"
    fun release() {}
    companion object { const val METADATA_KEY_DURATION=9; const val METADATA_KEY_HAS_AUDIO=16
        var duration=90000L; var audio=true; var fail=false }
}
''',
    'Log.kt': '''package t.mma.utils
object HLog { fun e(message:String,error:Throwable) {} }
''',
    'Codec.kt': '''package t.mma.media
import java.io.File
import java.io.RandomAccessFile
class AudioTransformBridge {
    data class PcmDecodeResult(val code:Int,val sampleRate:Int)
    fun autoToMonoPcmWithInfo(source:String,output:String,hz:Int):PcmDecodeResult {
        if(sparse) RandomAccessFile(output,"rw").use { it.setLength(3600L*rate*2) }
        else File(source).inputStream().use { input -> File(output).outputStream().use { input.copyTo(it) } }
        afterDecode()
        return PcmDecodeResult(if(failDecode) -1 else 0,rate)
    }
    fun pcmToSilk(source:String,output:String,hz:Int,sr:Int,channels:Int):Int {
        if(!failEncode) File(source).copyTo(File(output),true)
        return if(failEncode) -1 else 0
    }
    companion object { var rate=24000; var sparse=false; var failDecode=false; var failEncode=false; var afterDecode:()->Unit={} }
}
''',
    'Main.kt': '''package t.mma.hooks.items.tiantianmusic
import java.io.*
import android.content.Context
import android.media.MediaMetadataRetriever as Meta
import t.mma.media.AudioTransformBridge as Codec
import t.mma.hooks.items.tiantianmusic.TiantianMusicAudioProcessor as Audio
fun main(args:Array<String>) {
    val root=File(args[0]).apply {mkdirs()}; val ctx=Context(root)
    val source=File(root,"source.wav")
    source.outputStream().buffered().use { out ->
        repeat(90*24000) { i ->
            // Non-musical square test signal, louder only in the final third.
            val x=(if(i/24000>=60) 10000 else 100)*(if(i%8<4) 1 else -1)
            out.write(x and 255); out.write(x shr 8 and 255)
        }
    }
    val track=checkNotNull(Audio.importAudio(ctx,source,"测试音频.wav"))
    check(track.title=="测试音频" && track.durationMs==90000L && track.file!=source)
    check(Audio.clip(track,-10,90000)==Audio.Clip(0,60000))
    check(Audio.clip(track,90000,0)==Audio.Clip(89999,90000))
    val chorus=checkNotNull(Audio.suggestChorus(track) {false})
    check(chorus==Audio.Clip(60000,90000)) {"real energy localization: $chorus"}
    val wav=File(root,"preview.wav"); val silk=File(root,"voice.silk")
    check(Audio.createPreview(track,61000,62000,false,wav) {false}==1000)
    check(Audio.createVoice(track,61000,62000,false,silk) {false}==1000)
    check(wav.length()==48044L && wav.readBytes().take(4).toByteArray().decodeToString()=="RIFF")
    check(wav.readBytes().drop(44).toByteArray().contentEquals(silk.readBytes()))
    val original=silk.readBytes()
    check(Audio.createVoice(track,61000,62000,true,silk) {false}==1000)
    check(!original.contentEquals(silk.readBytes()))
    Codec.rate=48000
    check(Audio.createPreview(track,1000,1500,false,wav) {false}==500 && wav.length()==24044L)
    Codec.rate=24000
    check(Audio.createVoice(track,0,60000,false,silk) {true}==0 && !silk.exists())
    var cancel=false; Codec.afterDecode={cancel=true}
    check(Audio.createPreview(track,0,1000,false,wav) {cancel}==0 && !wav.exists())
    cancel=false; Codec.afterDecode={}
    Codec.failEncode=true
    check(runCatching {Audio.createVoice(track,0,1000,false,silk) {false}}.isFailure && !silk.exists())
    Codec.failEncode=false; Codec.failDecode=true
    check(runCatching {Audio.createPreview(track,0,1000,false,wav) {false}}.isFailure && !wav.exists())
    Codec.failDecode=false; Codec.sparse=true
    val hour=track.copy(durationMs=3600000)
    check(Audio.createPreview(hour,3599000,3600000,false,wav) {false}==1000 && wav.length()==48044L)
    Codec.sparse=false
    Meta.audio=false; check(Audio.importAudio(ctx,source)==null); Meta.audio=true
    Meta.duration=3600001; check(Audio.importAudio(ctx,source)==null); Meta.duration=90000
    check(Audio.importAudio(ctx,source,cancelled={true})==null)
    val huge=File(root,"huge.wav"); RandomAccessFile(huge,"rw").use {it.setLength(64L*1024*1024+1)}
    check(Audio.importAudio(ctx,huge)==null); huge.delete()
    check(root.walkTopDown().none {it.name.startsWith("decode_")||it.name.startsWith("clip_")||it.name.startsWith("chorus_")})
    val leases=TiantianMusicFiles(); val leased=File(root,"leased").apply {writeText("x")}
    check(leases.own(leased) && leases.acquire(leased)); leases.close()
    check(leased.exists() && !leases.acquire(leased)); leases.release(leased); check(!leased.exists())
    val late=File(root,"late").apply {writeText("x")}; check(!leases.own(late) && !late.exists())
    track.file.delete()
    println("PASS production audio: metadata/import/name/limits; real energy localization; crop/resample/effects; matching WAV/voice PCM; sparse 1h under 48MiB heap; cancellation/failure cleanup; file leases")
}
''',
}
with tempfile.TemporaryDirectory(prefix='tiantian-audio-') as directory:
    work = Path(directory)
    for name, text in STUBS.items():
        (work / name).write_text(text, encoding='utf-8')
    sources = [*work.glob('*.kt'), MAIN / 'TiantianMusicAudioProcessor.kt', MAIN / 'TiantianMusicFiles.kt']
    subprocess.run([shutil.which('java'), '-Xmx384m', '-cp', str(LIB / '*'),
                    'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-nowarn',
                    '-classpath', str(STD), '-d', str(work / 'classes'), *map(str, sources)], check=True, timeout=100)
    subprocess.run([shutil.which('java'), '-Xmx48m', '-cp', os.pathsep.join(map(str, [work / 'classes', STD])),
                    't.mma.hooks.items.tiantianmusic.MainKt', str(work / 'cache')], check=True, timeout=100)
