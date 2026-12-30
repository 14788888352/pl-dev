package t.mma;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

// Observable boundaries only: no hand-written copy of production callback order.
public class BootHarness {
    static void check(boolean value, String message) { if (!value) throw new AssertionError(message + ": " + Trace.events); }
    static void before(String first, String second) { check(Trace.events.indexOf(first) >= 0 && Trace.events.indexOf(first) < Trace.events.indexOf(second), first + " before " + second); }
    static void reset() { Trace.events.clear(); XposedHelpers.callbacks.clear(); TermsGate.accepted=true; MonetEngineFeature.fail=false; FloatingShortcutRuntime.fail=false; DpiOverrideFeature.fail=false; CustomBottomBarFeature.fail=false; }
    static XC_LoadPackage.LoadPackageParam parameters(String pkg, String process) {
        XC_LoadPackage.LoadPackageParam p=new XC_LoadPackage.LoadPackageParam(); p.packageName=pkg; p.processName=process; p.classLoader=BootHarness.class.getClassLoader(); return p;
    }
    static XC_MethodHook register(String pkg, String process) throws Throwable {
        new ModuleEntry().handleLoadPackage(parameters(pkg,process));
        return XposedHelpers.callbacks.stream().filter(h -> h.name().equals("onCreate")).map(h -> h.callback()).findFirst().orElse(null);
    }
    static void invoke(XC_MethodHook hook) throws Throwable {
        XC_MethodHook.MethodHookParam p=new XC_MethodHook.MethodHookParam(); p.thisObject=new Application();
        hook.beforeHookedMethod(p); hook.afterHookedMethod(p);
    }
    public static void main(String[] args) throws Throwable {
        reset(); XC_MethodHook callback=register("com.tencent.mm","com.tencent.mm"); check(callback!=null,"Application hook installed"); invoke(callback);
        before("crash-prepare","crash-install"); before("crash-install","floating"); before("floating","dpi"); before("dpi","bar"); before("bar","monet-wrapper"); before("monet-wrapper","queue:Hchat-Init");
        check(!Trace.events.contains("init-body"),"init stays asynchronously queued"); check(Trace.count("queue:Hchat-Init")==1,"one init");
        reset(); MonetEngineFeature.fail=true; invoke(register("com.tencent.mm","com.tencent.mm")); before("monet-wrapper","error"); before("error","queue:Hchat-Init");
        reset(); FloatingShortcutRuntime.fail=true; invoke(register("com.tencent.mm","com.tencent.mm")); check(Trace.events.contains("bar")&&Trace.events.contains("monet-wrapper")&&Trace.events.contains("queue:Hchat-Init"),"floating failure isolated");
        reset(); DpiOverrideFeature.fail=true; invoke(register("com.tencent.mm","com.tencent.mm")); check(Trace.events.contains("bar")&&Trace.events.contains("monet-wrapper")&&Trace.events.contains("queue:Hchat-Init"),"DPI failure isolated");
        reset(); CustomBottomBarFeature.fail=true; invoke(register("com.tencent.mm","com.tencent.mm")); check(Trace.events.contains("monet-wrapper")&&Trace.events.contains("queue:Hchat-Init"),"bar failure isolated");
        reset(); TermsGate.accepted=false; invoke(register("com.tencent.mm","com.tencent.mm"));
        for(String e:List.of("crash-prepare","crash-install","floating","dpi","bar")) check(!Trace.events.contains(e),"terms gates "+e);
        check(Trace.events.contains("monet-wrapper")&&Trace.events.contains("queue:Hchat-Init"),"Monet gate delegated; wrapper and async init retained");
        reset(); check(register("com.tencent.mm","com.tencent.mm:push")==null,"push no main Application callback"); check(!Trace.events.contains("monet-wrapper"),"push no Monet wrapper");
        reset(); check(register("com.tencent.mm","com.tencent.mm:appbrand0")==null,"appbrand no main callback"); check(Trace.events.contains("appbrand-hook"),"appbrand preserved");
        reset(); check(register("other","other")==null&&Trace.events.isEmpty(),"foreign package filtered");
        reset(); callback=register("com.tencent.mm","com.tencent.mm");
        XposedHelpers.Hook attach=XposedHelpers.callbacks.stream().filter(h -> h.name().equals("onBaseContextAttached")).findFirst().orElseThrow();
        XC_MethodHook.MethodHookParam p=new XC_MethodHook.MethodHookParam(); p.thisObject=new Application(); p.args=new Object[]{new Context()}; attach.callback().afterHookedMethod(p);
        before("dpi","bar"); check(!Trace.events.contains("monet-wrapper"),"Monet remains Application-after only");
        System.out.println("PASS real ModuleEntry Java callbacks: normal/early-throw/floating-throw/DPI-throw/bar-throw/terms/push/appbrand/foreign/attach; async enqueue ordering");
    }
}
class Trace { static List<String> events=new ArrayList<>(); static void add(String e){events.add(e);} static long count(String e){return events.stream().filter(e::equals).count();} }
class Context {}
class Application extends Context {}
class XC_LoadPackage { static class LoadPackageParam {String packageName,processName; ClassLoader classLoader;} }
class XC_MethodHook { static class MethodHookParam {Object thisObject; Object[] args;} protected void beforeHookedMethod(MethodHookParam p)throws Throwable{} protected void afterHookedMethod(MethodHookParam p)throws Throwable{} }
class XposedHelpers { record Hook(String name, XC_MethodHook callback){} static List<Hook> callbacks=new ArrayList<>(); static Object findAndHookMethod(Object... args){String name=(String)(args[0] instanceof Class<?>?args[1]:args[2]); callbacks.add(new Hook(name,(XC_MethodHook)args[args.length-1])); return new Object();} }
class HookRegistry {static HookRegistry get(){return new HookRegistry();} void add(Object o){} }
class XposedBridge {static void log(String s){} }
class WeChatImageApi {static void installMarsCdnManagerHook(ClassLoader l, Consumer<String> c){Trace.add("image-hook");} }
class TermsGate {static final TermsGate INSTANCE=new TermsGate(); static boolean accepted=true; boolean isAccepted(Context c){return accepted;} }
class CrashReportRuntime {static void prepare(Application a){Trace.add("crash-prepare");} static void install(Application a,ClassLoader l){Trace.add("crash-install");} }
class FloatingShortcutRuntime {static final FloatingShortcutRuntime INSTANCE=new FloatingShortcutRuntime(); static boolean fail; void install(Application a){Trace.add("floating");if(fail)throw new LinkageError("fixture");} }
class DpiOverrideFeature {static boolean fail;static void installEarly(Context c,ClassLoader l){Trace.add("dpi");if(fail)throw new LinkageError("fixture");} }
class CustomBottomBarFeature {static boolean fail;static void installEarly(Context c,ClassLoader l){Trace.add("bar");if(fail)throw new LinkageError("fixture");} }
class MonetEngineFeature {static boolean fail;static void installEarly8080(Context c,ClassLoader l){Trace.add("monet-wrapper");if(fail)throw new LinkageError("fixture");} }
class HLog {static void e(String s,Throwable t){Trace.add("error");} }
// Same-package Thread intercepts only the extracted callback's scheduling boundary.
class Thread {String name;Thread(Runnable r,String n){name=n;}void start(){Trace.add("queue:"+name);} }
