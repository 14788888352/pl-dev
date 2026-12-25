"""Compile the whole production voice API and exercise actual/display separation.

Only Android, codecs, reflection plumbing and the host/network boundary are doubles.
No source-method rewrites, Gradle, APK, JNI, network, or device. The legacy input-menu
Sender extraction is also compiled unchanged to protect its existing fixture ABI.
"""
from pathlib import Path
import argparse
import hashlib
import os
import shutil
import subprocess
import tempfile
import textwrap


ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / 'app/src/main/java/t/mma/hooks/api/media/WeChatVoiceApi.java'
DISPATCHER = ROOT / 'app/src/main/java/t/mma/hooks/api/net/WeChatNetworkDispatcher.java'


def java_tools():
    binary = 'java.exe' if os.name == 'nt' else 'java'
    compiler = 'javac.exe' if os.name == 'nt' else 'javac'
    candidates = []
    if os.environ.get('JAVA_HOME'):
        candidates.append(Path(os.environ['JAVA_HOME']) / 'bin' / binary)
    if shutil.which('java'):
        candidates.append(Path(shutil.which('java')))
    for ancestor in (ROOT, *ROOT.parents):
        candidates.extend(sorted((ancestor / '.toolchain').glob('**/bin/' + binary)))
    for java in candidates:
        if java.is_file() and java.with_name(compiler).is_file():
            return str(java), str(java.with_name(compiler))
    raise RuntimeError('Set JAVA_HOME to a local JDK containing java and javac')


def section(text, start, end):
    first = text.index(start)
    return text[first:text.index(end, first)]


STUBS = {
    'android/content/Context.java': 'package android.content; public class Context {}',
    'android/content/ContentValues.java': '''
        package android.content;
        public class ContentValues extends java.util.HashMap<String,Object> {}
    ''',
    'android/text/TextUtils.java': '''
        package android.text;
        public class TextUtils {
            public static boolean isEmpty(CharSequence value) { return value == null || value.length() == 0; }
        }
    ''',
    'android/media/MediaMetadataRetriever.java': '''
        package android.media;
        public class MediaMetadataRetriever {
            public static final int METADATA_KEY_DURATION = 9;
            public void setDataSource(String path) {}
            public String extractMetadata(int key) { return "1000"; }
            public void release() {}
        }
    ''',
    'android/os/Looper.java': '''
        package android.os;
        public class Looper {
            private static final Looper MAIN = new Looper();
            private static final Thread OWNER = Thread.currentThread();
            public static Looper getMainLooper() { return MAIN; }
            public static Looper myLooper() { return Thread.currentThread() == OWNER ? MAIN : null; }
        }
    ''',
    'android/os/Handler.java': '''
        package android.os;
        import java.util.concurrent.*;
        public class Handler {
            private static final class Entry {
                final Handler owner; final Runnable runnable;
                Entry(Handler owner, Runnable runnable) { this.owner=owner; this.runnable=runnable; }
            }
            private static final BlockingQueue<Entry> queue = new LinkedBlockingQueue<>();
            public static volatile boolean reject;
            public static int posts;
            public Handler(Looper looper) {}
            public boolean post(Runnable runnable) {
                posts++;
                if (reject) return false;
                queue.add(new Entry(this, runnable)); return true;
            }
            public void removeCallbacks(Runnable runnable) {
                queue.removeIf(entry -> entry.owner == this && entry.runnable == runnable);
            }
            public void removeCallbacksAndMessages(Object token) { queue.removeIf(entry -> entry.owner == this); }
            public static Runnable awaitQueued() throws Exception {
                Entry entry=queue.poll(3, TimeUnit.SECONDS);
                if(entry == null) throw new AssertionError("main task was not queued");
                return entry.runnable;
            }
            public static boolean isEmpty() { return queue.isEmpty(); }
            public static void reset() { queue.clear(); reject=false; posts=0; }
        }
    ''',
    't/mma/dexkit/DexFinder.java': '''
        package t.mma.dexkit;
        import java.lang.reflect.*;
        public class DexFinder {
            public Class<?> voiceUploadClass;
            public Constructor<?> voiceUploadCtor, voiceUploadCdnCtor;
            public Method voiceStartRecordMethod, voiceFullPathMethod, voiceFinishRecordMethod;
            public Method voiceMessagePathMethod, voiceInfoQueryMethod, voicePlaybackStartMethod;
            public Method voicePlaybackStopMethod, voicePlaybackPauseMethod, voicePlaybackResumeMethod;
        }
    ''',
    't/mma/utils/HLog.java': '''
        package t.mma.utils;
        public class HLog { public static void e(String message, Throwable error) {} }
    ''',
    't/mma/utils/KavaReflector.java': '''
        package t.mma.utils;
        import java.lang.reflect.*;
        public class KavaReflector {
            public static <T extends AccessibleObject> T accessible(T value) {
                if(value != null) value.setAccessible(true); return value;
            }
            public static boolean isStatic(Member value) { return value != null && Modifier.isStatic(value.getModifiers()); }
            public static Method[] declaredMethods(Class<?> type) { return type.getDeclaredMethods(); }
            public static Field[] declaredFields(Class<?> type) { return type.getDeclaredFields(); }
            public static Class<?> loadClass(String name, ClassLoader loader) throws Exception { return Class.forName(name,false,loader); }
            public static Method findMethod(Class<?> type, String name, Class<?>... params) {
                try { return accessible(type.getDeclaredMethod(name, params)); } catch(Exception error) { return null; }
            }
            public static Constructor<?> findConstructor(Class<?> type, Class<?>... params) {
                try { return accessible(type.getDeclaredConstructor(params)); } catch(Exception error) { return null; }
            }
            public static Field findDeclaredField(Class<?> type, String name) {
                try { return accessible(type.getDeclaredField(name)); } catch(Exception error) { return null; }
            }
            public static Object readField(Field field, Object target) {
                try { return accessible(field).get(target); } catch(Exception error) { return null; }
            }
            public static void writeField(Field field, Object target, Object value) {
                try { accessible(field).set(target,value); } catch(Exception error) { throw new AssertionError(error); }
            }
            public static Object invokeOrThrow(Method method, Object target, Object... args) throws Throwable {
                try { return accessible(method).invoke(target,args); }
                catch(InvocationTargetException error) { throw error.getCause(); }
            }
            public static Object invoke(Method method, Object target, Object... args) throws Exception {
                try { return invokeOrThrow(method,target,args); }
                catch(Exception error) { throw error; }
                catch(Error error) { throw error; }
                catch(Throwable error) { throw new Exception(error); }
            }
            public static Object newInstance(Constructor<?> constructor, Object... args) {
                try { return accessible(constructor).newInstance(args); } catch(Throwable error) { return null; }
            }
        }
    ''',
    't/mma/hooks/api/media/WeChatInternalServices.java': '''
        package t.mma.hooks.api.media;
        public class WeChatInternalServices {
            public static Object getService(t.mma.dexkit.DexFinder finder, Class<?> owner) { return null; }
        }
    ''',
    't/mma/hooks/api/net/WeChatNetworkApi.java': '''
        package t.mma.hooks.api.net;
        public class WeChatNetworkApi {
            public int calls, sends;
            public Object request;
            public boolean success=true, throwsSend;
            public Runnable beforeSend=()->{};
            public boolean sendRequest(Object request, WeChatNetworkDispatcher.SendGuard guard) {
                calls++; beforeSend.run();
                if(!WeChatNetworkDispatcher.isSendAllowed(guard)) return false;
                if(throwsSend) throw new IllegalStateException("network boundary failure");
                if(!success) return false;
                this.request=request; sends++; return true;
            }
        }
    ''',
    't/mma/hooks/api/core/WeChatApis.java': '''
        package t.mma.hooks.api.core;
        import t.mma.hooks.api.net.WeChatNetworkApi;
        public class WeChatApis {
            public static WeChatNetworkApi net;
            public static Runnable beforeNetwork=()->{};
            public static WeChatNetworkApi network() { beforeNetwork.run(); return net; }
            public static WeChatApis version() { return null; }
            public WeChatApis current() { return this; }
            public String displayVersion() { return "8.0.80/3220"; }
        }
    ''',
    't/mma/hooks/items/fakevoiceduration/FakeVoiceDurationFeature.java': '''
        package t.mma.hooks.items.fakevoiceduration;
        import android.content.Context;
        public class FakeVoiceDurationFeature {
            public static boolean enabled;
            public static int duration=42000, reads;
            public static boolean isEnabled(Context context) { reads++; return enabled; }
            public static int durationMillis(Context context) { reads++; return duration; }
            public static void reset() { enabled=false; duration=42000; reads=0; }
        }
    ''',
    'me/yun/silk/SilkCodec.java': '''
        package me.yun.silk;
        public class SilkCodec {
            public static int fileType=1;
            public static long duration=75000;
            public int getFileType(String path) { return fileType; }
            public long getDuration(String path) { return duration; }
        }
    ''',
    'me/yun/silk/AacCodec.java': '''
        package me.yun.silk;
        import java.io.*;
        import java.nio.file.*;
        public class AacCodec {
            public static int calls, result;
            public static File target;
            public static byte[] output;
            public static Runnable duringConvert=()->{};
            public static int autoToSilkCompat(String from, String to, SilkCodec codec, int rate) {
                calls++; target=new File(to);
                try { Files.write(target.toPath(), output != null ? output : Files.readAllBytes(Path.of(from))); }
                catch(IOException error) { throw new AssertionError(error); }
                duringConvert.run(); return result;
            }
            public static int mp4ToSilk(String from, String to, SilkCodec codec, int rate) {
                return autoToSilkCompat(from,to,codec,rate);
            }
            public static void reset() { calls=0; result=0; target=null; output=null; duringConvert=()->{}; }
        }
    ''',
}


TEST = r'''
import android.content.Context;
import android.os.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import t.mma.dexkit.DexFinder;
import t.mma.hooks.api.core.WeChatApis;
import t.mma.hooks.api.media.WeChatVoiceApi;
import t.mma.hooks.api.net.*;
import t.mma.hooks.items.fakevoiceduration.FakeVoiceDurationFeature;
import me.yun.silk.*;

public final class VoiceDisplayDurationTest {
    static int cases;
    static void check(boolean value, String message) { if(!value) throw new AssertionError(message); }
    static void onMain() { check(Looper.myLooper() == Looper.getMainLooper(), "host send must run on main"); }
    public static final class Host {
        static Path root;
        static int starts, finishes, normal, cdn, duration, scene;
        static boolean finishOk, throwsFinish, emptyStart, emptyPath, copyFails, rejectUpload;
        static String talker, prefix, name;
        static File target;
        static Runnable afterPath, afterFinish, afterUpload;
        static void reset(Path directory) throws Exception {
            root=directory; Files.createDirectories(root);
            starts=finishes=normal=cdn=duration=scene=0; finishOk=true;
            throwsFinish=emptyStart=emptyPath=copyFails=rejectUpload=false;
            talker=prefix=name=null; target=null;
            afterPath=afterFinish=afterUpload=()->{};
        }
        public static String start(String to, String kind) {
            onMain(); starts++; talker=to; prefix=kind; name="voice-"+starts;
            return emptyStart ? "" : name;
        }
        public static String path(String fileName, boolean create) throws Exception {
            onMain(); check(name.equals(fileName), "same record path");
            target=root.resolve(fileName).toFile();
            if(copyFails) Files.createDirectories(target.toPath());
            afterPath.run(); return emptyPath ? "" : target.getPath();
        }
        public static boolean finish(String fileName, int millis, int value) {
            onMain(); check(name.equals(fileName), "same record finish");
            finishes++; duration=millis; scene=value;
            if(throwsFinish) throw new IllegalStateException("finish failure");
            afterFinish.run(); return finishOk;
        }
        public static boolean finish4(String fileName, int millis, int scene, Object source) {
            check(source == null,"four-arg source"); return finish(fileName,millis,scene);
        }
        public static boolean finish5(String fileName, int millis, int scene, Object source, Object extra) {
            check(source == null && extra == null,"five-arg source"); return finish(fileName,millis,scene);
        }
    }
    public static final class Upload {
        final String name;
        final boolean cdn;
        public Upload(String name, int scene) {
            onMain(); Host.normal++; check(scene == 0,"normal upload scene");
            if(Host.rejectUpload) throw new IllegalStateException("normal ctor rejected");
            this.name=name; cdn=false; Host.afterUpload.run();
        }
        public Upload(String name, boolean useCdn) {
            onMain(); Host.cdn++; check(useCdn,"cdn enabled");
            if(Host.rejectUpload) throw new IllegalStateException("cdn ctor rejected");
            this.name=name; cdn=true; Host.afterUpload.run();
        }
    }
    static final class Case implements AutoCloseable {
        final WeChatVoiceApi api;
        final DexFinder finder;
        final WeChatNetworkApi network;
        final File source;
        final byte[] bytes;
        Case(Path root, int size) throws Exception {
            cases++; Handler.reset(); AacCodec.reset(); FakeVoiceDurationFeature.reset();
            SilkCodec.fileType=1; SilkCodec.duration=75000;
            Host.reset(root.resolve("case-"+cases));
            bytes=new byte[size]; for(int i=0;i<size;i++) bytes[i]=(byte)(i*31+7);
            source=Host.root.resolve("source.bin").toFile(); Files.write(source.toPath(),bytes);
            finder=new DexFinder();
            finder.voiceStartRecordMethod=Host.class.getMethod("start",String.class,String.class);
            finder.voiceFullPathMethod=Host.class.getMethod("path",String.class,boolean.class);
            finder.voiceFinishRecordMethod=Host.class.getMethod("finish",String.class,int.class,int.class);
            finder.voiceUploadClass=Upload.class;
            finder.voiceUploadCtor=Upload.class.getConstructor(String.class,int.class);
            finder.voiceUploadCdnCtor=Upload.class.getConstructor(String.class,boolean.class);
            network=new WeChatNetworkApi(); WeChatApis.net=network; WeChatApis.beforeNetwork=()->{};
            api=new WeChatVoiceApi(new Context(),finder,message->{});
        }
        boolean send(int actual, int shown) { return api.sendPickedVoice("alice",source,"SILK",actual,shown,()->true); }
        void sent(int shown, boolean cdn, byte[] contents) throws Exception {
            check(Host.starts==1 && Host.finishes==1 && Host.duration==shown && Host.scene==0,"one finish with display duration");
            check("alice".equals(Host.talker),"talker retained");
            check(network.calls==1 && network.sends==1,"one guarded network submission");
            Upload request=(Upload)network.request;
            check(request.cdn==cdn && request.name.equals(Host.name),"actual duration/file size controls upload");
            check(Host.normal==(cdn ? 0 : 1) && Host.cdn==(cdn ? 1 : 0),"only selected upload constructor");
            check(Arrays.equals(Files.readAllBytes(Host.target.toPath()),contents),"complete prepared file copied without truncation");
            check(Arrays.equals(Files.readAllBytes(source.toPath()),bytes),"original source unchanged");
            cleaned();
        }
        void noHost() { check(Host.starts==0 && Host.finishes==0 && Host.normal==0 && Host.cdn==0 && network.calls==0,"zero native side effects"); }
        void cleaned() { check(AacCodec.target==null || !AacCodec.target.exists(),"converted source cleaned after completion"); check(source.isFile(),"caller source retained"); }
        public void close() { api.close(); check(Handler.isEmpty(),"owned main queue drained"); }
    }
    static void separated(Path root) throws Exception {
        try(Case c=new Case(root,8192)) {
            FakeVoiceDurationFeature.enabled=true;
            check(c.send(185000,3210),"long real voice, short display"); c.sent(3210,true,c.bytes);
            check(FakeVoiceDurationFeature.enabled && FakeVoiceDurationFeature.duration==42000 && FakeVoiceDurationFeature.reads==0,"explicit send never reads or mutates global fake preference");
        }
        int[][] table={{1000,60000,0},{60000,59000,0},{60001,1,1},{1000,Integer.MAX_VALUE,0},{Integer.MAX_VALUE,1357,1}};
        for(int[] row:table) try(Case c=new Case(root,127)) {
            check(c.send(row[0],row[1]),"duration boundary send"); c.sent(Math.min(60000,row[1]),row[2]==1,c.bytes);
            check(FakeVoiceDurationFeature.reads==0,"independent display bypasses global preference");
        }
        try(Case c=new Case(root,460000)) { check(c.send(1000,2345),"large complete file"); c.sent(2345,true,c.bytes); }
        for(String format:new String[]{"AMR","AMR-WB"}) try(Case c=new Case(root,55)) {
            check(c.api.sendPickedVoice("alice",c.source,format,70000,7890,()->true),"AMR keeps actual duration");
            c.sent(7890,true,c.bytes); check(AacCodec.calls==0 && "amr_".equals(Host.prefix),"header AMR bypasses conversion");
        }
        try(Case c=new Case(root,64)) {
            AacCodec.output=new byte[460001];
            check(c.api.sendPickedVoice("alice",c.source,"WAV",5000,4123,()->true),"converted voice");
            c.sent(4123,true,AacCodec.output);
            check(AacCodec.calls==1 && "silk_".equals(Host.prefix),"shared prepare converts once, prepared bytes choose CDN");
        }
        for(int count:new int[]{4,5}) try(Case c=new Case(root,64)) {
            c.finder.voiceFinishRecordMethod=count==4
                    ? Host.class.getMethod("finish4",String.class,int.class,int.class,Object.class)
                    : Host.class.getMethod("finish5",String.class,int.class,int.class,Object.class,Object.class);
            check(c.send(90000,2468),"native finish arity "+count); c.sent(2468,true,c.bytes);
        }
        System.out.println("PASS actual/display separation: real 185000ms -> CDN + display 3210ms; 60s thresholds; full-file/size/codec; finishRecord 3/4/5 args; zero global preference reads/writes");
    }
    static void guards(Path root) throws Exception {
        for(boolean throwsGuard:new boolean[]{false,true}) try(Case c=new Case(root,64)) {
            WeChatNetworkDispatcher.SendGuard guard=()->{if(throwsGuard)throw new IllegalStateException("guard");return false;};
            check(!c.api.sendPickedVoice("alice",c.source,"WAV",75000,4321,guard),"pre-prepare guard fails closed");
            c.noHost(); check(AacCodec.calls==0,"cancel before conversion");
        }
        for(String stage:new String[]{"conversion","path","finish","upload","network-get","network-admission"}) try(Case c=new Case(root,64)) {
            AtomicBoolean allowed=new AtomicBoolean(true); Runnable cancel=()->allowed.set(false);
            switch(stage) {
                case "conversion": AacCodec.duringConvert=cancel; break;
                case "path": Host.afterPath=cancel; break;
                case "finish": Host.afterFinish=cancel; break;
                case "upload": Host.afterUpload=cancel; break;
                case "network-get": WeChatApis.beforeNetwork=cancel; break;
                case "network-admission": c.network.beforeSend=cancel; break;
            }
            check(!c.api.sendPickedVoice("alice",c.source,"WAV",75000,4321,allowed::get),"guard cancellation at "+stage);
            check(c.network.sends==0,"no stale network send: "+stage); c.cleaned();
            if(stage.equals("conversion")) c.noHost();
            if(stage.equals("path")) check(Host.finishes==0,"guard before finish");
            if(stage.equals("finish")) check(Host.normal==0 && Host.cdn==0,"guard before upload construction");
            if(stage.equals("upload") || stage.equals("network-get")) check(c.network.calls==0,"guard before sendRequest");
            if(stage.equals("network-admission")) check(c.network.calls==1,"same guard forwarded to network boundary");
        }
        for(boolean close:new boolean[]{false,true}) try(Case c=new Case(root,64)) {
            AtomicBoolean allowed=new AtomicBoolean(true);
            FutureTask<Boolean> caller=new FutureTask<>(()->c.api.sendPickedVoice("alice",c.source,"WAV",75000,4321,allowed::get));
            Thread worker=new Thread(caller); worker.setDaemon(true); worker.start();
            Runnable queued=Handler.awaitQueued();
            check(!caller.isDone() && AacCodec.target.isFile(),"queued task retains converted file");
            if(close)c.api.close(); else allowed.set(false);
            queued.run(); check(!caller.get(3,TimeUnit.SECONDS),"queued guard/close cancels");
            c.noHost(); c.cleaned(); queued.run(); c.noHost();
        }
        try(Case c=new Case(root,64)) {
            FutureTask<Boolean> caller=new FutureTask<>(()->c.api.sendPickedVoice("alice",c.source,"WAV",75000,4321,()->true));
            Thread worker=new Thread(caller); worker.setDaemon(true); worker.start();
            Runnable queued=Handler.awaitQueued(); check(!caller.isDone(),"background caller waits for main");
            c.noHost(); queued.run(); check(caller.get(3,TimeUnit.SECONDS),"shared main queue executes");
            check(Handler.posts==1,"single production main task"); c.sent(4321,true,c.bytes);
        }
        try(Case c=new Case(root,64)) {
            Handler.reject=true;
            FutureTask<Boolean> caller=new FutureTask<>(()->c.api.sendPickedVoice("alice",c.source,"WAV",75000,4321,()->true));
            Thread worker=new Thread(caller); worker.setDaemon(true); worker.start();
            check(!caller.get(3,TimeUnit.SECONDS),"main queue rejects"); c.noHost(); c.cleaned();
        }
        System.out.println("PASS guarded shared main queue: pre-prepare false/throw; convert/path/finish/ctor/network cancellation; queued close/stale task; background success; rejected queue; exact temporary-file lifetime");
    }
    static void failures(Path root) throws Exception {
        for(int[] durations:new int[][]{{0,1000},{-1,1000},{1000,0},{1000,-1}}) try(Case c=new Case(root,64)) {
            check(!c.api.sendPickedVoice("alice",c.source,"WAV",durations[0],durations[1],()->true),"invalid durations");
            c.noHost(); check(AacCodec.calls==0,"invalid durations never prepare");
        }
        for(String invalid:new String[]{"talker","null-source","missing-source","unready","closed"}) try(Case c=new Case(root,64)) {
            if(invalid.equals("unready"))c.finder.voiceFinishRecordMethod=null;
            if(invalid.equals("closed"))c.api.close();
            String to=invalid.equals("talker") ? "" : "alice";
            File file=invalid.equals("null-source") ? null : invalid.equals("missing-source") ? new File(c.source.getParentFile(),"absent") : c.source;
            check(!c.api.sendPickedVoice(to,file,"WAV",1000,1000,()->true),"input validation "+invalid);
            c.noHost(); check(AacCodec.calls==0,"invalid input never prepares");
        }
        for(String failure:new String[]{"codec","codec-throw","start","path","copy","finish-false","finish-throw","upload","network-null","network-false","network-throw"}) try(Case c=new Case(root,64)) {
            switch(failure) {
                case "codec": AacCodec.result=-1; break;
                case "codec-throw": AacCodec.duringConvert=()->{throw new IllegalStateException("codec failure");}; break;
                case "start": Host.emptyStart=true; break;
                case "path": Host.emptyPath=true; break;
                case "copy": Host.copyFails=true; break;
                case "finish-false": Host.finishOk=false; break;
                case "finish-throw": Host.throwsFinish=true; break;
                case "upload": Host.rejectUpload=true; break;
                case "network-null": WeChatApis.net=null; break;
                case "network-false": c.network.success=false; break;
                case "network-throw": c.network.throwsSend=true; break;
            }
            check(!c.api.sendPickedVoice("alice",c.source,"WAV",75000,4321,()->true),"failure returned false: "+failure);
            check(c.network.sends==0,"zero submitted on failure: "+failure); c.cleaned();
            if(failure.startsWith("codec"))c.noHost();
        }
        System.out.println("PASS invalid input/duration and failure cleanup: codec false/throw, start/path/copy, finish false/throw, upload ctor, missing/rejected/throwing network");
    }
    static void legacy(Path root) throws Exception {
        for(boolean enabled:new boolean[]{false,true}) try(Case c=new Case(root,64)) {
            FakeVoiceDurationFeature.enabled=enabled;
            check(c.api.sendPickedVoice("alice",c.source,"SILK",75000,()->true),"legacy picker unchanged");
            c.sent(enabled ? 42000 : 60000,true,c.bytes);
            check(FakeVoiceDurationFeature.reads==(enabled ? 2 : 1),"legacy fake preference still honored");
        }
        for(int signature=0;signature<4;signature++) try(Case c=new Case(root,64)) {
            boolean sent;
            switch(signature) {
                case 0: sent=c.api.send("alice",c.source.getPath()); break;
                case 1: sent=c.api.send("alice",c.source.getPath(),()->true); break;
                case 2: sent=c.api.send("alice",c.source.getPath(),75000); break;
                default: sent=c.api.send("alice",c.source.getPath(),75000,()->true);
            }
            check(sent,"existing send overload "+signature); c.sent(60000,true,c.bytes);
        }
        try(Case c=new Case(root,64)) {
            FakeVoiceDurationFeature.enabled=true;
            check(c.send(75000,4321),"explicit display while global enabled"); c.sent(4321,true,c.bytes);
            check(FakeVoiceDurationFeature.reads==0,"explicit override does not even read global");
            Host.starts=Host.finishes=Host.normal=Host.cdn=0; c.network.calls=c.network.sends=0;
            check(c.api.sendPickedVoice("alice",c.source,"SILK",75000,()->true),"legacy immediately after explicit");
            c.sent(42000,true,c.bytes);
            check(FakeVoiceDurationFeature.enabled && FakeVoiceDurationFeature.duration==42000 && FakeVoiceDurationFeature.reads==2,"explicit display never leaks into legacy send");
        }
        try(Case c=new Case(root,64)) {
            WeChatVoiceApi.MassSendPayload payload=c.api.prepareMassSendPayload(c.source.getPath(),75000);
            check(payload!=null && payload.getDurationMillis()==60000 && "masssendapp".equals(Host.talker),"mass payload behavior unchanged");
            FakeVoiceDurationFeature.enabled=true;
            check(c.api.existingMassSendPayload(payload.getFileName(),75000).getDurationMillis()==42000,"existing mass payload still honors global preference");
            check(c.network.calls==0,"mass prepare never uploads");
        }
        try(Case c=new Case(root,64)) {
            fixture.Sender legacy=new fixture.Sender();
            check(legacy.sendPickedVoice("alice",c.source,"SILK",1234,()->true),"old input-menu extraction still compiles/runs");
            check(legacy.voiceCalls==1 && legacy.millis==1234 && legacy.conversions==0,"legacy fixture ABI retained");
        }
        System.out.println("PASS legacy compatibility: all four send overloads; five-argument picker; global fake setting; explicit->legacy isolation; mass payloads; unchanged existing Sender extraction ABI");
    }
    public static void main(String[] args) throws Exception {
        // Bind the fake Android main looper on this test thread before starting workers.
        Looper.getMainLooper();
        Path root=Path.of(args[0]); Files.createDirectories(root);
        separated(root); guards(root); failures(root); legacy(root);
        System.out.println("PASS "+cases+" isolated cases; whole unmodified production WeChatVoiceApi compiled/executed; no Gradle/network");
    }
}
'''


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--temp-root', type=Path,
                        help='Parent for temporary JVM fixtures (use a workspace directory when system TEMP rejects javac output)')
    options = parser.parse_args()
    if options.temp_root:
        options.temp_root.mkdir(parents=True, exist_ok=True)
    java, javac = java_tools()
    before = SOURCE.read_bytes()
    voice = before.decode('utf-8')
    dispatcher = DISPATCHER.read_text(encoding='utf-8')
    # Keep the real fail-closed SendGuard implementation, not a test-equivalent guard.
    guard = section(dispatcher, '    public interface SendGuard {', '    private volatile boolean destroyed;')
    stubs = dict(STUBS)
    stubs['t/mma/hooks/api/net/WeChatNetworkDispatcher.java'] = (
        'package t.mma.hooks.api.net; public class WeChatNetworkDispatcher {\n' + guard + '\n}'
    )
    message_path = ROOT / 'app/src/main/java/t/mma/hooks/api/message/WeChatMessageApi.java'
    message = message_path.read_text(encoding='utf-8')
    old_fixture = ROOT / 'scripts/tests/chat_input_menu/Sender.java.in'
    legacy = old_fixture.read_text(encoding='utf-8').replace('/* production */', '\n'.join([
        section(message, 'public boolean sendCardXml(', 'private boolean sendAppMsgXml('),
        section(message, 'private Object sendAppMsgXmlResult(', 'private Object parseAppMessage('),
        section(message, 'private boolean isSuccessfulAppMsgPair(', 'private Object newMsgIdTalker('),
        section(message, 'private boolean isSuccessfulPair(', 'private void dispatchLocalSend('),
        section(message, 'private boolean isAppMsgXml(', 'private String buildQuoteXml('),
        section(voice, 'public boolean sendPickedVoice(', 'public MassSendPayload prepareMassSendPayload('),
        voice[voice.index('private static final class PreparedVoice {'):voice.rindex('}')],
    ]))
    stubs['fixture/Sender.java'] = legacy
    stubs['VoiceDisplayDurationTest.java'] = TEST
    with tempfile.TemporaryDirectory(prefix='voice-display-duration-', dir=options.temp_root) as temporary:
        target = Path(temporary)
        classes = target / 'classes'
        classes.mkdir()
        files = []
        for name, content in stubs.items():
            path = target / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(textwrap.dedent(content).lstrip(), encoding='utf-8')
            files.append(str(path))
        subprocess.run([javac, '-encoding', 'UTF-8', '-d', str(classes), str(SOURCE), *files],
                       check=True, timeout=45)
        subprocess.run([java, '-cp', str(classes), 'VoiceDisplayDurationTest', str(target / 'files')],
                       check=True, timeout=30)
    assert SOURCE.read_bytes() == before, 'Voice API changed during validation; rerun required'
    print('SHA256 WeChatVoiceApi.java', hashlib.sha256(before).hexdigest())
    print('PASS production API compiled whole; real SendGuard implementation; existing Sender fixture compiled unchanged')


if __name__ == '__main__':
    main()
