# 微信原生艾特／未读快捷跳转条恢复

## 当前修复（2026-12-13）：仅补偿顶部条对悬浮标题的避让

### 错位原因

上一轮把 `bm4` 从通用卡片堆叠中完整排除，避免公告较高时把条推到内容区外；但悬浮标题仍会移出原生纵向布局，并清除聊天宿主的顶部 padding。`bm4` 是 `ChattingContent` 的直接子项，消息列表 padding 只会调整它的兄弟列表。微信顶部状态仍按内容局部坐标和小 top margin 放置，因此截图中的未读条回到了状态栏／标题附近。

旧卡片测试只检查 `bm4` 不被通用卡片方法写入，没有联合检查标题移走、inset 清零后的最终屏幕位置。本次保留该排除测试，并另测专用位置补偿。

### 修改范围

生产只修改 `ChatHeaderMount.kt` 与 `NativeNewMessageChipPosition.kt`：

1. 保留 `bm4` 在两处卡片循环和通用卡片判定中的排除，独立定位不受公告、文件卡片高度影响。
2. 只通过现有资源缓存的非零 `bm4` ID 查找聊天内容的直接子项；只补偿可见 TOP 状态，不递归消息列表、不按文案／形状猜测。
3. 在标题和群统计布局稳定后，把缺失的避让补到标题实测底边加 `8dp`；原生位置已经更低时保留原生位置，不向上拉。
4. 新增 `placeBelow`，旧 `place` 行为不变；位移使用独立 owner，保留原生 baseline，仅在当前值仍归本 owner 时恢复。
5. BOTTOM、隐藏、目标／内容容器替换、关闭悬浮但保留统计、退出会话和销毁均释放补偿。底部／隐藏释放先于待布局早退。
6. 目标放不进内容可用高度时释放补偿，保留原生状态；不强行推到父级绘制／触摸范围外。空间不足时不保证标题避让。
7. 不修改横向位置、gravity、边距、文字／未读计数、点击监听、显隐、动画或消息数据，不新增全局 Hook 或后台任务。标题、统计、背景、工具栏及发送逻辑保持既有实现。

### 验证入口

- `scripts/test_native_jump_bar_header_clearance.py --negative-controls`：执行逐字提取的生产顶部补偿、inset 方法与真实位移 owner，重现标题移走／inset 清零后的截图几何，验证标题底边避让、5000 稳定帧、统计高度变化、状态释放、原生后续写入、密度／窗口原点／祖先位移、短窗口边界、目标和内容替换、会话隔离及 teardown。移除补偿的临时负控必须在截图几何断言失败。
- `scripts/test_native_chat_jump_bar.py --negative-controls --require-android-sdk`：继续验证通用卡片方法不接管 `bm4`，真实公告／文件／引用条等非目标行为保持。
- `scripts/test_native_new_message_chip_position.py`：继续执行旧 `place` 的原生写入所有权和恢复行为；只给测试桩补充新方法所需的高度／padding 字段，并修复 Windows classpath 分隔符。
- `scripts/check_native_jump_bar_sdk.py --offline`：真实 Android SDK 编译完整 HeaderRuntime、位移 owner、标题展示与生命周期协作者。
- 工具栏引用条、标题父级边距／inset、背景所有权、群统计和扫描边界继续单独回归。

验证层次：JVM 几何／行为夹具与真实 SDK 编译；当前无连接 Android 设备，未做微信实机绘制／触摸验收或 APK 构建。

## 历史修复（2026-12-12）：退出通用卡片堆叠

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
