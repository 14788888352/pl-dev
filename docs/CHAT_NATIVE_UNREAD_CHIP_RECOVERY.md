# 微信原生艾特／未读快捷跳转条恢复

## 6.0.2 基线专项修复（2026-12-13）

恢复正式 `v6.0.2`（`4d7892a6b26f2f6703b34d93a0ca5a6bf5a3b438`）完整源码树，撤下旧 `v6.0.3`、`v6.0.4`、`v6.0.5` 发行版，保留原标签以避免复用版本号。
后续混入的反击功能与设置页修改退出本轮发布；除跳转条专用接线及新增几何 owner 外，其他生产源码按 6.0.2 的 Git blob 校验保持原值。

### 位置与时序

6.0.2 已把 `bm4` 排除出卡片堆叠；悬浮标题移出原生纵向布局且 top inset 清零后，消息列表的 padding 无法调整其兄弟 `bm4`，顶部条仍按原生内容坐标放置，产生标题遮挡。
本次保留 6.0.2 的全部卡片筛选、堆叠和 `NativeNewMessageChipPosition` 原文，只为精确 `bki/ChattingContent` 的直接 `bm4` 增加独立 `NativeJumpBarHeaderPosition`。
仅在悬浮标题启用期间绑定当前聊天的局部 preDraw；bind 立即计算首帧，同一 observer/标题去重，后续回调只处理目标几何，不重跑标题、统计或其他样式。
内容缓存失效时复用原有 `find` 剪枝查找，停止于 AbsListView/RecyclerView，排除消息行扫描。

只补足可见 TOP 状态到标题实测底边加 8dp，原生位置已经更低则原样保留；以内容 padding 的可用范围为界，空间不足或布局仍 pending 时先释放旧位移，稳定后再计算。
BOTTOM、GONE/INVISIBLE、标题或内容不可见、目标/内容替换、关闭悬浮、会话退出、运行时销毁均释放仍属于本 owner 的位移，宿主后续写入保持优先。
解绑先移除 binding 身份，再卸原/当前 observer；旧派发快照因身份校验而失效，observer 替换迁移，弱引用失效自卸。
不改 gravity、原生边距、X 坐标、文字/计数、监听、显隐、动画、数据和发送链路，不新增全局 Hook、计时器或后台线程。

### 验证入口与范围

- `scripts/test_native_jump_bar_header_position.py --negative-controls`：执行完整专用 owner 与真实生产查找方法，覆盖首帧、持续状态更新、稳定帧、pending/短窗口交叉、宿主写入、替换、observer/解绑快照、两会话及消息列表剪枝，并运行临时负控。
- `scripts/test_native_chat_jump_bar.py --negative-controls --require-android-sdk`：原样验证卡片入口继续排除 `bm4`，公告/文件/引用及同形非目标保持基线行为。
- `scripts/check_native_jump_bar_sdk.py --offline`：真实 Android SDK/Kotlin/javac 编译完整 HeaderRuntime、新旧 owner 与展示/生命周期协作者，项目服务采用显式 ABI 桩。
- 继续执行工具栏引用条、标题边距/inset/背景/overlay、统计恢复及扫描预算回归；生产文件运行前后指纹一致。

原生对象证据仍限定微信 8.0.78/3180，其他版本缺少本地对应 APK；本次不新增反射入口或资源版本映射。
验证包括 JVM 几何/生命周期及真实 SDK 类型检查、远端完整 R8/签名构建，设备未连接；这些结果与微信实机绘制/触摸验收分别记录。
内容 padding 边界不等于所有祖先裁剪或 adjustPan；不把桩中动画对象保持宣称为实机动画验收。

## 历史修复（2026-12-12）

### 原生对象与本轮原因

原始微信8.0.78/3180的`ss.xml`和`hh`组件确认：截图中的“有人@我”和“%d条新消息”共用`bm4`整条（`0x7f0a0fc0`），不是两类独立公告卡片。`hh.e`持有整条，`hh.f/bm5`持有文字，`ssw`为`WeImageView`图标。

- 新顶部hint链：`hh.Q0 → H0 → qo5.n.a`，类型1取`p1x=0x7f10670a`“有人@我”；类型15使用`b2_=0x7f100d26`格式化新消息数。
- 旧AtSomeone链：`hh.N0 → jh.run → ih.onAnimationEnd`，取`n7n=0x7f100d25`“有人@我”，同样写入`hh.f`。
- `hh.R0`负责原生上下gravity、边距和状态；已核实的入退场是300ms水平`TranslateAnimation`。本轮没有把原生Y属性动画争用当作已证事实。
- `ChatTipsBarGroup`是另外的公告列表体系，`bm2`是引用消息条，两者都与本轮目标区分。

上一轮所有权恢复仅修复隐藏／底部状态遗留位移。`ChatHeaderMount.applyContentZoneCards()`仍按“LinearLayout直子TextView＋WeImageView”匹配顶部`bm4`，再强制把其Y坐标排在标题栏、其它卡片或公告之后；目标超过聊天内容底边时没有可用空间约束。本轮夹具可用同一生产方法重现原生条被推到内容范围外，说明残留强Y接管仍是具体干预路径。

### 精确修复范围

生产仅修改`ChatHeaderMount.kt`的12行：

1. 通过既有按Resources缓存的`resourceId(view, "bm4")`识别原生整条，要求资源ID非0且与当前View.id相等，不按显示文字猜测、不硬编码数值ID。
2. 在内容卡片遍历、快捷条遍历两处入口提前跳过该对象，让@我、未读、顶部、底部、隐藏及再次显示全状态继续由微信维护。
3. 通用`isFloatingContentCard()`判定也排除该ID，防止原生内部子项形状变化后落入WRAP_CONTENT／TOP兜底。
4. 不强制VISIBLE、不取消动画、不重绑点击、不改计数或消息数据，也不新增Hook／后台任务。

保留`NativeNewMessageChipPosition`及其对其它同形控件的既有处理；保留真正公告／文件卡片、标题栏、成员统计、背景美化、工具栏引用条的现有行为。本次不顺带修改已另行发现的`bm2`泛卡片归属问题。匿名／表情艾特、选人记忆、空正文发送和弹窗定位均保持基线字节。

### 定向回归

- `scripts/test_native_chat_jump_bar.py --negative-controls --require-android-sdk`：逐字提取生产卡片方法并联合真实位移／样式owner执行，检查同一个`bm4`新旧@我／未读状态切换、上下显隐、水平动画对象与点击／计数／布局参数保持、5000稳定帧、两会话切换、替代子项形状和缺失资源；独立固定原始方法对照验证非目标控件行为保持。
- 三个临时负向变体分别恢复专用定位、通用卡片入口和全部保护，必须在真实行为断言失败；生产源码不被负控改写。
- 上述脚本还以真实Android SDK编译同一组完整生产方法和样式owner；`scripts/check_native_jump_bar_sdk.py --offline`另编译完整HeaderRuntime及其生产布局协作者，项目边界使用显式桩。
- 原工具栏的`test_chat_toolbar_new_message_chip.py --negative-controls`与`check_chat_new_message_position_static.py`继续验证引用条及历史资源可选性，源码契约增加本次两处跳过和通用判定排除。
- 继续执行原位移owner、悬浮标题栏边距／insets／背景所有权／阴影／成员统计、背景扫描边界，以及匿名／表情艾特与记忆发送链路回归。

原始APK／布局／DEX和导出Smali的指纹及精确链路记录在`CHAT_NATIVE_JUMP_BAR_8078_EVIDENCE.json`。本轮原生证据限定8.0.78/3180，其余默认版本缺少对应本地APK，不新增版本映射结论。JVM和真实SDK编译区分于设备绘制／触摸验收；更新后应重启微信，核对@我与新消息提示的出现、上下切换、数字和点击跳转，悬浮标题栏及背景开关组合也需检查。

## 历史修复记录（本节顶部接管描述被上文bm4排除规则取代）

### 当时根因

`ChatHeaderMount.applyContentZoneCards()` 为避免悬浮标题栏遮挡，会把微信原生顶部历史/新消息提示临时移到标题栏下方。微信用同一个原生 View 在顶部历史态和底部新消息态之间切换 gravity。旧逻辑只处理仍可见且位于顶部的状态；切到顶部以外或隐藏时直接跳过，没有还原此前写入的 `translationY`，因此原生控件保留了模块的旧偏移，可能被推到可视区外，看起来像提示条丢失。

2026-12-09 的工具栏修复已退出对该控件的定位，但悬浮标题栏的独立定位仍存在；本修复针对的是后者。

### 当时修复

- 新增 `NativeNewMessageChipPosition`，为每个提示 View 记录原生基线与模块最后一次写入值。
- 顶部历史态继续避让悬浮标题栏；进入底部新消息态或隐藏时，若当前值仍归模块所有则还原基线。
- 微信在模块调整期间自行写入位移时，以微信的新值为基线；释放时不覆盖宿主后续写入。
- 悬浮标题栏对单个聊天关闭/脱离以及运行时销毁时分别释放对应位移。

## 回归与边界

`python3 scripts/test_native_new_message_chip_position.py` 直接编译并执行生产位移协调器，覆盖顶部定位、1000 帧稳定性、原生切换到下方状态、原生动画写入、单聊天释放和运行时销毁，并检查生产调用接线。

该测试使用 Android View 几何桩，不等同于微信实机验收。仍需在微信 8.0.78/3180 中验证：未读提示顶部/底部往返、历史滚动、切换会话、悬浮标题栏开关、提示数字与点击跳转。
