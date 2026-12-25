"""Exercise the real input menu, button checks and guarded send entry points on the JVM.

No APK, network, Gradle or device. Android UI and the host send boundary are doubles.
"""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
FIXTURES = ROOT / 'scripts/tests/chat_input_menu'
HOOKS = ROOT / 'app/src/main/java/t/mma/hooks'
LIB = Path(os.environ.get('KOTLIN_LIB_DIR', ROOT.parent / '.toolchain/folded-kotlin'))
STD = next(LIB.glob('kotlin-stdlib-[0-9]*.jar'))


def executable(name):
    home = os.environ.get('JAVA_HOME')
    return str(Path(home) / 'bin' / (name + ('.exe' if os.name == 'nt' else ''))) if home else shutil.which(name)


def section(source, start, end):
    first = source.index(start)
    return source[first:source.index(end, first)]


def source(path):
    return (HOOKS / path).read_text(encoding='utf-8')


message = source('api/message/WeChatMessageApi.java')
voice = source('api/media/WeChatVoiceApi.java')
button = source('items/script/ScriptSendButtonHook.kt')
headers = source('items/voicepreview/VoicePanelAudioInspector.kt')
sender = (FIXTURES / 'Sender.java.in').read_text(encoding='utf-8').replace('/* production */', '\n'.join([
    section(message, 'public boolean sendCardXml(', 'private boolean sendAppMsgXml('),
    section(message, 'private Object sendAppMsgXmlResult(', 'private Object parseAppMessage('),
    section(message, 'private boolean isSuccessfulAppMsgPair(', 'private Object newMsgIdTalker('),
    section(message, 'private boolean isSuccessfulPair(', 'private void dispatchLocalSend('),
    section(message, 'private boolean isAppMsgXml(', 'private String buildQuoteXml('),
    section(voice, 'public boolean sendPickedVoice(', 'public MassSendPayload prepareMassSendPayload('),
    voice[voice.index('private static final class PreparedVoice {'):voice.rindex('}')],
] ))
control = (FIXTURES / 'Buttons.kt.in').read_text(encoding='utf-8').replace('/* production */', '\n'.join([
    section(button, 'private const val CHAT_FOOTER', 'private const val TEXT_DECORATION_EXTRA'),
    section(button, 'private val inputFieldCache', 'private val handlers'),
    section(button, 'enum class LongPressTarget', 'fun registerHandler('),
    section(button, 'private fun verifiedFooterForButton(', 'private fun hasLongPressHandler('),
    section(button, 'internal fun readInputText(', 'internal data class RegisteredHandler'),
]))

stubs = {
    'Buttons.kt': control,
    'Headers.kt': 'package t.mma.hooks.items.voicepreview\nimport java.io.*\n' +
                  section(headers, 'internal object VoicePanelAudioHeaders {', '    /** Keep the original') +
                  section(headers, 'fun hasPayload(', '\n    }\n') + '\n    }\n}\n',
    'Content.kt': '''package android.content
open class Context {
    val applicationContext: Context? = null
    val classLoader get() = javaClass.classLoader
    val cacheDir get() = java.io.File(System.getProperty("test.cache"))
    val contentResolver get() = this
    fun openInputStream(uri: java.io.File) = uri.inputStream()
}
open class ContextWrapper(val baseContext: Context) : Context()
class SharedPreferences : HashMap<String,Any>() {
    var writes=0
    fun getBoolean(key:String, fallback:Boolean) = get(key)?.let { it as Boolean } ?: fallback
    fun getInt(key:String, fallback:Int) = get(key)?.let { it as Int } ?: fallback
    fun getString(key:String, fallback:String?) = get(key)?.let { it as String } ?: fallback
    fun edit() = Editor()
    inner class Editor {
        private val pending=linkedMapOf<String,Any>()
        fun putBoolean(key:String,value:Boolean)=apply { pending[key]=value }
        fun putInt(key:String,value:Int)=apply { pending[key]=value }
        fun putString(key:String,value:String)=apply { pending[key]=value }
        fun apply() { putAll(pending); writes++ }
    }
}
''',
    'Storage.kt': '''package t.mma.preferences
object HchatStorage {
    val prefs = android.content.SharedPreferences()
    fun preferences(context:android.content.Context,name:String) = prefs
}''',
    'Activity.kt': '''package android.app
class Activity:android.content.Context() { var isDestroyed=false; var isFinishing=false }''',
    'Media.kt': '''package android.media
class MediaMetadataRetriever {
    fun setDataSource(path: String) {}
    fun extractMetadata(key: Int) = "no"
    fun release() {}
    companion object { const val METADATA_KEY_HAS_AUDIO = 16 }
}''',
    'View.kt': '''package android.view
open class View(val context:android.content.Context, var parent:Any?=null, var id:Int=NO_ID) {
    var isAttachedToWindow=true
    val resources get() = this
    fun getResourceEntryName(id:Int) = mapOf(1 to "bql", 2 to "bjz", 3 to "bkk", 4 to "chat_send_btn", 5 to "chat_plus_btn").getValue(id)
    companion object { const val NO_ID = -1 }
}''',
    'Widgets.kt': '''package android.widget
import android.view.View
open class TextView(parent:View,id:Int): View(parent.context,parent,id) { var text:CharSequence="" }
class Button(parent:View,id:Int): TextView(parent,id)
class ImageButton(parent:View,id:Int): View(parent.context,parent,id)
class Toast {
    fun show() {}
    companion object {
        const val LENGTH_SHORT=0
        var last=""
        fun makeText(a:android.content.Context,m:String,d:Int) = Toast().also { last=m }
    }
}''',
    'HLog.java': '''package t.mma.utils;
public class HLog {public static void e(String message,Throwable failure){throw new AssertionError(message,failure);}}''',
    'Picker.kt': '''package t.mma.hooks.items.sendcardvoice
object SendCardVoiceFilePicker {
    sealed class Result { data class Selected(val path:String):Result(); data object Cancelled:Result(); data class Failed(val message:String):Result() }
    lateinit var result:(Result)->Unit
    fun launch(activity:android.app.Activity,callback:(Result)->Unit) { result=callback }
    fun cancelAll() {}
}''',
    'Music.kt': '''package t.mma.hooks.items.tiantianmusic
import android.content.Context
import java.io.File
object TiantianMusicAudioProcessor {
    data class Track(val file:File,val title:String,val durationMs:Long,val format:String)
    data class Clip(val startMs:Long,val endMs:Long)
    var imports=0; var renders=0
    fun importAudio(context:Context,source:File,displayName:String=source.name,cancelled:()->Boolean={false}):Track? {
        imports++; if(cancelled()) return null
        return Track(File(source.parentFile,"imported.wav").apply { writeBytes(source.readBytes()) },displayName,90000,"WAV")
    }
    fun suggestChorus(track:Track,cancelled:()->Boolean):Clip? = if(cancelled()) null else Clip(30000,60000)
    fun createPreview(track:Track,startMs:Long,endMs:Long,dynamic:Boolean,output:File,cancelled:()->Boolean):Int {
        if(cancelled()) return 0
        renders++; output.writeText("preview"); return (endMs-startMs).toInt()
    }
    fun createVoice(track:Track,startMs:Long,endMs:Long,dynamic:Boolean,output:File,cancelled:()->Boolean):Int {
        if(cancelled()) return 0
        renders++; output.writeText("#!SILK_V3abc"); return (endMs-startMs).toInt()
    }
}''',
    'MusicPicker.kt': '''package t.mma.hooks.items.tiantianmusic
import android.app.Activity
object TiantianMusicFilePicker {
    sealed class Result { data class Selected(val path:String,val displayName:String=java.io.File(path).name):Result(); data object Cancelled:Result(); data class Failed(val message:String):Result() }
    fun interface Ticket { fun cancel() }
    lateinit var result:(Result)->Unit
    fun launch(activity:Activity,callback:(Result)->Unit):Ticket { result=callback; return Ticket {callback(Result.Cancelled)} }
    fun cancelAll() {}
}''',
    'MusicDialog.kt': '''package t.mma.ui.miuix
import android.app.Activity
import t.mma.hooks.items.tiantianmusic.TiantianMusicAudioProcessor
object TiantianMusicDialog {
    lateinit var pick:(((TiantianMusicAudioProcessor.Track?)->Unit)->Unit)
    lateinit var voice:(TiantianMusicAudioProcessor.Track,Long,Long,Boolean,(Boolean)->Unit)->Unit
    lateinit var audioFile:(TiantianMusicAudioProcessor.Track,String,(Boolean)->Unit)->Unit
    lateinit var music:(String,String,String,String,(Boolean)->Unit)->Unit
    lateinit var preview:(TiantianMusicAudioProcessor.Track,Long,Long,Boolean,(java.io.File?)->Unit)->Unit
    lateinit var chorus:(TiantianMusicAudioProcessor.Track,(TiantianMusicAudioProcessor.Clip?)->Unit)->Unit
    lateinit var release:(java.io.File)->Unit
    fun show(activity:Activity,talker:String,isAllowed:()->Boolean,
        onPickAudio:(((TiantianMusicAudioProcessor.Track?)->Unit)->Unit),
        onFindChorus:(TiantianMusicAudioProcessor.Track,(TiantianMusicAudioProcessor.Clip?)->Unit)->Unit,
        onPreview:(TiantianMusicAudioProcessor.Track,Long,Long,Boolean,(java.io.File?)->Unit)->Unit,
        onReleaseFile:(java.io.File)->Unit,
        onSendVoice:(TiantianMusicAudioProcessor.Track,Long,Long,Boolean,(Boolean)->Unit)->Unit,
        onSendAudioFile:(TiantianMusicAudioProcessor.Track,String,(Boolean)->Unit)->Unit,
        onSendMusicLink:(String,String,String,String,(Boolean)->Unit)->Unit,
        onDismiss:()->Unit):VoiceForwardMiuixDialog.DialogHandle {
        check(isAllowed()); pick=onPickAudio; voice=onSendVoice; audioFile=onSendAudioFile; music=onSendMusicLink
        preview=onPreview; chorus=onFindChorus; release=onReleaseFile
        return VoiceForwardMiuixDialog.DialogHandle(onDismiss, {}).also { VoiceForwardMiuixDialog.handle=it; VoiceForwardMiuixDialog.kind="music" }
    }
}''',
    'Host.kt': '''package t.mma.hooks.api.core
import t.mma.hooks.api.ui.*
object WeChatApis {
    val api = fixture.Sender()
    val page = WeChatChatPageApi()
    val life = WeChatLifecycleApi()
    var current:android.app.Activity?=null
     var pkg="com.tencent.mm"
     var hostName="8.0.80"
     var hostCode=3220L
    fun currentActivity()=Current
    object Current { fun currentActivity()=current }
    fun lifecycle()=life
    fun chatPage()=page
    fun message()=this
    fun media()=this
    fun version()=this
     fun packageName()=pkg
     fun versionName()=hostName
     fun versionCode()=hostCode
    fun sender()=api
     fun voices()=api
     fun files()=api
     fun shareMusic(talker:String,title:String,description:String,musicUrl:String,musicDataUrl:String,thumb:ByteArray,appId:String)=true
}''',
}

with tempfile.TemporaryDirectory(prefix='input-menu-') as work:
    tmp = Path(work)
    classes = tmp / 'classes'
    classes.mkdir()
    for name, text in {**stubs, 'Sender.java': sender}.items():
        (tmp / name).write_text(text, encoding='utf-8')
    page = (ROOT / 'app/src/main/java/t/mma/ui/miuix/ChatInputMenuMiuixPage.kt').read_text(encoding='utf-8')
    page = page[page.index('@Composable\ninternal fun ChatInputMenuMiuixPage('):].replace('@Composable\n', '')
    (tmp / 'SettingsProduction.kt').write_text('''package t.mma.ui.miuix
import android.content.Context
import android.widget.Toast
import t.mma.hooks.items.chatinputmenu.ChatInputMenuSettings
''' + page, encoding='utf-8')
    subprocess.run([executable('javac'), '-encoding', 'UTF-8', '-d', str(classes),
                    *map(str, tmp.glob('*.java'))], check=True, timeout=45)
    cp = os.pathsep.join(map(str, [classes, STD]))
    kotlin = [*tmp.glob('*.kt'), *FIXTURES.glob('*.kt'), HOOKS / 'items/chatinputmenu/ChatInputMenuSettings.kt',
              HOOKS / 'items/tiantianmusic/TiantianMusicFiles.kt', HOOKS / 'items/chatinputmenu/TiantianMusicLinks.kt',
              HOOKS / 'items/chatinputmenu/ChatInputMenuRuntime.kt']
    subprocess.run([executable('java'), '-Xmx384m', '-cp', str(LIB / '*'),
                    'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-nowarn', '-no-stdlib', '-no-reflect',
                    '-classpath', cp, '-d', str(classes), *map(str, kotlin)], check=True, timeout=100)
    subprocess.run([executable('java'), '-cp', cp, '-Dtest.cache=' + str(tmp / 'cache'),
                    't.mma.hooks.items.chatinputmenu.MainKt'], check=True, timeout=30)
