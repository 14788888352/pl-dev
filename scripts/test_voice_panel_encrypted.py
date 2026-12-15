"""Real JCE envelope -> unchanged production inspector/preparation regressions.

Android media and native SILK/MP3 codecs are explicit boundary doubles.  The
envelope decoder, WAV parser/writer, audio model and preparation state machine
are production sources, not translated implementations. No Gradle or device.
"""
from pathlib import Path
import hashlib
import os
import subprocess
import tempfile

from test_voice_panel_lifecycle import JAVA, LIB, STDLIB, production_block

ROOT = Path(__file__).resolve().parents[1]
MAIN = ROOT / 'app/src/main/java/t/mma'
UI = MAIN / 'ui/miuix/VoicePreviewPanelDialog.kt'
INSPECTOR = MAIN / 'hooks/items/voicepreview/VoicePanelAudioInspector.kt'
FEATURE = MAIN / 'hooks/items/voicepreview/VoicePreviewFeature.kt'
ENVELOPE = MAIN / 'hooks/items/voicepreview/HchatVoiceEnvelope.java'
JAVAC = str(Path(JAVA).with_name('javac.exe' if os.name == 'nt' else 'javac'))


def audio_model():
    text = UI.read_text(encoding='utf-8')
    model = 'data class VoicePanelAudio(' + text.split('data class VoicePanelAudio(', 1)[1].split('\n)', 1)[0] + '\n)'
    return 'package t.mma.ui.miuix\n' + model + '\n'


def compile_envelope(classes, extra=()):
    subprocess.run([JAVAC, '-encoding', 'UTF-8', '-d', str(classes), str(ENVELOPE), *map(str, extra)],
                   check=True, timeout=30)


# Deterministic, test-only producer based on the verified compact format.
# Kept here so CI does not depend on the external reverse-engineering directory.
FIXTURE = r'''package t.mma.hooks.items.voicepreview;
import java.io.*;
import java.nio.charset.StandardCharsets;
import javax.crypto.*;
import javax.crypto.spec.*;
import java.util.Arrays;
public final class VoiceFixture {
  private static byte[] a(String s){return s.getBytes(StandardCharsets.US_ASCII);}
  public static byte[] pack(byte[] cover,byte[] real,String name)throws Exception{return pack(cover,real,name,null);}
  public static byte[] pack(byte[] cover,byte[] real,String name,char[] password)throws Exception{
    ByteArrayOutputStream plain=new ByteArrayOutputStream();
    DataOutputStream data=new DataOutputStream(plain);data.writeUTF("HCHAT-AUDIO-1");data.writeUTF(name);data.write(real);data.close();
    byte[] salt=new byte[16],iv=new byte[16];for(int i=0;i<16;i++){salt[i]=(byte)(i+1);iv[i]=(byte)(31-i);}
    byte[] domain=a("HCHAT-EXACT-1"),keys;
    Mac mac=Mac.getInstance("HmacSHA256");
    if(password!=null){PBEKeySpec spec=new PBEKeySpec(password,salt,210000,512);try{keys=SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();}finally{spec.clearPassword();}}
    else {mac.init(new SecretKeySpec(a("h2jks3lpshii86j5"),"HmacSHA256"));mac.update(domain);byte[] prk=mac.doFinal(salt);mac.init(new SecretKeySpec(prk,"HmacSHA256"));keys=new byte[64];mac.update(domain);System.arraycopy(mac.doFinal(new byte[]{1}),0,keys,0,32);mac.update(domain);System.arraycopy(mac.doFinal(new byte[]{2}),0,keys,32,32);}
    Cipher cipher=Cipher.getInstance("AES/CTR/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,new SecretKeySpec(keys,0,32,"AES"),new IvParameterSpec(iv));byte[] encrypted=cipher.doFinal(plain.toByteArray());
    byte[] metadata=new byte[65];metadata[0]=(byte)(password==null?0:1);System.arraycopy(salt,0,metadata,1,16);System.arraycopy(iv,0,metadata,17,16);
    mac.init(new SecretKeySpec(keys,32,32,"HmacSHA256"));mac.update(domain);mac.update(metadata,0,33);byte[] tag=mac.doFinal(encrypted);System.arraycopy(tag,0,metadata,33,32);
    ByteArrayOutputStream result=new ByteArrayOutputStream();DataOutputStream out=new DataOutputStream(result);out.write(cover);out.writeShort(65535);out.write(a("HCBIN1\n"));out.write(metadata);out.write(encrypted);out.writeLong(72L+encrypted.length);out.write(a("HCHATVOICE1"));out.close();Arrays.fill(keys,(byte)0);return result.toByteArray();
  }
}
'''

CODEC = r'''package t.mma.media
import java.io.File
object CodecFixture {
    var entered: () -> Unit = {}
    val inputs = mutableListOf<String>()
    fun reset() { entered = {}; inputs.clear() }
}
class AudioTransformBridge {
    data class PcmDecodeResult(val code: Int, val sampleRate: Int)
    fun silkToPcm(input: String, output: String, hz: Int): Int {
        CodecFixture.inputs += input; CodecFixture.entered()
        check(File(input).readBytes().let { it.size > 10 && it[0] == 2.toByte() })
        File(output).writeBytes(ByteArray(24000) { 0x31.toByte() }); return 0
    }
    fun autoToMonoPcmWithInfo(input: String, output: String, hz: Int = 24000): PcmDecodeResult = error("unexpected native fallback: $input")
    fun autoToSilk(input: String, output: String, rate: Int): Int { CodecFixture.inputs += input; File(input).copyTo(File(output)); return 0 }
    fun silkToMp3(input: String, output: String, rate: Int): Int { CodecFixture.inputs += input; File(output).writeBytes("ID3".toByteArray() + File(input).readBytes()); return 0 }
}
'''

TEST = r'''package t.mma.ui.miuix
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import t.mma.hooks.items.voicepreview.*
import t.mma.media.CodecFixture

fun main(args: Array<String>) {
    val root = File(args[0]).apply { mkdirs() }; var id = 0
    val cover = byteArrayOf(2) + "#!SILK_V3".toByteArray() + byteArrayOf(4,0,0x11,0x22,0x33,0x44)
    val pcm = File(root,"real.pcm").apply { writeBytes(ByteArray(48000) { 0x62.toByte() }) }
    val wav = File(root,"real.wav"); VoicePanelAudioHeaders.writeWav(pcm,wav,16000)
    val real = wav.readBytes()
    fun input(bytes: ByteArray) = File(root,"input-${id++}.bin").apply { writeBytes(bytes) }
    fun inspect(file: File) = VoicePanelAudioInspector().prepare(file,File(root,"inspect-${id++}")){false}!!
    val packed = VoiceFixture.pack(cover,real,"真实😀.wav")
    val source = input(packed); val stamp = source.lastModified()
    check(HchatVoiceEnvelope.probe(source).status == HchatVoiceEnvelope.Status.ENCRYPTED)
    HchatVoiceEnvelope.decrypt(source,File(root,"direct")).use { result ->
        check(result.coverFile.readBytes().contentEquals(cover))
        check(result.realFile.readBytes().contentEquals(real))
        check(result.originalFileName == "真实😀.wav")
    }
    val audio = inspect(source); val actual = audio.alternative ?: error("missing real track")
    check(audio.trackLabel == "伪装语音" && actual.trackLabel == "真实语音")
    check(audio.realDurationMillis == 500 && audio.sampleRate == 24000 && audio.format == "SILK")
    check(actual.realDurationMillis == 1500 && actual.sampleRate == 16000 && actual.format == "WAV")
    check(audio.sourceBytes == cover.size.toLong() && actual.sourceBytes == real.size.toLong())
    check(File(audio.sourcePath).readBytes().contentEquals(cover) && File(actual.sourcePath).readBytes().contentEquals(real))
    check(audio.sourcePath != source.path && actual.sourcePath != source.path && audio.sourcePath != actual.sourcePath)
    check(!File(audio.playablePath).readBytes().contentEquals(File(actual.playablePath).readBytes()))
    check(source.readBytes().contentEquals(packed) && source.lastModified() == stamp)
    println("PASS real JCE decrypt -> production inspector: default cover/real bytes, duration, rate, labels, metadata isolation and untouched envelope")

    val footerBytes = "HCHATVOICE1".toByteArray().size
    for (removed in 1..(footerBytes - 4)) {
        check(HchatVoiceEnvelope.probe(input(packed.copyOf(packed.size-removed))).status == HchatVoiceEnvelope.Status.CORRUPT)
    }
    for (length in listOf(-1L,0L,72L,HchatVoiceEnvelope.MAX_CIPHER_BYTES+1,Long.MAX_VALUE)) {
        val bad = packed.copyOf()
        java.nio.ByteBuffer.wrap(bad,bad.size-footerBytes-8,8).putLong(length)
        check(HchatVoiceEnvelope.probe(input(bad)).status == HchatVoiceEnvelope.Status.CORRUPT)
    }
    for (offset in listOf(cover.size,cover.size+2,cover.size+2+7)) {
        val bad = packed.copyOf(); bad[offset] = 7
        check(HchatVoiceEnvelope.probe(input(bad)).status == HchatVoiceEnvelope.Status.CORRUPT)
    }
    val markerInside = input(cover + "HCHATVOICE1middle-not-a-footer".toByteArray())
    check(HchatVoiceEnvelope.probe(markerInside).status == HchatVoiceEnvelope.Status.PLAIN)
    val endMarkedCover = cover + byteArrayOf(-1,-1)
    HchatVoiceEnvelope.decrypt(input(VoiceFixture.pack(endMarkedCover,real,"real.wav")),File(root,"end-marker")).use {
        check(it.coverFile.readBytes().contentEquals(endMarkedCover))
    }
    val oversized = input(byteArrayOf(1))
    java.io.RandomAccessFile(oversized,"rw").use {
        it.setLength(HchatVoiceEnvelope.MAX_SOURCE_BYTES+1)
        it.seek(it.length()-footerBytes-8); it.writeLong(73); it.write("HCHATVOICE1".toByteArray())
    }
    check(HchatVoiceEnvelope.probe(oversized).status == HchatVoiceEnvelope.Status.CORRUPT)
    println("PASS real decoder boundary checks: partial footer, signed/zero/min/max cipher lengths, separator/header/mode, embedded-marker plain, preserved SILK end-marker, source size cap")

    val context = android.content.Context()
    for (track in listOf(audio,actual)) {
        val stagedWav = VoicePanelFiles.stage(context,track,"wav")
        check(stagedWav.readBytes().contentEquals(File(track.playablePath).readBytes())); stagedWav.delete()
        CodecFixture.inputs.clear()
        val stagedMp3 = VoicePanelFiles.stage(context,track,"mp3")
        check(CodecFixture.inputs.first() == track.sourcePath)
        check(stagedMp3.readBytes().drop(3).toByteArray().contentEquals(File(track.sourcePath).readBytes())); stagedMp3.delete()
    }
    println("PASS complete production WAV/MP3 staging consumes each selected track exactly; native MP3 boundary explicitly doubled")

    val tampered = packed.copyOf(); tampered[cover.size + 2 + 72] = (tampered[cover.size + 2 + 72].toInt() xor 1).toByte()
    for (bytes in listOf(tampered, VoiceFixture.pack(cover,real,"real.wav","password".toCharArray()), VoiceFixture.pack(cover,byteArrayOf(),"bad.wav"))) {
        val fallback = inspect(input(bytes))
        check(fallback.alternative == null && fallback.notice.isNotBlank())
        check(File(fallback.sourcePath).readBytes().contentEquals(cover) && fallback.sourceBytes == cover.size.toLong())
    }
    val plain = input(cover); val ordinary = inspect(plain)
    check(ordinary.sourcePath == plain.absolutePath && ordinary.alternative == null && ordinary.notice.isEmpty())
    check(HchatVoiceEnvelope.probe(plain).status == HchatVoiceEnvelope.Status.PLAIN)
    val plainWave = inspect(wav)
    check(plainWave.sourcePath == wav.absolutePath && plainWave.realDurationMillis == 1500 && plainWave.alternative == null)
    println("PASS failed authentication/password/invalid real audio retain exact cover only; ordinary SILK and WAV remain compatible")

    val work = File(root,"session"); val session = VoicePanelPreparation(source,work,{_,_->})
    val held = session.prepare()!!; val heldReal = held.alternative!!
    val coverLease = held.retain(); val realLease = heldReal.retain()
    session.close(); check(work.exists())
    val bridged = heldReal.retain() // Existing bridge lease permits next-frame ownership transfer.
    coverLease.close(); coverLease.close(); realLease.close()
    check(work.exists() && File(heldReal.sourcePath).readBytes().contentEquals(real))
    bridged.close(); bridged.close(); check(!work.exists())
    check(runCatching { held.retain() }.isFailure && runCatching { heldReal.retain() }.isFailure)
    check(source.readBytes().contentEquals(packed))
    println("PASS production preparation leases: both tracks retained, close-before-next-frame transfer, idempotent release and final cache cleanup")

    val entered = CountDownLatch(1); val release = CountDownLatch(1); val cancelledWork = File(root,"cancel-session")
    CodecFixture.entered = { entered.countDown(); check(release.await(3,TimeUnit.SECONDS)) }
    val cancelled = VoicePanelPreparation(source,cancelledWork,{_,_->}); var returned: VoicePanelAudio? = audio
    val writer = Thread { returned = cancelled.prepare() }; writer.start(); check(entered.await(3,TimeUnit.SECONDS))
    cancelled.close(); check(cancelledWork.exists()); release.countDown(); writer.join(3000)
    check(!writer.isAlive && returned == null && !cancelledWork.exists()); CodecFixture.reset()
    val initiallyCancelled = File(root,"initial-cancel")
    check(VoicePanelAudioInspector().prepare(source,initiallyCancelled){true} == null && !initiallyCancelled.exists())
    println("PASS close during real envelope inspection/native cover decode waits for writer; no late cache recreation and initial cancel does zero work")
}
'''

EXPORT_FIXTURE = r'''package t.mma.ui.miuix
import android.app.Activity
import android.widget.Toast
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.*
import t.mma.utils.HLog

// Test-only dispatcher seam; the extracted production export body stays verbatim.
// Exercise both legal withContext outcomes instead of assuming IO always suspends.
object Dispatchers {
    var IO: CoroutineDispatcher = kotlinx.coroutines.Dispatchers.IO
}
class GatedIoDispatcher : CoroutineDispatcher() {
    private val lock = Any()
    private var released = false
    private val pending = mutableListOf<Pair<CoroutineContext,Runnable>>()
    override fun dispatch(context: CoroutineContext, block: Runnable) {
        synchronized(lock) {
            if (!released) { pending.add(context to block); return }
        }
        kotlinx.coroutines.Dispatchers.IO.dispatch(context,block)
    }
    fun release() {
        val work = synchronized(lock) {
            released = true
            pending.toList().also { pending.clear() }
        }
        for ((context,block) in work) kotlinx.coroutines.Dispatchers.IO.dispatch(context,block)
    }
}
class ManualDispatcher : CoroutineDispatcher() {
    private val queue = java.util.concurrent.ConcurrentLinkedQueue<Runnable>()
    override fun dispatch(context: CoroutineContext, block: Runnable) { queue.add(block) }
    fun drain() { while (true) (queue.poll() ?: return).run() }
}
class ExportFixture(val activity: Activity, val dispatcher: ManualDispatcher,
    cover: VoicePanelAudio, real: VoicePanelAudio) {
    val scope = CoroutineScope(SupervisorJob() + dispatcher)
    val alive = AtomicBoolean(true)
    val tracks = listOf(cover,real)
    var selectedIndex = 0
    var busy = false
    var closes = 0
    var pauses = 0
    fun pause() { pauses++ }
    fun close() { closes++; alive.set(false) }
    EXPORT
}
fun testExportCapture(root: File, context: android.content.Context, cover: VoicePanelAudio, real: VoicePanelAudio) {
    fun waitFor(label: String, dispatcher: ManualDispatcher, check: () -> Boolean) {
        val end = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < end) { dispatcher.drain(); if (check()) return; Thread.yield() }
        error("Timeout: $label")
    }
    for (inline in listOf(false,true))
        for ((selected,clickedTrack) in listOf(cover,real).withIndex()) for (kind in listOf("wav","mp3")) {
        val gate = GatedIoDispatcher()
        Dispatchers.IO = if (inline) kotlinx.coroutines.Dispatchers.Unconfined else gate
        val refs = AtomicInteger()
        val retained = clickedTrack.copy(retain = { refs.incrementAndGet(); AutoCloseable { refs.decrementAndGet() } })
        val dispatcher = ManualDispatcher(); val host = Activity()
        val fixture = ExportFixture(host,dispatcher,if (selected == 0) retained else cover,if (selected == 1) retained else real)
        fixture.selectedIndex = selected
        fixture.export(kind)
        check(fixture.pauses == 1)
        if (inline) {
            check(!fixture.busy && refs.get() == 0 && fixture.closes == 1) {
                "Immediate $kind completion must release the lease and clear busy before returning"
            }
        } else {
            check(fixture.busy && refs.get() == 1 && fixture.closes == 0) {
                "Gated $kind staging must keep its click-time lease and busy guard"
            }
        }
        fixture.selectedIndex = 1 - selected // Adversarial state change after the click was captured.
        if (!inline) {
            fixture.export(kind); check(fixture.pauses == 1)
            gate.release()
        }
        waitFor("$kind stage",dispatcher) { !fixture.busy }
        check(fixture.closes == 1 && refs.get() == 0 && host.window.decorView.pending.size == 1)
        host.window.decorView.frame()
        val target = File(root,"captured-$inline-$selected.$kind")
        t.mma.hooks.core.HookRegistry.result(host,0x4856,Activity.RESULT_OK,
            android.content.Intent().apply { data = android.net.Uri(target) })
        val io = VoicePanelFiles::class.java.getDeclaredField("io").apply { isAccessible = true }.get(VoicePanelFiles) as java.util.concurrent.ExecutorService
        io.submit {}.get(5,java.util.concurrent.TimeUnit.SECONDS)
        val expected = if (kind == "wav") File(clickedTrack.playablePath).readBytes() else "ID3".toByteArray() + File(clickedTrack.sourcePath).readBytes()
        check(target.readBytes().contentEquals(expected)) { "$kind used a different selected track" }
        check(host.application.callbacks.isEmpty()); fixture.scope.cancel()
    }
    Dispatchers.IO = kotlinx.coroutines.Dispatchers.IO
    // A retain failure must be contained and busy must recover, not escape launch.
    val dispatcher = ManualDispatcher(); val bad = real.copy(retain = { error("closed session") })
    val fixture = ExportFixture(Activity(),dispatcher,cover,bad).apply { selectedIndex = 1 }
    fixture.export("wav"); dispatcher.drain()
    check(!fixture.busy && fixture.closes == 0 && fixture.activity.window.decorView.pending.isEmpty())
    fixture.scope.cancel()
    println("PASS verbatim export + real coroutines: deterministic gated IO and immediate completion, both tracks' click-time WAV/MP3 capture, UNDISPATCHED lease, duplicate guard, close-before-picker, release and failed-retain recovery")
}
'''


def main():
    from test_voice_panel_audio import STUBS as AUDIO_STUBS
    from test_voice_panel_lifecycle import STUBS as LIFECYCLE_STUBS
    dependencies = [UI, INSPECTOR, FEATURE, ENVELOPE, MAIN / 'ui/miuix/VoicePanelFiles.kt', Path(__file__)]
    before = {str(p.relative_to(ROOT)): hashlib.sha256(p.read_bytes()).hexdigest() for p in dependencies}
    feature = FEATURE.read_text(encoding='utf-8')
    declaration = feature.index('internal class VoicePanelPreparation(')
    body = feature.index(') : AutoCloseable {',declaration)
    preparation = feature[declaration:body] + production_block(feature, ') : AutoCloseable {')
    preparation = ('package t.mma.hooks.items.voicepreview\nimport java.io.File\nimport java.io.IOException\n'
                   'import java.util.concurrent.CancellationException\nimport java.util.concurrent.TimeUnit\n'
                   'import t.mma.ui.miuix.VoicePanelAudio\n' + preparation)
    stubs = {key: value for key,value in LIFECYCLE_STUBS.items()
             if key not in ('Headers.kt','Codec.kt','Media.kt','Ui.kt')}
    stubs.update({'Media.kt': AUDIO_STUBS['Media.kt'], 'Codec.kt': CODEC,
                  'Audio.kt': audio_model() + '\nfun android.content.Intent.preferSystemDocumentsUi(context: android.content.Context) = this\n',
                  'Preparation.kt': preparation, 'Test.kt': TEST})
    ui = UI.read_text(encoding='utf-8')
    stubs['ExportFixture.kt'] = EXPORT_FIXTURE.replace('    EXPORT',production_block(ui,'fun export(kind: String) {'))
    stubs['Test.kt'] = TEST.replace('    val tampered =', '    testExportCapture(root,context,audio,actual)\n    val tampered =',1)
    with tempfile.TemporaryDirectory(prefix='.voice-encrypted-test-',dir=ROOT) as directory:
        target = Path(directory); classes = target / 'classes'; classes.mkdir()
        fixture = target / 'VoiceFixture.java'; fixture.write_text(FIXTURE,encoding='utf-8')
        compile_envelope(classes,[fixture])
        for name,content in stubs.items(): (target / name).write_text(content,encoding='utf-8')
        coroutines = next(LIB.glob('kotlinx-coroutines-core-jvm-*.jar'))
        classpath = os.pathsep.join(map(str,[classes,STDLIB,coroutines]))
        subprocess.run([JAVA,'-Xmx384m','-cp',str(LIB / '*'),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
                        '-nowarn','-no-stdlib','-no-reflect','-classpath',classpath,'-d',str(classes),
                        *map(str,target.glob('*.kt')),str(INSPECTOR),str(MAIN / 'ui/miuix/VoicePanelFiles.kt')],check=True,timeout=90)
        subprocess.run([JAVA,'-Dvoice.lifecycle.root='+str(target / 'files'),'-cp',classpath,
                        't.mma.ui.miuix.TestKt',str(target / 'files')],check=True,timeout=30)
    after = {str(p.relative_to(ROOT)): hashlib.sha256(p.read_bytes()).hexdigest() for p in dependencies}
    assert before == after, 'Production/test dependencies changed during encrypted regression; rerun required'
    for name,digest in before.items(): print(f'SHA256 {name} {digest}')
    print('PASS real envelope/production dual-track preparation and staging; hashes stable; fixtures cleaned')


if __name__ == '__main__':
    main()
