# 微信 8.0.78 原生折叠聊天标题：实测重复 Insets 去重

## 本轮基线与现象

- 主线基线：`16fd8f3387b00e88a4fa2874921d9a135b56ee5c`；文件树 `2e6b377efe6c5a3d8aa4481d89a81fccc9d6a389`，1759 个 blob 已逐一校验。
- 语音进度轨道居中提交 `6c6758388f6188a284e2dae9d1264e942fe9467a` 保持独立且完整；其[正式构建](https://github.com/14788888352/pl-dev/actions/runs/48585623999) 已成功。本补丁不修改语音或未读提示生产代码。
- 当前输入截图为 1264×2780，状态栏底约 y=140，原生“折叠的聊天”标题顶约 y=280，标题后方已出现列表行。历史 1164×2560 截图的 129px 数值不用于本轮运算。

## 原生证据与修正前轮假设

同一微信 APK：`versionName=8.0.78`、`versionCode=3180`、SHA-256 `41f7dc1f720767fa78fa20dd13ea034b817bbf6ebd23dfd1324c647499c9c1ba`。

1. 全部 17 个 DEX 的资源常量反查确认：`0x7f101232/string/bl4` 的“折叠的聊天”由 `ConvBoxServiceConversationUI$ConvBoxServiceConversationFmUI.initView()` 读取并交给 `BaseConversationFmUI.setMMTitle()`；不是按类名推测宿主。
2. `ConvBoxServiceConversationUI` 继承 `BaseConversationUI`。初始 Activity 布局 `nn/0x7f0e0238` 包含 Fragment 容器 `jmc` 和初始 `GONE` 的 `TestTimeForChatting`。Fragment 布局 `d1c/0x7f0e1d5d` 是 `LinearLayout -> android.widget.ListView#odk` 加空态 TextView。原生 inflater 直接构造普通 ListView。
3. 折叠列表并非 GroupBar 监听的 `ConversationListView/ConversationRecyclerView`，其直接父容器也非 RelativeLayout。本轮检查过的 GroupBar 全局入口加门候选已经撤回，不能把它作为该截图根因。
4. `BaseConversationUI.access$100` 是打开真实聊天后的准备入口，不是初始折叠列表构造入口。它会把原 root、ImageView 与真实聊天重挂到 `HomeUI$FitSystemWindowLayoutView`。
5. 原生外层 `ActionBarContainer` 的 id 是 **`ei/0x7f0a00d4`**，不是 `ez/0x7f0a00eb`。本补丁用已验证的 `ei` 和精确类名识别目标。
6. `HomeUI.f()` 的 attach 回调先执行 `HomeUI.s(activity, bar)` 再请求 Insets；Insets 回调再次调用 `s()` 并原样返回 incoming Insets。`s()` 只判断当前屏幕 Y 是否为零，然后将状态栏高度**赋值**给 bar 的 `topMargin`，不是累加。
7. 原生 `ActionBarOverlayLayout.onLayout()` 的确定公式是 `bar.top = parent.paddingTop + bar.topMargin`。因此，父层已因窗口 fit/重挂处在状态栏安全边界时，bar 自身再保留一个相同状态栏 margin，几何上会形成第二份顶部间距。
8. 原生 HomeUI 门是 SDK≥34 且 `RepairerConfigFixEdgeToEdgeForApi35` 配置开启，不是简单的 SDK≥35 或 targetSdk 检查。本补丁不篡改该配置，也不按回调次数去重。

以上证明原生写入链和重复几何机制可达；截图没有提供同帧 View 实例，不能据此宣称某个原生回调是设备现象的唯一原因。补丁在设备端以实际几何条件决定是否处理。

## 本次生产修复

新增独立 [FoldedHeaderFeature](<../app/src/main/java/t/mma/hooks/items/foldedheader/FoldedHeaderFeature.kt>)，由 [FeatureRegistry](<../app/src/main/java/t/mma/hooks/core/FeatureRegistry.kt>) 注册；不依赖背景图片、悬浮标题或自定义分组开关。

仅 `com.tencent.mm`、8.0.78/3180、API≥30 安装 Hook；运行时接收对象必须精确为原生 ConvBox Activity。由 [FoldedHeaderRuntime](<../app/src/main/java/t/mma/hooks/items/foldedheader/FoldedHeaderRuntime.kt>) 查找同一 decor 内唯一的原生 `ei:ActionBarContainer`、直接父 `ActionBarOverlayLayout`，并确认普通 `odk:ListView`/LinearLayout 折叠列表。

[生产几何判据](<../app/src/main/java/t/mma/hooks/items/foldedheader/FoldedHeaderGeometry.kt>) 同时要求：

```text
实时 status inset > 0
当前 bar.topMargin == 实时 status inset
当前 bar.top == parent.paddingTop + bar.topMargin  # 已完成布局，排除旧 bounds
abs(parent.windowY + parent.paddingTop - 实时 status inset) <= 1px
```

满足时，仅去掉这份重复的 `bar.topMargin`，得到父层原有的安全边界；没有固定 129/140px、负 translation、列表 padding、窗口 flags、标题重挂或改变聊天消息布局。

- 同一窗口的 `getLocationInWindow` 与 decor Insets 计算，排除非零 decor 原点、transform、scroll、动画和待布局状态。
- 缺失 Insets 暂停处理，存在的零 Insets 不回退到历史正数。
- 两个原生策略入口与四个 Activity 生命周期 Member 必须全部解析并成功安装，才启用几何写入；任一失败撤销全部 Hook 并保持原生。
- 原生 margin 写入由已确认的 `HomeUI.s` 撤销模块快照；新的 `ActionBarOverlayLayout.fitSystemWindows` 策略也优先保留，包括 incoming top=0 且无需实际 setter 的情况。布局参数替换、Insets epoch 改变和外部非零改写同样优先保留宿主值。
- 若同一 inset 下父层后来停止提供顶部空间、且没有新的原生 fit 策略取得优先权，恢复本次托管的原生 margin。退出/销毁只回放仍匹配的本次快照，随后解绑监听。
- 搜索显式节点上限 96，最多 8 次首次发现尝试；不遍历会话行、RecyclerView 或真实聊天消息树。后续只读已解析节点。
- margin 修改导致重新布局时最多取消两次 preDraw，稳定帧不重复 setter；打开真实聊天和退出动画时暂停。

## 回归与正式构建

专项 [生产 Kotlin 回归](<../scripts/test_folded_header_margin.py>) 执行完整几何、所有权和生命周期代码；[Android SDK 编译](<../scripts/check_folded_header_sdk.py>) 编译全部三个生产类，Android API 使用真实 API 36，仅项目服务为桩。

两项专项测试已接入[正式构建工作流](<../.github/workflows/android-single.yml>)和[布局验证工作流](<../.github/workflows/android-verify.yml>)，在 APK 编译前运行。既有 BaseConversationUI 窗口所有权、悬浮标题、引用提示及语音生产代码保持原样。

本轮已执行：专项完整生产回归 **3284 条断言通过**，三个生产类的真实 Android 36 SDK 编译通过；已有 `test_native_conversation_window_scope.py`、`check_floating_header_presentation_static.py`、`check_chat_new_message_position_static.py` 也全部通过，共五项专项/相关回归。两项新测试与三项已有测试均 exit=0，执行期间生产源码未变化。独立复核发现的必需 writer Hook 原子启用缺口已修复，最终无剩余 P0/P1。

正式构建提交/run 链接在最终交付记录中列出；JVM/SDK 编译不等同于微信设备视觉验收。本机未运行 Gradle 或 APK 构建/安装。

## 设备验收

安装本轮正式包后重启微信，保持原有背景配置：

1. 首次进入“折叠的聊天”，标题应贴近状态栏下方，列表首行位于标题下方。
2. 打开其中聊天再正常返回、侧滑返回、侧滑取消；重复进入、后台恢复和方向切换，无累计偏移。
3. 分别切换背景与悬浮标题，确认兼容修复独立于这两个开关。
4. Hchat 开启运行日志、清空并重启后复现，导出 `[Hchat:FoldedHeader]`；日志记录 instance、实时 statusTop、自然父原点、barTop 与 margin 修正，最多四条/实例，无会话名或消息内容。
5. 几何条件未命中时保持原生。结合现有 `[Hchat:NativeConversationWindow]` 的同实例 visible/close/return 记录区分其它父坐标、窗口 Insets 与 overlay 情形；不凭截图数值扩大补偿范围。
