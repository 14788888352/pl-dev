# 全局背景晚安装跨层回归

入口：`scripts/test_globalbackground_late_install.py`。

## 真实编译路径

- 全文件 GlobalBackgroundFeature/Runtime/Settings/Store（Store 位于 Settings 文件）。
- PreferenceRuntimeOwner、FeatureResourceScope、BackgroundPolicy、TransparentStatusBar 及既有相关 sources。
- 完整 WeChatCurrentActivityApi.java，经 javac 真实产生 class。
- 完整 KavaReflector.kt、项目全部五个 KavaRef compat 文件、既有缓存 KavaRef 1.1.0 jars。
- Java/Kotlin 混合编译：Kotlin 解析真实 API Java 签名，然后 javac 编译真实 API 与 Xposed double。

## 显式边界 double

沿用 1970 的 Android View/Window/Application/SharedPreferences/bitmap decoder、线程队列、BaseFeature/FeatureContext、公共 API publication、BackgroundEntry；新增 Xposed/HookRegistry 只存 Method callback。测试 Activity.onResume/onPause 调用已注册 hook，真正执行生产 Java API 的 callback。
LauncherUI double 的 onResume 保存自身至 native getInstance，旧事件绝不 replay。Application callbacks 显式按真实事件发生时间分发，安装前事件不会追补。

没有 fake Current getter 或直接赋值 CurrentActivityApi 内部状态；没有手动调用 Runtime.onActivityResumed。没有执行 ModuleEntry/DexKit、完整 Beauty、Android ART/Xposed 真机框架，不代表真机唯一根因。

## 场景与失败码

1. API 先安装，再 Launcher resume，再 Feature 安装：一次真实 Store 加载并 paint。
2. API/Feature 先安装，再首次 resume：Application callback 驱动一次加载并 paint。
3. Launcher 首 resume 先发生，再装真实 API：API current 必须为 null，而 native getInstance 必须是当前 Launcher。
4. 此后安装 Feature，不再人工 resume；要求首次加载并 paint。
5. 同一场景实际 pause/resume 后恢复，证明文件和 Feature/owner 本身可用。

只有第4项预期行为缺失在其它控制通过后以 42 结束；编译/初始化/对照失败为其它非零值。修复后应 exit0，测试不把42当通过。

## 正式版红证据

2026-12-30 实跑，Runtime SHA256 `e0338bacf784ab3a7c56118eabe1cc8d86e693928f82da37e4ea9219ed7feb74`：

```text
PASS API-first: real Java callback remembered Launcher; real Feature loaded and painted
PASS Runtime-first: real Application callback loaded and painted
LATE baseline current=null native=true loads=0 painted=false
PASS actual pause-resume recovery: same Feature/Store/owner paints
EXPECTED LATE-INSTALL ASSERTION: valid native Launcher must load and paint without another resume
exit code: 42
```

初次执行缺少项目 compat DefaultLogger 产生 setup exit1，补齐真实五个 compat 后才得到上述专属42；未修改生产 reflector。

运行依赖现有 JAVA_HOME、KOTLIN_LIB_DIR、工作区 TEMP/TMP；Kava jars 依次检查 WEKIT_PANEL_TEST_DEPS、MONET_TEST_DEPS、已知本地缓存目录，仅选择两枚固定1.1.0 jar均存在的目录，缺失/单jar目录自动跳过。共享Monet准备脚本已包含两jar，无需增加panel大缓存。`--paths-only` 可单独运行最小路径解析检查；正常green/mutant也都会先运行这些检查。无需下载、Gradle或网络。

`baseline-42.log` 为此前工具实际输出关键内容的事后归档，明确不是原始全 stdout 重定向。后续 green 将同步落盘真实完整命令日志。

为生产安装期补获新增显式边界：View.hasWindowFocus/focused、OwnedHandler 80ms/250ms 队列、本 handler callbacks 的 close 取消。FeatureContext.hostClassLoader 使用真实 JVM class loader；Launcher 通过真实 Kava load/invoke，不直接给 Runtime 注入 native 实例。

## 修复后覆盖与负控

- API-first 优先使用真实 tracker，native调用为0、decode为1。
- Runtime-first 真resume取消安装probe，强行交付旧probe不再调用native，decode仍为1。
- 当前API晚可见；native accessor第二次才返回当前Launcher。
- null/wrongclass/finishing/destroyed/unfocused/unattached六类各精确40次native调用，零decode且无排队残留。
- close取消排队后强行交付保存的旧Runnable，零新增native/decode/paint。
- 8.0.78/3180及8.0.80/3180全程零native调用，保留原resume恢复。

`--mutant` 在临时副本移除新增bootstrap、恢复原Current单查attach，不修改生产；先成功编译并通过API-first/Runtime-first/恢复对照，然后必须在late-install首paint断言返回42。编译/setup/其它断言错误均不接受为mutation通过。

原始命令同步日志位于工作区父 `.toolchain/test-tmp/global-late-green-final.log` 和 `global-late-mutant-final.log`；它们是运行产物，不进入仓库。测试为确定性事件队列，无sleep，不声称验证真实9.75秒墙钟或实机生命周期实现。
