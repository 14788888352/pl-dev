# 微信 8.0.80 / 3220 透明状态栏冷启动修复

## 现象与确定根因

全局背景的透明状态栏配置在重启后已经读取，功能也已经安装，仍可能在首屏暂时显示为原状态。
这与原生侧栏的数据缓存名问题是两个独立入口。

原 Host 只在 `render()`、恢复和焦点事件调用透明处理；原 80ms 延迟任务只清理颜色蒙层，不重新检查 `statusBarColor`、状态栏对比度或窗口 inset 策略。
微信在恢复/焦点回调之后再次设置窗口属性时，旧逻辑要到下一次生命周期或焦点事件才恢复透明。
因此再次切换前后台会暂时恢复，延长原延时也无法覆盖任意晚写。

## 最小修复

- 新增绘制前修复入口仅对 **versionName=8.0.80 且 versionCode=3220** 启用。
- 当前 Host 已恢复、decor 已附着且有窗口焦点时，注册 `OnPreDrawListener`；在同一窗口下一次真实绘制前比较实际状态，仅修复差异。
- 回调始终允许本次绘制，不调用 `requestLayout()`、`invalidate()`，不从绘制回调排定计时任务。
- 生命周期/焦点/附着事件保留原透明应用与一次 80ms 蒙层处理；暂停、失焦和脱离窗口时撤销绘制观察并取消该窗口的待执行蒙层任务。
- 配置关闭、功能停用、Activity 停止/销毁、runtime close、decor 替换和沉浸背景接管时释放本方状态；只还原仍属于本方的值，宿主后写的颜色或蒙层对象保持原样。
- 记录并迁移 `ViewTreeObserver`，处理 Android 附着时浮动 observer 合并，先移除迁移过来的同一监听后再注册，关闭时同时清理保存树与当前树。
- 其它微信版本维持原生命周期透明行为，不新增绘制前修复；当前观察树的 focus 注销保留原跨版本清理语义。

没有改动全局背景图片加载、颜色/透明度配置、沉浸背景的所有权、公共 Activity API、统一 Storage 或原侧栏 UI。

## 每帧工作边界

绘制回调只比较当前窗口属性、已识别的系统状态栏蒙层，以及 decor 末尾最多三个符合短顶栏条件的候选 View。
不递归搜索整棵 View 树，不触碰导航栏、内容容器、可点击/可聚焦控件。
完整系统蒙层查找仍只在既有生命周期应用和原一次性延迟任务发生。
这不是覆盖所有 OEM View 树的通用扫描器。

## 可复现验证入口

```sh
python -B scripts/test_globalbackground_statusbar_cold_start.py --mutants
```

默认直接编译当前 checkout 的完整 Feature、Runtime、Settings/Store、TransparentStatusBar、PreferenceRuntimeOwner、FeatureResourceScope，以及真实 `WeChatCurrentActivityApi.java`、`KavaReflector.kt` 和固定 KavaRef 依赖。
没有抽取并重写生产逻辑。
Android 窗口、绘制、生命周期、Xposed 分发、SharedPreferences 存储发布和线程队列是显式边界；真实生产反射会调用指定 LauncherUI 的静态 `getInstance()`，未直接注入“安装完成”的结果。

可选旧源码红测从显式 snapshot 提供这两份原生产文件；默认 CI 无历史 snapshot 或旧 Git ref 依赖：

```sh
python -B scripts/test_globalbackground_statusbar_cold_start.py \
  --mutants --baseline-root <保存的原源码根目录> --work-dir <全新输出目录>
```

核心行为覆盖：

1. 错过 resume 的冷安装真实 tracker/native accessor 路径；原 80ms 已执行后宿主再写色，下一次真实 preDraw 恢复。
2. 未 attach、未获焦点、已创建但未 resume、已 resume 但尚无焦点时的门控；晚附着与下一次焦点/绘制恢复。
3. pause、失焦、detach 撤销观察和 80ms 队列；resume/re-attach 恢复；stop/destroy/close 无复活。
4. observer 合并去重、Window/decor 替换、旧观察树注销后的真实分发。
5. 配置关闭、功能停用、沉浸背景接管和退还；宿主后写色及新蒙层对象的保留。
6. 2000 个稳定绘制事件，窗口/蒙层 setter 调用为零、主动请求帧为零、整树搜索为零、排队任务为零。
7. API 29/30/35/36 的可读及不可读 fit 策略、对比度初值、浅深图标及宿主新增 flags 的保留与还原。
8. 非精确版本组合维持原绘制行为，以及旧版本 late-attach 合并后关闭的 focus 清理。

五个编译故障对照分别删除绘制修复、打开版本门控、删除暂停注销、删除释放时观察注销，以及在每帧错误排队任务。
每个对照必须实际编译成功并触发对应行为断言的 JVM exit 42；编译失败、依赖缺失、定位失败或其它退出码均不计为通过。

本次专项执行结果：**21 个行为场景、207 条断言通过**；原两份生产源码在宿主晚写窗口色后准确触发 `REPAIR_AFTER_HOST_WRITE` 红测，五个真实编译故障对照均被对应断言拒绝。
冻结生产输入同时通过已安装 **Android SDK 36 与 37** 的完整生产闭包编译和关键类产物检查；平台 API 不使用测试窗口 stub 替代。

## 验收边界

上述验证属于真实生产闭包的确定性 JVM 执行和显式 Android 平台边界；实际 SDK 编译另行核对平台 API 类型。
它不是 ART、微信设备首帧或特定 OEM 状态栏像素验收。
安装后需在已启用全局背景透明状态栏的微信 8.0.80/3220 上强制停止再首开，检查首屏、切前后台、关闭配置与沉浸背景接管表现。
