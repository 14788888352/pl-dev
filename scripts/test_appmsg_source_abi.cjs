// Isolated ABI fixture for the verified 8.0.78 and 8.0.80 AppMsg source entries.
// Compiles the actual production methods with small JVM stubs; it sends no messages.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const {spawnSync} = require('node:child_process');

const root = path.resolve(__dirname, '..');
const javaHome = process.env.JAVA_HOME || path.resolve(root, '..', '.toolchain', 'jdk-21.0.13+9');
const suffix = process.platform === 'win32' ? '.exe' : '';
const java = path.join(javaHome, 'bin', `java${suffix}`);
const javac = path.join(javaHome, 'bin', `javac${suffix}`);
const apiPath = path.join(root, 'app/src/main/java/t/mma/hooks/api/message/WeChatMessageApi.java');
const api = fs.readFileSync(apiPath, 'utf8');
const methodStart = api.indexOf('    private Object[] buildSendAppMsgArgs(');
const methodEnd = api.indexOf('    private Object newMsgIdTalker(', methodStart);
const pairStart = api.indexOf('    private boolean isSuccessfulPair(');
const pairEnd = api.indexOf('    private void dispatchLocalSend(', pairStart);
if (methodStart < 0 || methodEnd < 0 || pairStart < 0 || pairEnd < 0) {
    throw new Error('Could not extract production AppMsg ABI methods');
}
const methods = api.slice(methodStart, methodEnd) + api.slice(pairStart, pairEnd);
const resultMethodStart = api.indexOf('    private Object sendAppMsgXmlResult(');
const resultMethodEnd = api.indexOf('    private Object parseAppMessage(', resultMethodStart);
const resultMethod = api.slice(resultMethodStart, resultMethodEnd);
assert.match(resultMethod, /boolean success = isSuccessfulAppMsgPair\(result, msgSource\);/);
assert.match(resultMethod, /if \(!success\) \{[\s\S]*?\} else \{[\s\S]*?dispatchLocalSend/);

const out = fs.mkdtempSync(path.join(root, '.tmp-appmsg-source-abi-'));
process.on('exit', () => fs.rmSync(out, {recursive: true, force: true}));
const sourceRoot = path.join(out, 'src');
const classRoot = path.join(out, 'classes');
function fixture(name, text) {
    const file = path.join(sourceRoot, name);
    fs.mkdirSync(path.dirname(file), {recursive: true});
    fs.writeFileSync(file, text);
    return file;
}
function run(command, args) {
    const result = spawnSync(command, args, {cwd: root, encoding: 'utf8', timeout: 60000});
    process.stdout.write(result.stdout || '');
    process.stderr.write(result.stderr || '');
    if (result.error || result.status !== 0) {
        throw result.error || new Error(`${command} failed: ${result.status}`);
    }
}

const sources = [
    fixture('android/util/Pair.java', `package android.util;
public final class Pair<F,S> {
 public final F first; public final S second;
 public Pair(F first,S second){this.first=first;this.second=second;}
}`),
    fixture('android/text/TextUtils.java', `package android.text;
public final class TextUtils { public static boolean isEmpty(CharSequence value){return value==null||value.length()==0;} }`),
    fixture('dx0/r.java', 'package dx0; public class r {}'),
    fixture('xx0/r.java', 'package xx0; public class r {}'),
    fixture('com/tencent/mm/plugin/msg/MsgIdTalker.java',
        'package com.tencent.mm.plugin.msg; public class MsgIdTalker {}'),
    fixture('com/tencent/mm/pluginsdk/model/app/k0.java', `package com.tencent.mm.pluginsdk.model.app;
public class k0 {
 public static android.util.Pair K(dx0.r a,String b,String c,String d,String e,byte[] f,String g,String h,String i,com.tencent.mm.plugin.msg.MsgIdTalker j){return null;}
 public static android.util.Pair M(dx0.r a,String b,String c,String d,String e,byte[] f,String g,String h,String i,com.tencent.mm.plugin.msg.MsgIdTalker j,boolean k,String l,String m){return null;}
 public static android.util.Pair N(xx0.r a,String b,String c,String d,String e,byte[] f,String g,String h,String i,com.tencent.mm.plugin.msg.MsgIdTalker j){return null;}
 public static android.util.Pair O(xx0.r a,String b,String c,String d,String e,byte[] f,String g,String h,String i,com.tencent.mm.plugin.msg.MsgIdTalker j,boolean k,String l,String m){return null;}
}`),
    fixture('KavaReflector.java', `import java.lang.reflect.*; import java.util.*;
class KavaReflector {
 static List<Method> declaredMethods(Class<?> type){return Arrays.asList(type.getDeclaredMethods());}
 static boolean isStatic(Method method){return Modifier.isStatic(method.getModifiers());}
}`),
    fixture('WeChatVersionApi.java', `class WeChatVersionApi {
 String name; long code;
 WeChatVersionApi(String name,long code){this.name=name;this.code=code;}
 String versionName(){return name;} long versionCode(){return code;}
}
class WeChatApis {
 static WeChatVersionApi value;
 static WeChatVersionApi version(){return value;}
}`),
    fixture('ApiTest.java', `import java.lang.reflect.*; import java.util.*; import android.util.Pair; import android.text.TextUtils;
public class ApiTest {
 String extractAppId(String xml){return "app-id";}
 String extractSource(String xml){return "source";}
 byte[] cachedThumbData(String xml){return null;}
 Object newMsgIdTalker(Class<?> type,String talker){return new com.tencent.mm.plugin.msg.MsgIdTalker();}
 ${methods}
 public static void main(String[] args) throws Exception {
  ApiTest api=new ApiTest();
  String source="<msgsource><atuserlist>alice</atuserlist></msgsource>";
  Class<?> owner=com.tencent.mm.pluginsdk.model.app.k0.class;
  Method short78=owner.getDeclaredMethod("K",dx0.r.class,String.class,String.class,String.class,String.class,byte[].class,String.class,String.class,String.class,com.tencent.mm.plugin.msg.MsgIdTalker.class);
  WeChatApis.value=new WeChatVersionApi("8.0.78",3180L);
  Method full78=api.explicitAppMsgMethod(short78,source);
  if(!full78.getName().equals("M"))throw new AssertionError("78 selected wrong entry");
  Object[] args78=api.buildSendAppMsgArgs(full78,new dx0.r(),"group","xml",source);
  if(!args78[8].equals("") || !args78[12].equals(source) || !args78[3].equals("group") || !args78[10].equals(false))throw new AssertionError("78 argument map");
  if(!api.isSuccessfulAppMsgPair(new Pair<Integer,Object>(0,null),source))throw new AssertionError("78 result behavior changed");
  if(api.explicitAppMsgMethod(short78,"")!=short78)throw new AssertionError("78 no-source path changed");

  Method short80=owner.getDeclaredMethod("N",xx0.r.class,String.class,String.class,String.class,String.class,byte[].class,String.class,String.class,String.class,com.tencent.mm.plugin.msg.MsgIdTalker.class);
  WeChatApis.value=new WeChatVersionApi("8.0.80",3220L);
  Method full80=api.explicitAppMsgMethod(short80,source);
  if(!full80.getName().equals("O"))throw new AssertionError("80 selected wrong entry");
  Object[] args80=api.buildSendAppMsgArgs(full80,new xx0.r(),"group","xml",source);
  if(!args80[8].equals("") || !args80[12].equals(source) || !args80[3].equals("group") || !args80[10].equals(false))throw new AssertionError("80 argument map");
  if(api.isSuccessfulAppMsgPair(new Pair<Integer,Object>(0,null),source))throw new AssertionError("80 accepted result without local ID");
  if(api.isSuccessfulAppMsgPair(new Pair<Integer,Object>(0,0L),source))throw new AssertionError("80 accepted zero local ID");
  if(!api.isSuccessfulAppMsgPair(new Pair<Integer,Object>(0,17L),source))throw new AssertionError("80 rejected positive local ID");
  if(api.isSuccessfulAppMsgPair(new Pair<Integer,Object>(1,17L),source))throw new AssertionError("80 accepted failed result code");
  if(!api.isSuccessfulAppMsgPair(new Pair<Integer,Object>(0,null),""))throw new AssertionError("80 no-source path changed");
  if(api.explicitAppMsgMethod(short80,"")!=short80)throw new AssertionError("80 no-source path changed");

  WeChatApis.value=new WeChatVersionApi("8.0.80",3180L);
  try {api.explicitAppMsgMethod(short80,source);throw new AssertionError("accepted mismatched version code");}
  catch(IllegalStateException expected){}
  WeChatApis.value=new WeChatVersionApi("8.0.81",3220L);
  try {api.explicitAppMsgMethod(short80,source);throw new AssertionError("accepted unknown version");}
  catch(IllegalStateException expected){}
  System.out.println("PASS: 8.0.78 M and 8.0.80 O exact profiles, p8 empty/p12 source, no-source paths, positive-ID gate, and version mismatch rejection");
 }
}`)
];

if (!fs.existsSync(java) || !fs.existsSync(javac)) {
    throw new Error(`JDK 21 executables missing: ${java} / ${javac}`);
}
fs.mkdirSync(classRoot, {recursive: true});
for (const directory of [
    'android/util', 'android/text', 'dx0', 'xx0',
    'com/tencent/mm/plugin/msg', 'com/tencent/mm/pluginsdk/model/app'
]) fs.mkdirSync(path.join(classRoot, directory), {recursive: true});
run(javac, ['-d', classRoot, ...sources]);
run(java, ['-cp', classRoot, 'ApiTest']);
console.log('Temporary fixture files cleaned on exit.');
