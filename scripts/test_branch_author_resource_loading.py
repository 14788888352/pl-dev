#!/usr/bin/env python3
"""Run the complete production author catalog with real JSON and ZIP/classloader IO.

Python 3.10+: python scripts/test_branch_author_resource_loading.py --apk <signed.apk>
ANDROID_JSON_JAR, JSON_JAR or --json-jar selects an existing Android JSON port;
ancestor deps/android-json-*.jar are discovered offline. JDK/Kotlin discovery reuses the
project's existing helpers. A real packaged APK is mandatory (BRANCH_AUTHORS_APK
or --apk, else ancestor */dist/v*/Hchat-release-signed.apk discovery).

The complete Catalog is copied byte-for-byte and compiled, never extracted or
rewritten. Real URLClassLoader reads actual local APK ZIP entries and directory
fixtures. org.json executes the real Android libcore JSON implementation ported
to the JVM; Android framework/device execution is separate. Context/AssetManager/Bitmap/Canvas
and project BuildConfig/HLog are explicit JVM boundaries. Bitmap records the
SHA256 of bytes it receives; Android WebP decoding is outside this test. One
isolated negative source mutation disables loader precedence and must compile
then fail the hidden-package assertion. No Gradle, APK build, downloads or hooks.
All outputs and fixtures stay beside the repository by default.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import sys
import tempfile
import zipfile

sys.dont_write_bytecode = True
import check_native_jump_bar_sdk as tools
import check_voice_panel_ui_sdk as sdk

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / 'app/src/main/java/t/mma/ui/miuix/BranchAuthorCatalog.kt'
ASSETS = ROOT / 'app/src/main/assets/branch_authors'

BOUNDARIES = {
    'Context.kt': r'''package android.content
import android.content.res.AssetManager
open class Context(val packageName:String="com.tencent.mm", val assets:AssetManager=AssetManager()) {
    var module:Context?=null
    var hidden=false
    var queries=0
    var requestedPackage:String?=null
    var requestedFlags:Int?=null
    fun createPackageContext(name:String,flags:Int):Context {
        queries++; requestedPackage=name; requestedFlags=flags
        if(hidden) throw PackageNotFoundException(name)
        return module ?: throw PackageNotFoundException(name)
    }
    class PackageNotFoundException(name:String):Exception("PackageManager hidden package: $name")
    companion object { const val CONTEXT_IGNORE_SECURITY=2 }
}
''',
    'Assets.kt': r'''package android.content.res
import java.io.InputStream
class AssetManager(val files:MutableMap<String,ByteArray> = mutableMapOf(),val trap:Boolean=false) {
    val opened=mutableListOf<String>()
    val factories=mutableMapOf<String,()->InputStream>()
    fun open(path:String):InputStream {
        opened.add(path)
        check(!trap) { "HOST ASSET TRAP: $path" }
        return factories[path]?.invoke() ?: files[path]?.inputStream() ?: throw java.io.FileNotFoundException(path)
    }
}
''',
    'Graphics.kt': r'''package android.graphics
import java.security.MessageDigest
class Rect(val left:Int,val top:Int,val right:Int,val bottom:Int)
class Paint(flags:Int=0) { companion object {const val ANTI_ALIAS_FLAG=1;const val FILTER_BITMAP_FLAG=2} }
class Bitmap(val width:Int,val height:Int,var bytesSha256:String="") {
    var isRecycled=false
    fun recycle(){isRecycled=true}
    enum class Config {ARGB_8888}
    companion object {fun createBitmap(w:Int,h:Int,config:Config)=Bitmap(w,h)}
}
object BitmapFactory {
    class Options {var inJustDecodeBounds=false;var outWidth=0;var outHeight=0;var inSampleSize=1;var inPreferredConfig=Bitmap.Config.ARGB_8888}
    val inputHashes=mutableListOf<String>()
    fun decodeByteArray(bytes:ByteArray,start:Int,size:Int,options:Options):Bitmap? {
        val digest=MessageDigest.getInstance("SHA-256").digest(bytes.copyOfRange(start,start+size)).joinToString(""){"%02x".format(it.toInt() and 255)}
        inputHashes.add(digest)
        if(String(bytes)=="BADIMAGE") {options.outWidth=-1;options.outHeight=-1;return null}
        options.outWidth=512;options.outHeight=512
        if(options.inJustDecodeBounds)return null
        return Bitmap(512/options.inSampleSize,512/options.inSampleSize,digest)
    }
}
class Canvas(val output:Bitmap) {
    fun drawBitmap(source:Bitmap,src:Rect,dst:Rect,paint:Paint){output.bytesSha256=source.bytesSha256}
}
''',
    'BuildConfig.kt': '''package t.mma\nobject BuildConfig {const val APPLICATION_ID="t.mma"}\n''',
    'HLog.kt': '''package t.mma.utils\nobject HLog {val failures=mutableListOf<String>();fun e(message:String,cause:Throwable){failures.add(message+": "+cause.javaClass.name)}}\n''',
}

HARNESS = r'''package t.mma.ui.miuix
import android.content.Context
import android.content.res.AssetManager
import android.graphics.BitmapFactory
import java.io.*
import java.net.URL
import java.net.URLClassLoader
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.ZipFile
import org.json.JSONObject

private var assertions=0
private var cases=0
private fun verify(value:Boolean,message:String) {assertions++;check(value){message}}
private inline fun test(name:String,body:()->Unit) {body();cases++;println("PASS CASE: $name")}
private fun sha(data:ByteArray)=MessageDigest.getInstance("SHA-256").digest(data).joinToString(""){"%02x".format(it.toInt() and 255)}
private fun bytes(text:String)=text.toByteArray(Charsets.UTF_8)
private const val MANIFEST="assets/branch_authors/members.json"
private const val MODULE_MANIFEST="branch_authors/members.json"
private fun document(vararg names:String):ByteArray=bytes("""{"schemaVersion":1,"members":[${names.mapIndexed { i,n -> """{"id":"member-$i","nickname":"$n","avatar":"member-$i.webp"}""" }.joinToString(",")}]}""")

private class Tracked(delegate:InputStream,val name:String,val interruptAfterRead:Boolean=false):FilterInputStream(delegate) {
    var closed=false
    var reads=0
    override fun read(b:ByteArray,off:Int,len:Int):Int {
        reads++;val count=super.read(b,off,len)
        if(interruptAfterRead && count>0)Thread.currentThread().interrupt()
        return count
    }
    override fun close(){closed=true;super.close()}
}
private class JarLoader(url:URL):URLClassLoader(arrayOf(url),null) {
    val requested=mutableListOf<String>()
    val streams=mutableListOf<Tracked>()
    override fun getResourceAsStream(name:String):InputStream? {
        requested.add(name)
        return super.getResourceAsStream(name)?.let {Tracked(it,name).also {s->streams.add(s)}}
    }
}
private class MemoryLoader(val data:MutableMap<String,ByteArray> = mutableMapOf()):ClassLoader(null) {
    val requested=mutableListOf<String>()
    val streams=mutableListOf<Tracked>()
    val factories=mutableMapOf<String,()->InputStream>()
    var manifestFailure:Exception?=null
    override fun getResourceAsStream(name:String):InputStream? {
        requested.add(name)
        if(name==MANIFEST)manifestFailure?.let {throw it}
        return (factories[name]?.invoke() ?: data[name]?.inputStream())?.let {Tracked(it,name).also {s->streams.add(s)}}
    }
}
private fun hiddenHost():Context=Context(assets=AssetManager(trap=true)).apply{hidden=true}
private fun moduleContext(catalog:ByteArray=document("context author"),images:Boolean=true):Context {
    val assets=AssetManager(mutableMapOf(MODULE_MANIFEST to catalog))
    if(images)assets.files["branch_authors/member-0.webp"]=bytes("CONTEXT_AVATAR")
    return Context("t.mma",assets)
}
private fun host(module:Context)=Context(assets=AssetManager(trap=true)).apply{this.module=module}
private fun loader(catalog:ByteArray=document("loader author"),images:Boolean=true)=MemoryLoader(mutableMapOf(MANIFEST to catalog)).apply {
    if(images)data["assets/branch_authors/member-0.webp"]=bytes("LOADER_AVATAR")
}
private fun failure(block:()->Unit):Throwable {
    val failure=try {block();null}catch(cause:Throwable){cause}
    verify(failure!=null,"expected load failure")
    return requireNotNull(failure)
}
private fun allClosed(loader:MemoryLoader)=loader.streams.all {it.closed}

fun main(args:Array<String>) {
    val apk=File(args[0]);val directory=File(args[1])
    val expected=ZipFile(apk).use {zip ->
        listOf("langlang.webp","wu-shi-tian-kong.webp").associateWith {name ->
            zip.getInputStream(zip.getEntry("assets/branch_authors/$name")).use {sha(it.readBytes())}
        }
    }
    test("real org.json parses schema integer without coercion") {
        val schema=JSONObject("""{"schemaVersion":1}""").get("schemaVersion")
        verify(schema is Int && schema==1,"real JSON integer type")
    }
    // Keep this first actual load: the mutation must fail for the precise hidden-host reason.
    test("actual APK URLClassLoader succeeds while PackageManager hides module") {
        val context=hiddenHost()
        JarLoader(apk.toURI().toURL()).use { resourceLoader ->
            val result=try {BranchAuthorCatalog.load(context,resourceLoader)}catch(cause:Throwable) {
                throw AssertionError("hidden-package loader must succeed without PackageManager",cause)
            }
            verify(result.map {it.nickname}==listOf("浪浪","雾是天空想流泪"),"actual APK member identity")
            verify(context.queries==0,"loader success must skip PackageManager")
            verify(context.assets.opened.isEmpty(),"actual APK path never opens host assets")
            verify(resourceLoader.requested==listOf(MANIFEST,"assets/branch_authors/langlang.webp","assets/branch_authors/wu-shi-tian-kong.webp"),"actual APK exact resource names")
            for(member in result) verify(member.bitmap?.bytesSha256==expected[member.avatar],"actual APK corresponding avatar bytes ${member.id}")
            verify(resourceLoader.streams.size==3 && resourceLoader.streams.all {it.closed},"APK resource streams close")
        }
    }
    test("single argument load uses defining loader rather than thread or host loader") {
        val context=hiddenHost()
        val thread=Thread.currentThread();val previous=thread.contextClassLoader
        val foreign=loader(document("FOREIGN_THREAD_MEMBER"))
        try {
            thread.contextClassLoader=foreign
            val result=BranchAuthorCatalog.load(context)
            verify(result.map {it.nickname}==listOf("浪浪","雾是天空想流泪"),"single argument actual member identity")
            for(member in result)verify(member.bitmap?.bytesSha256==expected[member.avatar],"single argument matching avatar input")
            verify(foreign.requested.isEmpty(),"thread loader ignored")
            verify(context.queries==0 && context.assets.opened.isEmpty(),"defining loader bypasses host")
        } finally {thread.contextClassLoader=previous}
    }
    test("real directory URLClassLoader uses same packaged asset namespace") {
        val context=hiddenHost()
        JarLoader(directory.toURI().toURL()).use { resourceLoader ->
            val result=BranchAuthorCatalog.load(context,resourceLoader)
            verify(result.size==2,"directory members")
            for(member in result)verify(member.bitmap?.bytesSha256==expected[member.avatar],"directory avatar bytes")
            verify(context.queries==0 && context.assets.opened.isEmpty(),"directory source avoids host")
            verify(resourceLoader.streams.all {it.closed},"directory streams close")
        }
    }
    test("null loader falls back to verified module Context") {
        val module=moduleContext();val context=host(module)
        val result=BranchAuthorCatalog.load(context,null)
        verify(result.single().nickname=="context author","null-loader context author")
        verify(result.single().bitmap?.bytesSha256==sha(bytes("CONTEXT_AVATAR")),"context avatar identity")
        verify(context.queries==1 && context.requestedPackage=="t.mma" && context.requestedFlags==2,"fallback package request")
        verify(context.assets.opened.isEmpty(),"fallback host assets untouched")
    }
    test("missing loader manifest falls back to module Context") {
        val context=host(moduleContext());val resources=MemoryLoader()
        verify(BranchAuthorCatalog.load(context,resources).size==1,"missing manifest fallback")
        verify(resources.requested==listOf(MANIFEST) && context.queries==1,"missing loader manifest checked once")
        verify(context.assets.opened.isEmpty(),"missing manifest never host assets")
    }
    test("loader opening exception falls back to module Context") {
        val context=host(moduleContext());val resources=MemoryLoader().apply {manifestFailure=IOException("loader fixture")}
        verify(BranchAuthorCatalog.load(context,resources).size==1,"opening exception context fallback")
        verify(context.queries==1 && context.assets.opened.isEmpty(),"opening exception verified context only")
    }
    test("module Context passed directly avoids package lookup") {
        val context=moduleContext().apply {hidden=true}
        verify(BranchAuthorCatalog.load(context,null).single().nickname=="context author","direct module Context")
        verify(context.queries==0,"module Context bypasses PackageManager")
    }
    test("wrong returned Context rejected before touching its assets") {
        val wrong=Context("com.other",AssetManager(trap=true));val context=host(wrong)
        val cause=failure {BranchAuthorCatalog.load(context,null)}
        verify(cause is IllegalArgumentException && cause.message=="作者资源上下文异常","wrong Context rejection")
        verify(wrong.assets.opened.isEmpty() && context.assets.opened.isEmpty(),"wrong Context and host assets untouched")
    }
    test("module invisible with no loader remains a real failure") {
        val context=hiddenHost()
        verify(failure {BranchAuthorCatalog.load(context,null)} is Context.PackageNotFoundException,"hidden package exception propagates")
        verify(context.assets.opened.isEmpty(),"invisible package never host assets")
    }
    test("loader manifest locks source and skips available Context avatar") {
        val context=host(moduleContext());val resources=loader(images=false)
        val result=BranchAuthorCatalog.load(context,resources)
        verify(result.single().nickname=="loader author" && result.single().bitmap==null,"loader missing image placeholder")
        verify(context.queries==0 && context.module!!.assets.opened.isEmpty(),"missing loader image never mixes Context")
        verify(allClosed(resources),"loader missing image closes manifest")
    }
    test("Context manifest locks source and skips loader-only image") {
        val module=moduleContext(images=false);val context=host(module)
        val resources=MemoryLoader(mutableMapOf("assets/branch_authors/member-0.webp" to bytes("FOREIGN_LOADER_AVATAR")))
        val result=BranchAuthorCatalog.load(context,resources)
        verify(result.single().bitmap==null && result.single().nickname=="context author","Context missing image placeholder")
        verify(resources.requested==listOf(MANIFEST),"fallback Context never switches back to loader")
        verify(context.assets.opened.isEmpty(),"Context source still avoids host")
    }
    test("invalid loader JSON is rejected rather than silently changing source") {
        val context=host(moduleContext());val resources=loader(bytes("{broken"))
        failure {BranchAuthorCatalog.load(context,resources)}
        verify(context.queries==0 && context.module!!.assets.opened.isEmpty(),"invalid loader JSON no source mixing")
        verify(allClosed(resources),"invalid JSON stream closes")
    }
    test("real JSON strict schema and field validation") {
        val documents=listOf(
            """{"schemaVersion":"1","members":[]}""",
            """{"schemaVersion":1.0,"members":[]}""",
            """{"schemaVersion":true,"members":[]}""",
            """{"schemaVersion":2,"members":[]}""",
            """{"schemaVersion":2147483648,"members":[]}""",
            """{"schemaVersion":1,"members":[{"id":3,"nickname":"name","avatar":"a.webp"}]}""",
            """{"schemaVersion":1,"members":[{"id":"a","nickname":false,"avatar":"a.webp"}]}""",
            """{"schemaVersion":1,"members":[{"id":"a","nickname":"name","avatar":1}]}""",
            """{"schemaVersion":1,"members":[{"id":"a","nickname":"name","avatar":"../a.webp"}]}""",
            """{"schemaVersion":1,"members":[{"id":"a","nickname":"","avatar":"a.webp"}]}"""
        )
        for(text in documents) {
            val resources=loader(bytes(text));failure {BranchAuthorCatalog.load(hiddenHost(),resources)}
            verify(allClosed(resources),"strict JSON stream closes")
        }
    }
    test("real JSON Unicode nickname preserves exact code points") {
        val name="作者😀👑"
        verify(BranchAuthorCatalog.load(hiddenHost(),loader(document(name))).single().nickname==name,"Unicode nickname preserved")
    }
    test("empty JSON members remains a successful empty catalog") {
        val resources=loader(document(),images=false)
        verify(BranchAuthorCatalog.load(hiddenHost(),resources).isEmpty(),"empty catalog success")
        verify(resources.requested==listOf(MANIFEST) && allClosed(resources),"empty catalog one closed stream")
    }
    test("bad image decode keeps member nickname and placeholder") {
        val resources=loader().apply {data["assets/branch_authors/member-0.webp"]=bytes("BADIMAGE")}
        val result=BranchAuthorCatalog.load(hiddenHost(),resources)
        verify(result.single().nickname=="loader author" && result.single().bitmap==null,"bad image keeps member")
        verify(allClosed(resources),"bad image stream closes")
    }
    test("oversized manifest read closes stream and fails") {
        val resources=loader(ByteArray(2*1024*1024+1){32},images=false)
        verify(failure {BranchAuthorCatalog.load(hiddenHost(),resources)}.message=="作者资源过大","manifest bound")
        verify(allClosed(resources),"oversized manifest closes")
    }
    test("oversized image read closes stream and keeps placeholder") {
        val resources=loader().apply {data["assets/branch_authors/member-0.webp"]=ByteArray(128*1024+1){1}}
        verify(BranchAuthorCatalog.load(hiddenHost(),resources).single().bitmap==null,"image bound placeholder")
        verify(allClosed(resources),"oversized image closes")
    }
    test("preexisting interruption opens no source") {
        val resources=loader();val context=hiddenHost()
        try {
            Thread.currentThread().interrupt()
            verify(failure {BranchAuthorCatalog.load(context,resources)} is InterruptedException,"preinterrupted exception")
            verify(resources.requested.isEmpty() && context.queries==0,"preinterrupted no open or lookup")
        }finally {Thread.interrupted()}
    }
    test("loader manifest interruption propagates without Context fallback") {
        val resources=loader().apply{manifestFailure=InterruptedException("loader cancellation")};val context=host(moduleContext())
        verify(failure {BranchAuthorCatalog.load(context,resources)} is InterruptedException,"loader interruption exception")
        verify(context.queries==0,"loader interruption no context fallback")
    }
    test("manifest read cancellation closes and propagates") {
        val interrupted=Tracked(document("interrupt").inputStream(),"manifest interrupt",true)
        val resources=MemoryLoader().apply {factories[MANIFEST]={interrupted}}
        try {
            verify(failure {BranchAuthorCatalog.load(hiddenHost(),resources)} is InterruptedException,"manifest cancellation exception")
            verify(interrupted.closed && allClosed(resources),"manifest cancellation closes all")
        }finally {Thread.interrupted()}
    }
    test("image read cancellation closes and propagates rather than placeholder") {
        val interrupted=Tracked(bytes("IMAGE_INTERRUPT").inputStream(),"image interrupt",true)
        val resources=loader().apply {data.remove("assets/branch_authors/member-0.webp");factories["assets/branch_authors/member-0.webp"]={interrupted}}
        try {
            verify(failure {BranchAuthorCatalog.load(hiddenHost(),resources)} is InterruptedException,"image cancellation exception")
            verify(interrupted.closed && allClosed(resources),"image cancellation closes all")
        }finally {Thread.interrupted()}
    }
    test("manifest read IO exception closes and avoids Context mixing") {
        var closed=false
        val broken=object:InputStream(){override fun read():Int=throw IOException("read fixture");override fun read(b:ByteArray,o:Int,l:Int):Int=throw IOException("read fixture");override fun close(){closed=true}}
        val resources=MemoryLoader().apply{factories[MANIFEST]={broken}};val context=host(moduleContext())
        verify(failure {BranchAuthorCatalog.load(context,resources)} is IOException,"read exception propagates")
        verify(closed && allClosed(resources) && context.queries==0,"read exception closes without fallback")
    }
    test("module AssetManager streams close after real JSON parse") {
        val module=moduleContext();val catalog=Tracked(document("tracked context").inputStream(),"context manifest")
        val image=Tracked(bytes("TRACKED_CONTEXT_IMAGE").inputStream(),"context avatar")
        module.assets.factories[MODULE_MANIFEST]={catalog};module.assets.factories["branch_authors/member-0.webp"]={image}
        val result=BranchAuthorCatalog.load(host(module),null)
        verify(result.single().nickname=="tracked context" && catalog.closed && image.closed,"module streams close")
        verify(result.single().bitmap?.bytesSha256==sha(bytes("TRACKED_CONTEXT_IMAGE")),"module real corresponding bytes")
    }
    println("PASS complete production resource loading: $cases cases, $assertions assertions; real APK/directory URLClassLoader and org.json runtime")
}
'''


def digest(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def discover_json(explicit: Path | None) -> Path:
    configured = os.environ.get('ANDROID_JSON_JAR') or os.environ.get('JSON_JAR')
    if explicit or configured:
        candidates = [explicit or Path(configured)]
    else:
        candidates = []
        for parent in [ROOT, *ROOT.parents]:
            candidates += sorted((parent / 'deps').glob('android-json-*.jar'))
            candidates += sorted(parent.glob('*/deps/android-json-*.jar'))
    for path in candidates:
        if not path.is_file():
            continue
        with zipfile.ZipFile(path) as archive:
            # Android libcore's package-private JSON conversion helper distinguishes
            # this implementation from the independently evolved desktop org.json.
            required = {'org/json/JSONObject.class', 'org/json/JSONTokener.class', 'org/json/JSON.class'}
            if required.issubset(archive.namelist()):
                return path.resolve()
    raise FileNotFoundError('Existing Android JSON port jar required: ANDROID_JSON_JAR, JSON_JAR or --json-jar; no downloads performed')


def discover_apk(explicit: Path | None) -> Path:
    if explicit or os.environ.get('BRANCH_AUTHORS_APK'):
        candidates = [explicit or Path(os.environ['BRANCH_AUTHORS_APK'])]
    else:
        candidates = [p for parent in [ROOT, *ROOT.parents] for p in parent.glob('*/dist/v*/Hchat-release-signed.apk')]
    expected = {f'assets/branch_authors/{p.name}': p.read_bytes() for p in ASSETS.iterdir() if p.is_file()}
    for path in candidates:
        if not path.is_file():
            continue
        with zipfile.ZipFile(path) as archive:
            if all(name in archive.namelist() and archive.read(name) == data for name, data in expected.items()):
                return path.resolve()
    raise FileNotFoundError('Existing signed APK containing exact reviewed author assets required: --apk or BRANCH_AUTHORS_APK')


def execute(run: Path, java: Path, jars: list[Path], classpath: str, apk: Path,
            directory: Path, source_bytes: bytes) -> dict:
    run.mkdir(parents=True)
    inputs = []
    for name, text in {**BOUNDARIES, 'ResourceLoadingHarness.kt': HARNESS}.items():
        path = run / name
        path.write_text(text, encoding='utf-8')
        inputs.append(path)
    source = run / SOURCE.name
    source.write_bytes(source_bytes)
    inputs.append(source)
    classes = run / 'classes'
    classes.mkdir()
    options = ['-jvm-target', '17', '-no-stdlib', '-no-reflect', '-nowarn', '-classpath', classpath,
               '-d', str(classes), *map(str, inputs)]
    argfile = run / 'compiler.args'
    argfile.write_text('\n'.join(sdk.arg_quote(value) for value in options), encoding='utf-8')
    command = [str(java), '-Xmx384m', '-cp', os.pathsep.join(map(str, jars)),
               'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '@' + str(argfile)]
    compiled = tools.run_logged(command, run / 'compiler.log', 90)
    runtime_command = [str(java), '-Xmx384m', '-cp', os.pathsep.join((str(classes), classpath, str(apk))),
                       't.mma.ui.miuix.ResourceLoadingHarnessKt', str(apk), str(directory)]
    executed = tools.run_logged(runtime_command, run / 'runtime.log', 90) if compiled == 0 else None
    log = (run / 'runtime.log').read_text(encoding='utf-8', errors='replace') if (run / 'runtime.log').is_file() else ''
    found = re.search(r'PASS complete production resource loading: (\d+) cases, (\d+) assertions', log)
    return {'compile_exit_code': compiled, 'runtime_exit_code': executed, 'run_dir': str(run),
            'compiled_catalog_sha256': digest(source), 'cases': int(found[1]) if found else None,
            'assertions': int(found[2]) if found else None,
            'passed_cases': re.findall(r'^PASS CASE: (.+)$', log, re.MULTILINE),
            'compile_command': command, 'runtime_command': runtime_command,
            'compiler_log_sha256': digest(run / 'compiler.log'),
            'runtime_log_sha256': digest(run / 'runtime.log') if (run / 'runtime.log').is_file() else None}


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--toolchain', type=Path)
    parser.add_argument('--apk', type=Path)
    parser.add_argument('--json-jar', type=Path)
    parser.add_argument('--report-dir', type=Path, default=ROOT.parent / 'branch-author-resource-loading')
    args = parser.parse_args()
    report = args.report_dir.resolve()
    if report == ROOT or ROOT in report.parents:
        parser.error('--report-dir must remain outside the repository')
    report.mkdir(parents=True, exist_ok=True)
    before = {SOURCE.relative_to(ROOT).as_posix(): digest(SOURCE)}
    before.update({p.relative_to(ROOT).as_posix(): digest(p) for p in ASSETS.iterdir() if p.is_file()})
    json_jar = discover_json(args.json_jar)
    apk = discover_apk(args.apk)
    toolchains = tools.existing_toolchains(args.toolchain)
    java, _ = tools.discover_jdk(toolchains)
    jars, _, version, stdlib, annotations = tools.discover_compiler(toolchains)
    classpath = os.pathsep.join(map(str, (stdlib, annotations, json_jar)))
    run = Path(tempfile.mkdtemp(prefix='run-', dir=report))
    directory = run / 'directory-fixture'
    for path in ASSETS.iterdir():
        if path.is_file():
            target = directory / 'assets/branch_authors' / path.name
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(path.read_bytes())
    original = SOURCE.read_bytes()
    baseline = execute(run / 'baseline', java, jars, classpath, apk, directory, original)
    code = baseline['compile_exit_code'] or baseline['runtime_exit_code'] or 0
    control = None
    if code == 0:
        old = 'if (moduleLoader != null) {'
        text = original.decode('utf-8')
        if text.count(old) != 1:
            raise ValueError('Negative-control boundary changed')
        mutated = text.replace(old, 'if (moduleLoader != null && false) {', 1).encode('utf-8')
        control = execute(run / 'negative-control', java, jars, classpath, apk, directory, mutated)
        log = (run / 'negative-control/runtime.log').read_text(encoding='utf-8', errors='replace')
        expected = (control['compile_exit_code'] == 0 and control['runtime_exit_code'] not in (None, 0)
                    and 'hidden-package loader must succeed without PackageManager' in log
                    and 'PackageManager hidden package: t.mma' in log)
        control.update({'name': 'remove-module-loader-priority', 'expected_assertion_failed': expected,
                        'mutation': {'old': old, 'new': 'if (moduleLoader != null && false) {'}})
        if not expected:
            code = 1
    after = {name: digest(ROOT / name) for name in before}
    unchanged = before == after and baseline['compiled_catalog_sha256'] == before[SOURCE.relative_to(ROOT).as_posix()]
    if not unchanged:
        code = 2
    result = {'exit_code': code, 'status': 'passed' if code == 0 else 'failed',
              'run_dir': str(run), 'kotlin_version': version,
              'full_catalog_compiled_unchanged': baseline['compile_exit_code'] == 0 and unchanged,
              'source_sha256_before': before, 'source_sha256_after': after, 'production_unchanged': unchanged,
              'baseline': baseline, 'negative_control': control,
              'actual_apk': str(apk), 'actual_apk_sha256': digest(apk),
              'real_org_json_jar': str(json_jar), 'real_org_json_jar_sha256': digest(json_jar),
              'real_local_url_classloader': True, 'real_apk_zip_entries': True,
              'real_org_json_runtime': True, 'android_libcore_json_port_runtime': True,
              'android_libcore_json_port': 'com.vaadin.external.google:android-json (Android JSON JVM port)',
              'current_device_android_libcore_tested': False,
              'boundary_fixtures': list(BOUNDARIES), 'bitmap_boundary_records_input_sha256': True,
              'android_webp_decode_tested': False, 'device_tested': False,
              'package_visibility_device_tested': False, 'gradle_invoked': False, 'network_downloads': False}
    (report / 'result.json').write_text(json.dumps(result, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print(json.dumps({'exit_code': code, 'cases': baseline['cases'], 'assertions': baseline['assertions'],
                      'production_unchanged': unchanged, 'negative_control_expected_failure': control and control['expected_assertion_failed'],
                      'report': str(report / 'result.json')}, ensure_ascii=False, indent=2), flush=True)
    return code


if __name__ == '__main__':
    raise SystemExit(main())
