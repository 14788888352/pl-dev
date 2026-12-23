# 消息长按菜单聚合

## 2026-12-23：8.0.80/3220 资源无关图标及设置弹层

### 宿主链路与根因证据

- 只有 `versionName == 8.0.80 && versionCode == 3220` 启用本次新路线，其它版本保留原资源加载、插入及设置展示行为。
- 同版 `ak5.i4.getIcon()` 优先返回 Drawable 字段 `w`，只有 `w == null` 时才按整数资源字段 `u` 加载。`zu5.s0.p()` 默认分支直接调用 `MenuItem.getIcon()` → `ImageView.setImageDrawable()`，没有“非零 iconRes 才显示”或“提前 snapshot 资源 ID”的门槛。旧注释关于 snapshot 的推测已删除，不能据此给聚合项填宿主占位资源。
- 消息长按入口 `com.tencent.mm.ui.chatting.viewitems.m0.h()` 创建 `zu5.s0`，并设置真实 binding `t = p0`。`s0.p()` 可走 `o0.a(context,item)` 自定义 View 或默认 layout `2131629939`，默认图标 ID 为 `0x7f0a3896`；绑定标题和图标后调用 `t.a(view,index,item)`。`zu5.r0.getView()` 是 `s0.D` 分支的独立 adapter，同样执行 `getIcon()` → `setImageDrawable()`，因此保留 direct-p 捕获和 late-getView/回收两条路径。
- 本地只读核对的同版 `classes12.dex` SHA-256 为 `e1250b37806b052400fabf4d71445e40a67546f144100d4d9d5bf1471e903884`；`s0.p()` 指令偏移 `0454` inflate 上述 layout、`045c` 查找图标、`0483` 调用 `getIcon()`、`0487` 调用 `setImageDrawable()`、`0508` 读取 binding `t`。这些证据证明 Drawable 直传路线，不能证明某次设备截图的运行状态。
- 工作正常的脚本入口在 `ScriptMenuDispatcher` 中使用普通 `menu.add(...)` + `setIcon(Drawable)`，图标由磁盘解码为 `BitmapDrawable(context.resources, bitmap)`；这条链路不把模块 `R.drawable` 当作宿主资源读取。
- **已确认的可达缺陷是资源来源校验缺失，而非已证实的设备颜色/cache 根因。** `ModuleEntry` 创建模块 Context 失败时会将 `hostContext` 作为 `moduleContext`。旧工厂随后用模块整数 ID 查询该 Context：ID 碰撞可返回非空但空白/无关 Drawable，既不会抛错，也不会进入“仅异常/空值回退”。对没有像素的 Drawable 调 tint/alpha 不能补出图像。负对照执行真实 Feature，重现其它版本旧路线接受非空空图，并验证 3220 新路线完全不读该资源。
- 目前没有设备日志证明反馈截图恰好发生过 Context 回退，也没有把宿主 View cache 状态认定为此次唯一根因；最终截图可见性仍需用本次正式 R8 APK 验收。

### 图标实现与原有行为

- 3220 直接将原 24×24 拼图 Path 绘制到有真实像素的 ARGB_8888 Bitmap，再用**宿主 Resources** 创建 BitmapDrawable；设置源/目标密度、bounds、alpha=255、visible，完全绕开模块资源 ID。尺寸随宿主 density 缩放，并限制为 1…384px；每次创建独立 Bitmap。
- 聚合 API 的 `standardIconAdd=true` 仅由精确版本门传入，使用普通四参数 `menu.add(...)` 保留原 groupId，再 `setIcon(Drawable)`；图标创建失败沿现有回滚恢复原菜单平铺，避免创建另一枚空图标入口。默认参数为 false，其它宿主原插入链不变。
- 现有 native bind/icon-only 租约继续只匹配聚合 item ID `0x48434D47` 与已核实的图标 View。防御性恢复宿主滤镜/alpha/visibility、主题对比色和 Drawable 隔离仍保留，但不将这类合成状态测试冒充此次设备根因证明。关闭网格时仍启用独立图标绑定，标题、原生点击派发、菜单序号及其它行保持原样。
- 入口仍只聚合当前消息已有、可见且未被隐藏的 Hchat 操作或已注册脚本项；没有适用操作时不创建空入口。原动作对象和原点击链路保留，异常回滚、隐藏项和租约生命周期不变。

### 设置展示

- 聚合单开关页保留既有 3220 即时同步保存：失败时恢复旧 UI 并提示重试，`PreferenceRuntimeOwner` 按原 preference/key 启停。其它版本仍显式保存。
- 消息菜单**扩展**设置在 3220 改为当前 settings Window 内的真实叠层：shell 独立保存 modal state，打开/关闭都不修改底下的 `detailPage`，因此原页面、搜索输入、滚动位置和 Composition 生命周期保留；`AnimatedContent` 目标不变，而不是先切成空白详情页再画一张透明卡片。
- 弹层仅有 alpha=.32 遮罩和 28dp 圆角、alpha=.88 卡片，能透出上一层设置页；不创建第二个 Window/Dialog/Activity。卡片最大宽度 520dp，限制短屏高度，内容可滚动并避让安全区/输入法；开关、5…8 列、3…5 排和显式保存保持原语义。
- 遮罩点击消费背景触摸并关闭弹层，卡片空白消费触摸但保持打开。返回优先隐藏输入法，再关闭 modal，绝不同时触发背景返回。保存失败或抛错提示重试，草稿保留；其它宿主保留原全页 `PageScaffold`。

## 验证

- `scripts/test_message_menu_icon.py`：执行生产设置/图标工厂，检查 Path 真正 raster 后的非透明像素、透明背景、颜色、独立 Bitmap、宿主资源 identity、density 和尺寸上限；保留主题色/对比度/隔离回归及 Android 36 定向编译，不只检查源码字符串或布尔 tint 状态。
- `scripts/test_message_menu_settings_ui.py`：保留聚合设置整页回归，并作为现有正式 CI 入口调用以下五个新增套件：
  - `test_message_menu_icon_source.py`：真实 Feature 在模块 Context 实为 host、资源返回非空空图或抛错时，3220 均零资源读取；其它构建保留旧路线作为负对照。
  - `test_message_menu_aggregate_insert.py`：真实聚合 API 验证 3220 普通 add/Drawable、跳过宿主特殊重载、原 groupId 和空图回滚；同时重跑原有完整合并/分发行为。
  - `test_message_menu_extension_ui.py`：执行完整扩展生产页，验证圆角/透明度/滚动、触摸消费、草稿保存/失败/异常、选择范围和精确版本分支；UI 边界为可观察窄夹具，不是设备渲染。
  - `test_message_menu_popup_route.py`：逐字提取生产 shell 的 modal 路由和返回处理执行，验证根页/搜索/分组打开与关闭时保留原页面对象，背景返回零执行，三条入口均接线。
  - `test_message_menu_extension_sdk.py`：使用真实 Compose K2 插件、Miuix 0.8.8 和 Android 36 编译完整生产扩展页及生产 modal 路由块，项目级其它 UI 为窄端口。
- `scripts/test_quote_ai_menu.py`：执行生产聚合 API 的菜单合并、原对象分发、隐藏项、异常回滚、生命周期，并使用 Android 36 SDK 定向编译。
- `scripts/test_message_menu_native_container.py`：执行生产菜单绑定运行时，覆盖 icon-only、网格关闭、8.0.80 消息长按 popup 手工绘制捕获、晚 getView/回收、wrapper、旧 drawable filter 与 alpha=0、view hidden、host clear flag 后的跨帧可见性恢复，以及共享 binding 生命周期。
- `scripts/check_message_menu_grid_sdk.py`：使用 Android 36 SDK 定向编译完整菜单运行时及 8.0.80 主题 tint helper。
- 合成/JVM 及 SDK 定向编译均不代替最终 R8 APK 与微信实际绘制验收。
