"""Execute the production DatabaseApi with real KavaReflector/KavaRef, no Gradle.

Host version, storage and native method results are fixtures. The database API,
reflection implementation and HLog are compiled unchanged from production.
"""
from __future__ import annotations
import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
from test_quote_ai_sdk import compiler_tools, sdk_path
from test_wechat_image_download import dependency

ROOT = Path(__file__).resolve().parents[1]
BASE = ROOT / "app/src/main/java/t/mma"
SOURCES = [BASE / p for p in (
    "hooks/api/runtime/WeChatDatabaseApi.java", "utils/KavaReflector.kt", "utils/HLog.java",
)] + sorted((BASE / "compat/kavaref").rglob("*.kt"))
STUBS = {
"TextUtils.java": '''package android.text;
public class TextUtils {public static boolean isEmpty(CharSequence s){return s==null||s.length()==0;}}
''',
"DexFinder.java": '''package t.mma.dexkit;
import java.lang.reflect.Method;
public class DexFinder {public Method coreStorageGetter;public Class<?> sqliteDbWrapperClass,localMessageClass,mmKernelClass;}
''',
"WeChatMessage.java": '''package t.mma.hooks.api.model;
public class WeChatMessage {public final long msgId;public final String talker;
 public WeChatMessage(long id,String t){msgId=id;talker=t;}}
''',
"WeChatApis.java": '''package t.mma.hooks.api.core;
import t.mma.hooks.api.model.WeChatMessage;
import t.mma.hooks.api.message.WeChatMessageStoreApi;
import t.mma.hooks.api.runtime.WeChatVersionApi;
public class WeChatApis {
 public static WeChatVersionApi version=new WeChatVersionApi();public static WeChatMessageStoreApi store=new WeChatMessageStoreApi();
 public static WeChatVersionApi version(){return version;}public static WeChatMessageStoreApi messageStore(){return store;}
}
''',
"WeChatVersionApi.java": '''package t.mma.hooks.api.runtime;
public class WeChatVersionApi {public String name="8.0.80";public long code=3220;
 public String versionName(){return name;}public long versionCode(){return code;}}
''',
"WeChatMessageStoreApi.java": '''package t.mma.hooks.api.message;
import t.mma.hooks.api.model.WeChatMessage;
public class WeChatMessageStoreApi {public WeChatMessage value;public int reads;public boolean fail;
 public WeChatMessage getMessageById(long id){reads++;if(fail)throw new IllegalStateException("store failure");return value;}}
''',
"RuntimeLogStore.java": '''package t.mma.utils;
import java.util.*;
public class RuntimeLogStore {public static final List<String> messages=new ArrayList<>();
 public static void initialize(android.content.Context c){}
 public static void append(String level,String message,Throwable e){messages.add(level+":"+message);}}
''',
"XposedBridge.java": '''package de.robv.android.xposed;
import java.util.*;
public class XposedBridge {public static final List<Throwable> errors=new ArrayList<>();
 public static void log(String s){}public static void log(Throwable e){errors.add(e);}}
''',
"f9.java": '''package com.tencent.mm.storage;
class IdentityFields {private long field_msgId;private String field_talker;
 IdentityFields(long id,String talker){field_msgId=id;field_talker=talker;}}
public class f9 extends IdentityFields {public f9(long id,String talker){super(id,talker);}}
''',
"k0.java": '''package yx0;
import com.tencent.mm.storage.f9;
public interface k0 {
 class State {public static f9 value;public static int calls;public static boolean fail;public static long id;public static String talker;}
 static f9 k2(String talker,long id){State.calls++;State.id=id;State.talker=talker;
  if(State.fail)throw new IllegalStateException("native failure");return State.value;}
}
''',
"NativeOwnerTest.java": '''import java.lang.reflect.*;
import com.tencent.mm.storage.f9;
import t.mma.dexkit.DexFinder;
import t.mma.hooks.api.core.WeChatApis;
import t.mma.hooks.api.model.WeChatMessage;
import t.mma.hooks.api.runtime.WeChatDatabaseApi;
import t.mma.utils.RuntimeLogStore;
import de.robv.android.xposed.XposedBridge;
public class NativeOwnerTest {
 static int assertions;
 static void eq(boolean b,String message){assertions++;if(!b)throw new AssertionError(message);}
 static DexFinder finder(){DexFinder f=new DexFinder();f.localMessageClass=f9.class;f.mmKernelClass=NativeOwnerTest.class;return f;}
 static WeChatDatabaseApi fresh(){return new WeChatDatabaseApi(finder(),s->{});}
 static void reset(){WeChatApis.version=new t.mma.hooks.api.runtime.WeChatVersionApi();WeChatApis.store=new t.mma.hooks.api.message.WeChatMessageStoreApi();
  yx0.k0.State.calls=0;yx0.k0.State.fail=false;yx0.k0.State.value=null;RuntimeLogStore.messages.clear();XposedBridge.errors.clear();}
 static void set(Object o,String name,Object v)throws Exception{Field f=o.getClass().getDeclaredField(name);f.setAccessible(true);f.set(o,v);}
 public static class LegacyStorage {public int calls;public f9 row=new f9(89,"legacy");public f9 lookup(long id){calls++;return row;}}
 public static class LegacyCore {public final LegacyStorage child=new LegacyStorage();}
 public static void dummy(){}
 public static void main(String[] args)throws Exception {
  reset();WeChatDatabaseApi db=fresh();f9 own=new f9(42,"alice");yx0.k0.State.value=own;
  eq(db.nativeMessageById("alice",42)==own,"exact native instance retained");
  eq(yx0.k0.State.calls==1&&yx0.k0.State.id==42&&"alice".equals(yx0.k0.State.talker),"exact talker/id forwarded");
  eq(WeChatApis.store.reads==0,"known owner avoids SQL and CoreStorage setup");
  eq(RuntimeLogStore.messages.isEmpty(),"success has no error");
  yx0.k0.State.value=new f9(43,"alice");eq(db.nativeMessageById("alice",42)==null,"foreign ID rejected");
  yx0.k0.State.value=new f9(42,"bob");eq(db.nativeMessageById("alice",42)==null,"foreign talker rejected");
  eq(XposedBridge.errors.size()==1,"identity failure rate limited per API stage");
  yx0.k0.State.value=own;eq(db.nativeMessageById("alice",42)==own,"failure does not poison native method cache");
  yx0.k0.State.value=null;eq(db.nativeMessageById("alice",42)==null,"missing native row returns null");
  int before=yx0.k0.State.calls;eq(db.nativeMessageById("",42)==null,"empty talker rejected");
  eq(db.nativeMessageById(null,42)==null,"null talker rejected");eq(db.nativeMessageById("alice",0)==null,"zero ID rejected");
  eq(db.nativeMessageById("alice",-1)==null,"negative ID rejected");eq(yx0.k0.State.calls==before,"invalid input never enters native API");
  reset();db=fresh();own=new f9(42,"alice");yx0.k0.State.value=own;WeChatApis.store.value=new WeChatMessage(42,"alice");
  eq(db.nativeMessageById(42)==own,"single ID adapts real stored owner");eq(WeChatApis.store.reads==1,"single ID reads owner once");
  WeChatApis.store.value=new WeChatMessage(99,"alice");before=yx0.k0.State.calls;
  eq(db.nativeMessageById(42)==null,"stored foreign ID rejected");eq(yx0.k0.State.calls==before,"foreign stored owner cannot enter native getter");
  WeChatApis.store.value=new WeChatMessage(42,"");eq(db.nativeMessageById(42)==null,"stored empty owner rejected");
  WeChatApis.store.value=null;eq(db.nativeMessageById(42)==null,"missing owner rejected");
  WeChatApis.store.fail=true;eq(db.nativeMessageById(42)==null,"store exception contained");
  eq(XposedBridge.errors.size()==1,"store failures rate limited");
  reset();db=fresh();yx0.k0.State.fail=true;eq(db.nativeMessageById("alice",42)==null,"native exception contained");
  eq(XposedBridge.errors.size()==1&&XposedBridge.errors.get(0).getCause()!=null,"real native Throwable retained in HLog");
  eq(!RuntimeLogStore.messages.get(0).contains("alice"),"diagnostics omit conversation identity");
  reset();DexFinder fallback=finder();fallback.localMessageClass=null;db=new WeChatDatabaseApi(fallback,s->{});yx0.k0.State.value=own;
  eq(db.nativeMessageById("alice",42)==own,"known host loader works without local insertion capability");
  fallback.mmKernelClass=null;db=new WeChatDatabaseApi(fallback,s->{});
  eq(db.nativeMessageById("alice",42)==null,"missing host loader returns null");eq(XposedBridge.errors.size()==1,"missing reflection capability logged");
  for(String version:new String[]{"8.0.78","8.0.80","8.0.81"}){
   reset();WeChatApis.version.name=version;WeChatApis.version.code=version.equals("8.0.80")?3180:3220;
   db=fresh();LegacyCore core=new LegacyCore();set(db,"coreStorage",core);set(db,"dbWrapper",core);set(db,"queryMethod",NativeOwnerTest.class.getMethod("dummy"));
   eq(db.nativeMessageById("ignored",89)==core.child.row,"legacy lookup preserved "+version);
   eq(core.child.calls==1,"legacy field scan invoked "+version);eq(yx0.k0.State.calls==0,"wrong version/build never invokes 8080 "+version);
   eq(WeChatApis.store.reads==0,"legacy lookup does not read new store "+version);
  }
  reset();WeChatApis.version=null;db=fresh();LegacyCore core=new LegacyCore();set(db,"coreStorage",core);set(db,"dbWrapper",core);set(db,"queryMethod",NativeOwnerTest.class.getMethod("dummy"));
  eq(db.nativeMessageById(89)==core.child.row,"unknown version legacy behavior retained");
  System.out.println("PASS production DatabaseApi + KavaReflector/KavaRef: "+assertions+" assertions");
 }
}
''',
}

def main() -> None:
    java, lib, std = compiler_tools()
    android = sdk_path()
    before = {str(p): hashlib.sha256(p.read_bytes()).hexdigest() for p in SOURCES}
    with tempfile.TemporaryDirectory(prefix="native-owner-", dir=os.environ.get("HCHAT_TEST_TMP", str(ROOT.parent))) as td:
        temp = Path(td)
        deps = [std, android, dependency("kavaref-core", "1.1.0", temp, lib),
                dependency("kavaref-extension", "1.1.0", temp, lib), dependency("kotlin-reflect", "2.4.0", temp, lib)]
        fixtures = []
        for name, text in STUBS.items():
            path = temp / name
            path.write_text(text, encoding="utf-8")
            fixtures.append(path)
        output = temp / "classes"
        output.mkdir()
        def argfile(name, values):
            p = temp / name
            p.write_text("\n".join('"' + str(v).replace('\\', '/') + '"' for v in values), encoding="utf-8")
            return "@" + str(p)
        args = ["-jvm-target", "17", "-no-stdlib", "-no-reflect", "-nowarn", "-classpath",
                os.pathsep.join(map(str, deps)), "-d", output, *SOURCES, *fixtures]
        subprocess.run([java, "-Xmx512m", "-cp", str(lib / "*"), "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", argfile("compile.args", args)], check=True, timeout=90)
        javac = Path(java).with_name("javac.exe" if os.name == "nt" else "javac")
        if not javac.is_file(): javac = shutil.which("javac") or str(javac)
        args = ["-encoding", "UTF-8", "-proc:none", "--release", "17", "-classpath",
                os.pathsep.join(map(str, [output, *deps])), "-d", output, *[p for p in SOURCES + fixtures if p.suffix == ".java"]]
        subprocess.run([str(javac), argfile("javac.args", args)], check=True, timeout=90)
        subprocess.run([java, "-cp", os.pathsep.join(map(str, [output, *deps])), "NativeOwnerTest"], check=True, timeout=30)
    assert before == {str(p): hashlib.sha256(p.read_bytes()).hexdigest() for p in SOURCES}, "Production changed during regression"

if __name__ == "__main__":
    main()
