# 完整负一屏 Runtime 行为回归边界

入口：`python -B scripts/test_home_side_panel_3220_attach.py`。

测试原样编译并执行下列生产文件，不提取函数、不复制运行时模型：

- `HomeSidePanelRuntime.kt`
- `HomeSidePanelDrawer.kt`
- `HomeSidePanelHost.kt`
- `HomeSidePanelContentSession.kt`
- `SidePanelEdgeGesture.kt`
- `HomeSidePanelHostProfile.kt`
- `HomeSidePanelSettings.kt`
- `HomeAvatarPreferences.kt`、`HomeAvatarHeaderGeometry.kt`、`AvatarEffectOptions.kt`
- `utils/KavaReflector.kt` 与全部 `compat/kavaref/**/*.kt`

反射使用真实 KavaRef core/extension 1.1.0 JAR。验证完整安装、Hook 回调、实际 Session、Drawer 对 View 树的 reparent、实际 progress、Host 内容所有权、触摸流及清理结果。

## 显式测试边界

- Android Context/PackageManager/Preferences/View 树、Handler/动画队列使用确定性 double；不运行 Android framework、设备或模拟器。
- HookRegistry/Xposed double 存储生产注册的回调，Fake native pager/back/tab 方法通过该注册表执行真正的生产 before/after 回调；不运行 Android ART hook 引擎。
- Fake LauncherUI 继承 MMFragmentActivity，具有 `Q7():MainTabUI`、`i:HomeUI`、`HomeUI.t`/`getMainTabUI`、`MainTabUI.e` 及私有 pager/adapter，模拟已核实的 3220 形状；这不代表执行微信 APK。
- OriginalHomeSidePanelToolbar 是可观察的 View/click/active/构造失败边界；不运行 Compose。
- ContentSession/SidePanelSettingsEditor、ValueAnimator、Grouping 的 double 复用旧 `test_home_side_panel_1970.py`；真实 Drawer/Host/Gesture 始终执行。
- 头像网络、联系人、特效绘制、存储持久化是外部边界。本测试无账号数据、无网络访问；`Effect.kt` 记录旧 6 参数和新 9 参数重载的实参、停止次数，头像配置与几何始终编译真实生产文件。
- 不编译 HomeSidePanelFeature/真实订阅 API/真实内容 UI；开关 false→true 仅覆盖已存在 Runtime 的 listener，Feature 从无 Runtime 启动由独立测试负责。
- 旧 3180 使用独立编译的 ABI fixture（ConversationListView.n:v5），不改变生产 Profile 或运行时逻辑。

## 命令与证据

使用已有工具链变量 `JAVA`/`JAVA_HOME`、`KOTLIN_LIB_DIR`、`MONET_TEST_DEPS` 和可选 `HCHAT_TEST_TMP`，无需私有本地 DEX 路径、APK、Gradle 或下载依赖。

```sh
python -B scripts/test_home_side_panel_3220_attach.py --work-dir /tmp/panel-runtime
python -B scripts/test_home_side_panel_3220_attach.py --mode normal --revision <baseline-sha> --skip-mutants --work-dir /tmp/panel-baseline
python -B scripts/test_home_side_panel_3220_attach.py --mode toolbar-isolation --revision <baseline-sha> --expect-failure --skip-mutants --work-dir /tmp/panel-toolbar-red
python -B scripts/test_home_side_panel_3220_attach.py --mode current-fallback --revision <baseline-sha> --expect-failure --skip-mutants --work-dir /tmp/panel-current-red
```

每轮保留 compiler args/log、classes、runtime.log 和 summary.json（生产/fixture/依赖 SHA-256）。源码突变必须先编译成功，再由专属行为断言以 JVM exit 42 拒绝；编译失败和其它非零退出都不算负控通过。

`RuntimeBehavior.kt` 原有完整正向、旧版和六个 compiled mutants 保持。独立 `AvatarRuntimeBehavior.kt` 追加真实 Session 配置 listener、旧颜色/线宽/周期继承、新模式/大小/周期分发、显式关闭和 pause gate，以及零/96dp 右移、实际按钮 8dp 避让、极窄隐藏、多 density 与旧版路径隔离。该专项没有替代完整 Runtime 回归。

追加 1800 组真实 Runtime 大效果布局：四模式、三倍率、五密度、三高度（32/56/100dp）、零/96dp 右移及五个按钮起点，检查有效倍率不超过请求、所有绘制边界装入实际宿主、过矮停止效果、原始头像和原生高度保留、偏好值不被主页收紧写回，global-layout 保持同一已缓存 appearance 实例。

普通基线若通过，明确报告正常路径未重现用户故障。两个可选边界异常专项只证明所注入故障的隔离缺口，不能据此宣称真实设备必然出现相同异常。
