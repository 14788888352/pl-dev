"""Offline Android SDK compile and JVM regression for panel layout and asset IO.

Use JAVA_HOME, ANDROID_JAR (API 36), KOTLIN_LIB_DIR (K2 + stdlib), JSON_JAR
(org.json) and optionally HCHAT_TEST_TMP. The JVM runs the production sources
against real org.json and files, with ImageIO standing in for Android codecs.
"""
from __future__ import annotations

import os
from pathlib import Path
import shutil
import subprocess
import tempfile


ROOT = Path(__file__).resolve().parents[1]
BASE = ROOT / "app/src/main/java/t/mma/hooks/items/homesidepanel/panel"
TOOLS = ROOT.parent / ".toolchain"
LIBS = Path(os.environ.get("KOTLIN_LIB_DIR", TOOLS / "folded-kotlin"))
ANDROID = Path(os.environ.get("ANDROID_JAR", TOOLS / "android-sdk/platforms/android-36/android.jar"))
JSON_CACHE = TOOLS / "gradle-home/caches/modules-2/files-2.1/org.json/json"
JSON = Path(os.environ["JSON_JAR"]) if os.environ.get("JSON_JAR") else next(
    JSON_CACHE.glob("*/*/json-[0-9]*.jar"), None)


def java_executable() -> str:
    if configured := os.environ.get("JAVA") or os.environ.get("JAVA_BIN"):
        return configured
    home = os.environ.get("JAVA_HOME")
    for folder in [Path(home)] if home else sorted(TOOLS.glob("jdk-*")):
        java = folder / "bin" / ("java.exe" if os.name == "nt" else "java")
        if java.is_file():
            return str(java)
    return shutil.which("java") or "java"


COMMON = {
    "Weather.kt": """package t.mma.hooks.items.homeextension
object HomeWeather { data class City(val name:String, val latitude:Double, val longitude:Double) }
""",
    "Storage.kt": """package t.mma.preferences
object HchatStorage { fun storageDir(context:android.content.Context):java.io.File = context.filesDir }
""",
}

JVM = {
    "Context.kt": """package android.content
class Context(val filesDir:java.io.File) { val contentResolver = ContentResolver() }
class ContentResolver { fun openInputStream(uri:android.net.Uri) = uri.open() }
class SharedPreferences {
    val values = mutableMapOf<String,Any>()
    var writes = 0
    var success = true
    fun getString(key:String, default:String?) = (values[key] ?: default) as String?
    fun edit() = Editor()
    inner class Editor {
        private val pending = mutableMapOf<String,String>()
        fun putString(key:String,value:String) = apply { pending[key] = value }
        fun commit():Boolean { writes++; if (success) values.putAll(pending); return success }
    }
}
""",
    "Uri.kt": """package android.net
class Uri(val open:()->java.io.InputStream?)
""",
    "Exif.kt": """package android.media
class ExifInterface(input:java.io.InputStream) {
    companion object {
        const val TAG_ORIENTATION = "Orientation"
        const val ORIENTATION_NORMAL = 1; const val ORIENTATION_FLIP_HORIZONTAL = 2
        const val ORIENTATION_ROTATE_180 = 3; const val ORIENTATION_FLIP_VERTICAL = 4
        const val ORIENTATION_TRANSPOSE = 5; const val ORIENTATION_ROTATE_90 = 6
        const val ORIENTATION_TRANSVERSE = 7; const val ORIENTATION_ROTATE_270 = 8
        var orientation = 1
    }
    fun getAttributeInt(key:String, default:Int) = orientation
}
""",
    "Graphics.kt": """package android.graphics
import javax.imageio.ImageIO
class Matrix {
    var swap = false
    fun setRotate(degrees:Float) { swap = kotlin.math.abs(degrees) == 90f }
    fun postScale(x:Float,y:Float) = true
    fun setScale(x:Float,y:Float) {}
}
class Bitmap(val width:Int, val height:Int) {
    var recycled = false
    fun recycle() { recycled = true }
    companion object {
        fun createBitmap(src:Bitmap,x:Int,y:Int,w:Int,h:Int,m:Matrix,filter:Boolean) =
            if (m.swap) Bitmap(h,w) else Bitmap(w,h)
    }
}
object BitmapFactory {
    class Options {
        var inJustDecodeBounds = false; var inSampleSize = 1; var inScaled = true
        var outWidth = -1; var outHeight = -1
    }
    var lastSample = 0
    fun decodeStream(input:java.io.InputStream,padding:Any?,opts:Options):Bitmap? {
        ImageIO.createImageInputStream(input).use { stream ->
            val readers = ImageIO.getImageReaders(stream)
            if (!readers.hasNext()) return null
            val reader = readers.next()
            try {
                reader.input = stream
                opts.outWidth = reader.getWidth(0); opts.outHeight = reader.getHeight(0)
                if (opts.inJustDecodeBounds) return null
                lastSample = opts.inSampleSize
                val param = reader.defaultReadParam
                param.setSourceSubsampling(lastSample,lastSample,0,0)
                val image = reader.read(0,param)
                return Bitmap(image.width,image.height)
            } finally { reader.dispose() }
        }
    }
}
""",
}


TEST = r'''package t.mma.hooks.items.homesidepanel.panel
import android.content.Context
import android.content.SharedPreferences
import android.graphics.BitmapFactory
import android.media.ExifInterface
import android.net.Uri
import java.awt.image.BufferedImage
import java.io.*
import java.nio.file.Files
import java.util.UUID
import javax.imageio.ImageIO
import t.mma.hooks.items.homesidepanel.panel.data.*

private fun rejected(block:()->Unit) = check(runCatching(block).isFailure)

private fun layouts() = with(PanelLayout) {
    val base = defaults()
    check(base == defaults() && base == decode(encode(base)))
    check(base.map { it.type.name } == listOf("DATE_TIME","WEATHER","WALLET","VERTICAL_ACTIONS","HITOKOTO"))
    check(base[3].actions.map { it.kind.name } == listOf("ADD_FRIEND","MOMENTS","CHANNELS","MARK_ALL_READ","WEKIT_SETTINGS"))
    check(base[3].actions.last().kind.title == "Hchat设置")
    val ids = base.map { it.id } + base[3].actions.map { it.id }
    check(ids.toSet().size == ids.size && ids.all { UUID.fromString(it).toString() == it })
    check(PanelCard(PanelCardType.WEATHER).id != PanelCard(PanelCardType.WEATHER).id)
    val image = PanelCard(PanelCardType.IMAGE, imageAssetId=UUID.randomUUID().toString(),
        imageWidthPx=10000, imageHeightPx=5000, heightDp=800)
    val all = listOf(base[0].copy(showLunarCalendar=true), base[1].copy(city=PanelWeatherCity("城市",-90.0,180.0)),
        base[2].copy(hideBalanceByDefault=true), base[3],
        base[4].copy(settings=PanelHitokotoSettings(setOf("l","a"),0,1000,false,false)),
        PanelCard(PanelCardType.HORIZONTAL_ACTIONS,actions=PanelActionKind.entries.map { PanelAction(it) }),
        PanelCard(PanelCardType.IMAGE,heightDp=80)) + PanelScale.entries.map { image.copy(id=it.name,scaleMode=it) }
    check(PanelCardType.entries.size == 7 && PanelActionKind.entries.size == 11 && PanelScale.entries.size == 4)
    check(decode(encode(all)) == all && decode(encode(emptyList())).isEmpty())
    check(decode(encode(listOf(image.copy(imageWidthPx=100,imageHeightPx=1)))).single().imageWidthPx == 100)
    check(decode("""{"extra":true,"cards":[{"cardType":"image","id":"old"}]}""").single() == PanelCard(PanelCardType.IMAGE,"old"))
    println("PASS stable defaults, 7 cards / 11 actions / 4 scales, JSON round trip and omitted v1 defaults")

    val prefs = SharedPreferences()
    prefs.values.putAll(mapOf("weather_city" to "成都", "weather_lat" to "30.67", "weather_lon" to "104.06"))
    check(load(prefs)[1].city == PanelWeatherCity("成都",30.67,104.06) && prefs.writes == 0)
    prefs.values["weather_lat"] = "NaN"; check(load(prefs) == base)
    prefs.values["weather_lat"] = "30.67"
    for (raw in listOf("", "{", "{}", """{"version":2,"cards":[]}""", """{"version":"1","cards":[]}""",
        """{"cards":[]} extra""", """{"cards":[{"id":"x","cardType":"new"}]}""",
        """{"cards":[{"id":"x","cardType":"image","heightDp":80.1}]}""",
        """{"cards":[{"id":1,"cardType":"wallet"}]}""", encode(base).replace("CHANNELS","UNKNOWN"),
        encode(base).replace(base.first().id,base.last().id),
        encode(all).replace("\"imageWidthPx\":10000", "\"imageWidthPx\":10001"),
        encode(all).replace("AUTO_RATIO","UNKNOWN"),encode(all).replace("\"heightDp\":800", "\"heightDp\":801"))) {
        rejected { decode(raw) }; prefs.values[KEY] = raw
        check(load(prefs) == base && prefs.values[KEY] == raw && prefs.writes == 0)
    }
    prefs.values[KEY] = 42; check(load(prefs) == base && prefs.values[KEY] == 42)
    check(save(prefs,all)); check(load(prefs) == all && prefs.writes == 1)
    val bad = listOf(image.copy(id=" "),image.copy(heightDp=81),image.copy(heightDp=72),image.copy(heightDp=808),
        image.copy(imageAssetId="../xxx"),image.copy(imageAssetId="0-0-0-0-0"),image.copy(imageAssetId=null),
        image.copy(imageAssetId="AAAAAAAA-AAAA-AAAA-AAAA-AAAAAAAAAAAA"),image.copy(imageHeightPx=null),
        image.copy(imageWidthPx=10001),image.copy(imageWidthPx=0),image.copy(imageWidthPx=Int.MAX_VALUE),
        image.copy(imageWidthPx=101,imageHeightPx=1),base[1].copy(city=PanelWeatherCity("",1.0,2.0)),
        base[4].copy(settings=PanelHitokotoSettings(emptySet())),base[4].copy(settings=PanelHitokotoSettings(minLength=3,maxLength=1)))
    bad.forEach { check(!save(prefs,listOf(it))) }
    check(!save(prefs,base+base.first()))
    check(!save(prefs,base+base[3].copy(id="other")))
    check(!save(prefs,listOf(base[3].copy(actions=listOf(PanelAction(PanelActionKind.SCAN," "))))))
    check(prefs.writes == 1 && load(prefs) == all)
    prefs.success = false; check(!save(prefs,base))
    println("PASS legacy city fallback, corrupt/future raw preservation, IDs, field limits and failed commit")
}

private fun png(w:Int,h:Int) = ByteArrayOutputStream().also {
    ImageIO.write(BufferedImage(w,h,BufferedImage.TYPE_INT_RGB),"png",it)
}.toByteArray()

private fun images(root:File) {
    ImageIO.setUseCache(false)
    val store = PanelImages(Context(root))
    val card = PanelCard(PanelCardType.IMAGE,scaleMode=PanelScale.AUTO_RATIO)
    val bytes = png(3072,1024)
    val uri = Uri { bytes.inputStream() }
    val dir = File(root,"side_panel/panel_1970")
    ExifInterface.orientation = 6
    val first = store.importImage(uri,card)
    val file = File(dir,first.imageAssetId!!)
    check(file.readBytes().contentEquals(bytes) && file.name == UUID.fromString(file.name).toString())
    check(first.id == card.id && first.imageWidthPx == 1024 && first.imageHeightPx == 3072)
    val decoded = checkNotNull(store.decode(first.copy(imageWidthPx=1,imageHeightPx=1)))
    check(decoded.width == 512 && decoded.height == 1536 && !decoded.recycled && BitmapFactory.lastSample == 2)
    ExifInterface.orientation = 1
    val second = store.importImage(uri,first)
    check(first.imageAssetId != second.imageAssetId && file.exists())
    store.delete(second.imageAssetId!!); check(store.decode(second) == null && file.exists())
    val sentinel = File(dir.parentFile,"legacy.jpg").apply { writeBytes(bytes) }
    for (id in listOf("../legacy.jpg",sentinel.absolutePath,"0-0-0-0-0",file.name+".part")) {
        check(store.decode(card.copy(imageAssetId=id)) == null); store.delete(id); check(sentinel.exists())
    }
    val link = File(dir,UUID.randomUUID().toString()).toPath()
    if (runCatching { Files.createSymbolicLink(link,sentinel.toPath()) }.isSuccess) {
        val id = link.fileName.toString()
        check(store.decode(card.copy(imageAssetId=id)) == null); store.delete(id)
        check(Files.isSymbolicLink(link) && sentinel.exists()); Files.delete(link)
    }
    println("PASS PNG import, EXIF fixture, bounded subsampling, isolated immutable assets and traversal rejection")
    val max = 50 * 1024 * 1024
    fun padded(size:Int) = Uri { object:InputStream() {
        var pos = 0
        override fun read():Int = error("expected bulk reads")
        override fun read(b:ByteArray,off:Int,len:Int):Int {
            if (pos >= size) return -1
            val count = minOf(size-pos,len)
            b.fill(0,off,off+count)
            if (pos < bytes.size) bytes.copyInto(b,off,pos,minOf(bytes.size,pos+count))
            pos += count; return count
        }
    } }
    val boundary = store.importImage(padded(max),card)
    check(File(dir,boundary.imageAssetId!!).length() == max.toLong()); store.delete(boundary.imageAssetId)
    rejected { store.importImage(padded(max+1),card) }
    rejected { store.importImage(Uri { null }, card) }
    rejected { store.importImage(Uri { png(1,101).inputStream() },card) }
    rejected { store.importImage(Uri { bytes.copyOf(40).inputStream() },card) }
    var closed = false
    val interrupted = Uri { object: java.io.ByteArrayInputStream(bytes) {
        override fun read(b:ByteArray,off:Int,len:Int):Int {
            val count = super.read(b,off,minOf(512,len))
            Thread.currentThread().interrupt()
            return count
        }
        override fun close() { closed = true; super.close() }
    } }
    try { rejected { store.importImage(interrupted,card) } } finally { Thread.interrupted() }
    check(closed)
    check(dir.listFiles()!!.toList() == listOf(file))
    file.writeText("corrupt"); check(store.decode(first) == null)
    store.delete(file.name); store.delete(file.name); check(dir.listFiles()!!.isEmpty() && sentinel.exists())
    println("PASS 50 MiB boundary, invalid image, truncated PNG, interrupted import, .part cleanup and idempotent deletion")
}

fun main(args:Array<String>) { layouts(); images(File(args.single())) }
'''


def main() -> None:
    java = java_executable()
    stdlib = next(LIBS.glob("kotlin-stdlib-[0-9]*.jar"), None)
    if not stdlib or not ANDROID.is_file() or not JSON or not JSON.is_file():
        raise RuntimeError("Set KOTLIN_LIB_DIR, ANDROID_JAR and JSON_JAR to local offline dependencies")
    sources = [BASE / "PanelLayout.kt", BASE / "PanelImages.kt", BASE / "data/HomeSidePanelDataModels.kt"]
    compiler = [java, "-Dfile.encoding=UTF-8", "-Xmx384m", "-cp", str(LIBS / "*"),
                "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect", "-jvm-target", "17"]
    with tempfile.TemporaryDirectory(prefix="panel-layout-", dir=os.environ.get("HCHAT_TEST_TMP")) as tmp:
        for mode, jar, fixtures in [("sdk", ANDROID, COMMON), ("jvm", JSON, {**COMMON, **JVM, "Test.kt": TEST})]:
            work = Path(tmp) / mode
            work.mkdir()
            for name, text in fixtures.items():
                (work / name).write_text(text, encoding="utf-8")
            cp = os.pathsep.join(map(str, (stdlib, jar)))
            out = work / "classes"
            out.mkdir()
            subprocess.run([*compiler, "-classpath", cp, "-d", str(out), *map(str, sources),
                            *map(str, work.glob("*.kt"))], check=True, timeout=120)
            if mode == "sdk":
                print("PASS production panel layout, images and DTO compile against Android SDK", flush=True)
            else:
                subprocess.run([java, "-Djava.awt.headless=true", "-Xmx256m", "-cp", str(out) + os.pathsep + cp,
                                "t.mma.hooks.items.homesidepanel.panel.TestKt", str(work / "storage")],
                               check=True, timeout=60)


if __name__ == "__main__":
    main()
