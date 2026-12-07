# 原生折叠会话页：窗口归属收窄与限次几何证据

## 基线、输入与结论边界

- 仓库：`14788888352/pl-dev`。
- 固定基线：`f50de80168cf4e20c0e32b7697786c08496d9a68`。
- 背景实现基线 blob：`e65cd3da6d7528b383da58b6aeda733f5db9d575`。
- 本轮截图：1164×2560；状态栏底约 y=129，原生“折叠的聊天”标题条顶约 y=258；标题后方可见会话行。
- 截图证明现象仍存在；截图本身未提供真实 View 实例、同帧 Insets 消耗或进入/返回时序。

本轮确认的是模块窗口归属缺口，并将原生二级会话窗口的系统栏、decor、外层标题与 Insets 包装层交回宿主。
没有按截图的 129px 差值写固定 padding、负 translation 或状态栏高度。
**当前缺少本轮设备几何日志；本补丁不把相邻悬浮聊天标题问题称作原生标题下沉的唯一根因，也不声称已完成视觉验收。**

## 已有原生证据与排除链

### 原生页面与窗口控制

仓库已有 [原生分组聊天宿主记录](<BACKGROUND_BEAUTY_CHAT_HOST_AND_GROUP_FIX.md>) 记录 `ConvBoxServiceConversationUI : BaseConversationUI`，该 Activity 持有 `chattingView:TestTimeForChatting`、聊天 Fragment 与代理。
已有 [Insets 路径记录](<BACKGROUND_BEAUTY_1133_NOTICE_GROUP_INSETS.md>) 记录：首次内嵌聊天时，`BaseConversationUI.access$100` 将原 action bar/content 重挂到 `HomeUI.FitSystemWindowLayoutView`，请求原生 fit；`h7` 将实测顶部 Insets 交给 `fitSystemWindows`，页面 `enableEdge2Edge()` 返回 false。
这些是基线仓库的既有逆向记录，本轮没有新增宿主 APK/Smali 横向验证。

### 前轮悬浮标题 margin 不是本页证据

[ChatHeaderMount](<../app/src/main/java/t/mma/hooks/items/floatingchat/ChatHeaderMount.kt#L334-L363>) 的 apply 入口要求真实 `ChattingUILayout` 且命中原生聊天的 `bki:ChattingContent`、`k52:ChatFooter`、`obn` 标题锚点。
其原生 ActionBarContainer 仅从聊天布局内寻找，未从 Activity rootView 选择共享标题。
`applyHeaderZoneCards` 只重排该 ChattingUILayout 的直接子节点，直到实际 ChattingScrollLayout。
其 status wrapper 是 `EdgeToEdgeWrapperLayout`，与原生二级窗口的 `HomeUI.FitSystemWindowLayoutView` 不是同一个已确认类。
因此本轮不再调整 `floatingHeaderTopMargin`。

### 其它候选的作用域

- `CustomBottomBarFeature` 的 Activity 接管门仅接受 LauncherUI；其导航外观仅增加 `LAYOUT_STABLE|LAYOUT_HIDE_NAVIGATION`，没有原生 BaseConversationUI 的进入门。
- `GroupBarRuntime` 的主页发现/恢复门仅接受 LauncherUI，几何修改发生在已登记列表 Session；未发现其给原生二级标题增加状态栏偏移的确定调用链。
- HomeExtension/HomeSidePanel 对目标实例有主页识别或既有 Session/真实 View 门；本轮未将这些相邻路径当作截图根因。

## 已确认的模块干预缺口

### 仅跳过布局 flags 仍然修改了原生窗口

固定基线 [applySystemBars/restoreSystemBars](<../app/src/main/java/t/mma/hooks/items/backgroundbeauty/BackgroundBeautyFeature.kt#L3133-L3187>) 的旧逻辑对 BaseConversationUI 只跳过 `systemUiVisibility` 布局位；状态栏颜色、导航栏颜色、divider 和导航对比度仍被修改并标记为 applied，关闭聊天时仍会回放历史颜色。
全局 PhoneWindow 颜色 setter Hook 也会将该窗口的宿主非透明颜色改成透明。
这是一条可达、具体的全窗口写入链：二级列表打开真实内嵌聊天 → `resolveTarget=CHAT` → `applyBitmap` → `applySystemBars` → 修改本 Activity Window → 关闭聊天时恢复。
它与已有的原生窗口重挂/fit 路径共用同一窗口；但没有运行日志证明这条颜色/框架 color-view 路径就是截图两份状态栏偏移的唯一来源。

### 共享基类 Hook 的接收对象缺少边界

基线 `installActivityHooks` 使用 `findMethodRecursive`，回调只做 `Activity` 类型转换。
目标生命周期可以解析为共享 superclass 的同一个 Member，运行时 `hookOnce` 又按 Member 去重；直接闭包绑定某一个 clazz 会在去重后漏掉其它合法宿主。
修正采用三个已确认宿主家族的联合接收对象门，保留 ChattingUI、LauncherUI、BaseConversationUI 及其子类，同时忽略无关 Activity。
`scheduleRefresh` 本身也增加同一边界。

### 背景交换应从入口排除原生窗口祖先

`setImageSurface`、`setTransparentSurface` 在任何 snapshot/Drawable/foreground/native chrome 修改之前检查真实子树归属。
对 BaseConversationUI 只读已由原生记录确认的 `chattingView` 字段（现有 NativeFieldAccessors/Kava 缓存路径），要求实际 `TestTimeForChatting` 且 attached，再检查目标是否为其后代。
缺字段、错类型、detached 时保持原生。
不调用 `chatBackgroundHost`，因此不会为 footer 每个节点重复扫描整棵 decor。
关闭原生可见性但仍 attached 的真实聊天子树保留到已有退出动画清理；它从不使外层二级标题、content、decor 获得接管资格。

两组全局 Bounce setter 的 beforeHook 也使用该门，避免仅按 Activity 当前显示聊天就透明化其原生外层容器。
Decor 背景保护、PhoneWindow 颜色保护同时排除 BaseConversationUI 家族。

## 最小集成物

1. [patch.json](<../patch.json>)：19 个精确 literal hunk，只修改 BackgroundBeautyFeature；可与 image/perf 的不同方法 hunk 合并。
2. [NativeConversationWindowProbe.kt](<../app/src/main/java/t/mma/hooks/items/backgroundbeauty/NativeConversationWindowProbe.kt>)：新增生产只读探针。
3. [test_native_conversation_window_scope.py](<../test_native_conversation_window_scope.py>)：建议集成到仓库 scripts，默认入口由远端验证环境执行真实生产方法/完整探针。

提交或远端工作流由 lead 统一执行。
本子任务仅写本轮 folded 临时目录，没有 clone、远端写入或本机 Gradle/Kotlin/SDK/APK 编译。

## 限次诊断的采集内容

日志前缀：`[Hchat:NativeConversationWindow]`。

- 仅 BaseConversationUI 实例，生命周期主线程调度。
- resume/focus 合并为 `visible`；另有 `close`、聊天容器隐藏后的 `return`。
- 每实例每原因一次、原因总数最多三；同帧多个原因只执行一次 postOnAnimation 快照。
- 同一次最多 68 个广度遍历节点 + 12 个 content 父链节点，总显式检查节点 ≤80。
- `android.R.id.content` 在同一次有界遍历内定位；没有调用 Activity.findViewById 或额外 chat root 搜索。
- 不进入 AbsListView、RecyclerView、TestTimeForChatting 的行/消息子树。
- 语义类：ActionBarOverlayLayout、ActionBarContainer、Toolbar、FitSystemWindowLayoutView；不猜混淆资源 ID。
- 记录 Window Insets 顶部值与 isConsumed、systemUi/Window flags、系统栏颜色、已知托管 surface 数/bars 标记。
- 记录语义节点/实际父链的屏幕位置、bounds、measured、四向 padding、minimum、margin、translation、fitsSystemWindows、visibility、overlay mode、Drawable 类型与 getPadding。
- 不读取标题文字、聊天名、账号/会话标识、消息内容。
- 截断明确输出 `capped=true`；未在预算内定位 content 输出 `contentFound=false`，不扩大扫描。
- destroy/close 移除未执行的回调并释放弱索引。

## 验证口径

### 本轮已在本机执行

```text
python folded/test_native_conversation_window_scope.py --check
PASS static: 19 exact ownership hunks round-trip, native window/ancestor exclusions, bounded read-only probe, lifecycle cleanup
```

该入口仅执行 Python 结构/精确 hunk 往返验证，不执行编译。

### 交由 lead 远端执行的生产 Kotlin 回归

默认运行测试脚本会抽取当前生产函数并执行：

- 完整 `installActivityHooks` 与 `hookOnce`；三类目标共用同四个 Activity Member，确保去重后合法宿主均接收、无关继承实例完全无副作用。
- `ownsBackgroundSurface`；首次无聊天、真实子树、共享 native 标题/祖先、hidden-attached、detached、关闭/移除引用与主页反例。
- `applySystemBars`、`restoreSystemBars`；BaseConversationUI 两子类重复 1000 次不写 Window/decor，历史 applied 标记反例；LauncherUI 仍应用并恢复。
- 完整 NativeConversationWindowProbe；合并/限次/取消、68+12 节点上限、10000 行列表不遍历、零 findViewById 调用、Drawable padding、contentFound/capped 与只读断言。

`setImageSurface`/`setTransparentSurface`、Bounce、Decor、PhoneWindow 完整函数仍采用源码入口契约检查；本脚本不把这些入口称作完整 Android 绘制运行。
合成 View/Window/HookRegistry 夹具执行的是抽取生产 Kotlin 与完整生产探针，不是微信真机 ViewRoot/PhoneWindow 的实际 Insets 计算。
远端执行状态由 lead 在集成记录更新，本子任务不提前报告通过。

## 设备复现操作与日志判读

1. 安装 5.6.5，在 Hchat 设置页 → 诊断 → 运行日志，打开“开启运行日志”并清空旧记录；然后重启微信进程。保持原有沉浸式聊天背景配置。
2. 首次进入原生“折叠的聊天”：取得 `visible`。
3. 打开其中真实聊天，再正常返回和侧滑返回：取得 `close`、`return`。
4. 回到运行日志页面，使用“导出日志”保存 `.log` 文件。`HLog.i` 仅进入默认关闭的模块 `RuntimeLogStore`，不同步到 LSPosed；只导出 LSPosed 通常缺少这些 INFO 记录。探针次数在日志关闭时也会消耗，所以开启记录后应重启再复现。
5. 对同一 instance 关联日志，比较 root statusTop、content 实际父链屏幕 Y、wrapper padding、ActionBarContainer/Toolbar Y、overlay、Drawable padding。
6. BaseConversationUI 的 `bars` 应保持 false；native 标题/包装层由宿主负责，目标 chat 子树才产生托管 surface。
7. 若标题仍下沉，将同一 instance 的三阶段几何与当前截图对照，区分父容器位置、原生 padding/fit 消耗、窗口 color-view 与 overlay 模式；依据实际父坐标/inset 进一步定位，不使用固定像素补偿。

本轮对截图问题的可操作结果是：消除可证明的全窗口干预边界，并建立原生页同次运行的限次几何证据入口；视觉问题是否消失以该包设备复测为准。
