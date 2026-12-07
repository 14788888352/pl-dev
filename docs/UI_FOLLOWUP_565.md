# 5.6.4 用户复测后的布局、阴影与性能修正

## 输入与边界

基线 `f50de80168cf4e20c0e32b7697786c08496d9a68`，用户在正式 5.6.4 仍看到图片偶发缩小、原生折叠聊天标题下沉，并要求标题去白描边、阴影强度设置和页面卡顿优化。
上轮 JVM 回归证明了相应模型中的行为，设备反馈说明前轮方案没有覆盖现场全部路径。本轮没有真实宿主运行日志或新 APK/Smali，不把合成回归描述成真机已验收。

## 图片与原生消息视口

移除整个输入区扩高控制器、图片临时尺寸 guard、ChattingContent 测量回调和 ChattingScrollLayout 布局/触摸回调。原实现会在一次原生布局之后重测整个消息内容，并在下一次原生布局前再次重测恢复；guard 依赖 ImageView 和非空行 tag，覆盖不完整。
本轮直接撤销模块二次 measure/layout，保留原生媒体、行、footer、键盘、触摸及滚动位置的管理权；透明 footer、输入框、语音/表情面板继续显示背景。
明确取舍：停用“消息延伸到透明输入栏后方”，消息视口恢复原生高度，而不是继续临时固定图片尺寸。

## 原生折叠聊天标题

BaseConversationUI 家族完全退出全窗口系统栏颜色、PhoneWindow/Decor 保护和外层 Bounce 着色；仅已确认的 chattingView:TestTimeForChatting 子树可托管聊天底图。缺失/脱离时保持原生，不为每个 footer 节点扫描 decor。
继承生命周期 Hook 按三类合法宿主家族过滤，兼容共享 Member 去重，忽略无关 Activity。
这消除了具体全窗口干预链，仍没有设备证据证明它是标题下沉的唯一来源。新增每 Activity 最多三次的只读几何记录，日志前缀 `[Hchat:NativeConversationWindow]`；显式扫描最多 68 节点加 12 父节点，不进入列表行或消息，不读标题、账号或内容。

## 悬浮标题栏

三段胶囊去白描边，旧整栏标题显式 borderless，其他卡片默认描边不变。新增硬件 elevation/outline 阴影，不使用软件模糊层。
设置 → 悬浮标题栏 → 阴影强度：0–100，默认 50，0 关闭，松手保存后实时刷新。设置沿用配置备份自动发现；退出恢复 elevation、outline、阴影色及裁剪属性，多所有者共享恢复。

## 性能优化

- 公共栏背景扫描在原生滚动列表表面剪枝，避免深入每个消息和卡片的后代；列表行仍由既有绑定处理。
- 没有 Activity Context 的 View 直接离开背景 Hook 的宿主查找，不反射框架实例全部字段。
- 消息详情观察器用可复用 IntArray 代替每次 boxed List；全局布局时先比较，无变化不创建/投递回调，保留 attach/detach、合并、重绑和失败重试。
- 移除输入区二次测量及额外 Recycler 布局本身也减少重复工作。
这些是可验证的代码路径/回调预算，不代表已经测得设备全界面帧耗时改善。

## 远端验证

工作流执行当前生产函数/完整 helper 的 JVM 状态模型，覆盖旧 underlay 负对照、原生布局、窗口归属、阴影所有权/监听/备份、观察器 10000 次稳定全局布局和列表扫描预算；保留既有布局及 58 项消息协议回归。
已核验的远端结果：

- 修复提交：`bb73c519c279fe8c92678746a888b0d7473e630c`；测试夹具修正提交/正式包提交：`92c8fd54295bee21ab59c5e82c64f41a2b298bd0`。
- [组合回归运行 47787197171](https://github.com/14788888352/pl-dev/actions/runs/47787197171) 全部 16 个布局/视觉状态/配置备份脚本通过，并通过 58 项消息协议反例。
- [正式构建运行 47787829764](https://github.com/14788888352/pl-dev/actions/runs/47787829764) 的 ARM 双 ABI Native 校验、release 编译、R8、APK 签名/版本检查和发行上传全部成功。
- [正式发行 v5.6.5](https://github.com/14788888352/pl-dev/releases/tag/v5.6.5) 已通过 Latest 接口回读；tag 和 APK 构建均指向 `92c8fd54295bee21ab59c5e82c64f41a2b298bd0`。
- APK 包名 `t.mma`，内部 `versionName=5.6.5`、`versionCode=502`，APK v2 签名验证通过，大小 6,628,981 字节。
- APK SHA-256：`c4c86647484f00c5224177b42e0ac4633e72985bd5a374719c83f3a808127ef7`；构建日志与 GitHub 发行资产 digest 一致。
- [下载正式 APK](https://github.com/14788888352/pl-dev/releases/download/v5.6.5/Hchat-release-signed.apk)；同一发行包含对应构建的 R8 mapping。
- 后续整理仅删除仍引用退役控制器的旧 `test_chat_layout_capsule_sdk.py` 并补此验证记录，不改变已发布应用源码。

设备视觉效果、现场根因与实际帧耗时仍需下述复测；上述结果不覆盖真实微信 ViewRoot/Insets 的执行轨迹。

## 安装复测

安装本次正式包后重启微信进程；复测图片异步加载、滑出滑回、图库返回、旋转；原生折叠列表首次进入和打开聊天后返回；悬浮标题阴影 0/50/100、键盘与侧滑。
若原生标题继续下沉，采集同一实例的 `[Hchat:NativeConversationWindow]` visible/close/return 三阶段日志以确认父坐标、inset 消耗与 overlay，当前补丁不使用固定负偏移掩盖未知宿主状态。

采集前进入 Hchat 设置页 → 诊断 → 运行日志，打开“开启运行日志”并清空旧日志，然后重启微信进程；保持原有沉浸式聊天背景配置，执行“首次进入折叠列表 → 打开聊天 → 返回列表”，再回到运行日志页点击“导出日志”。
`RuntimeLogStore` 默认关闭，`HLog.i` 只写模块运行日志，不同步到 LSPosed；仅提供 LSPosed 日志可能没有所需 INFO 几何记录。探针每实例限次，先复现再打开日志不会补回已丢弃的快照，所以开启后应重启再复现。
此采集说明依据实际生产 `HLog.java`、`RuntimeLogStore.kt` 与 `RuntimeLogMiuixPage.kt` 核对，没有修改日志默认值或发布 APK。
