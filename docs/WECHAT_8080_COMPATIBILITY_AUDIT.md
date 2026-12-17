# 微信 8.0.78/8.0.80 兼容性审计与分类（静态/APK/JVM 证据）

> 范围：当前共享工作区 `app/src/main/java/t/mma` 的主 `FeatureRegistry` 注册项及其入口实现。此处记录静态源码、两份 APK ABI 和 JVM/SDK 定向回归证据，不表示 8.0.80 设备实测通过。注册表共有 117 个 `.register(...)` 对象；含设置入口与公共 API 服务两个基础项，因此不是 120 个用户 Feature。类别按代码证据标记：**本地**=不依赖微信内部入口的工具逻辑；**设置/API**=配置入口或 API 服务；**双版 ABI**=源码为 8.0.78/3180 与 8.0.80/3220 提供精确选择并验证结构，分类仅覆盖该行注明的已确认子路径；**需80 profile**=仍有明确旧版门控、探测后 fail-closed 或缺少 8.0.80 ABI 的子路径；**未核实**=没有充分版本证据，不能由“无版本判断”推成兼容。
>
> 表中 Runtime 是注册 Feature 源码直接构造/委派的 Runtime；标注“本类”表示 Hook/逻辑写在 Feature 实现或下游功能对象中，未在注册类看到单独 `*Runtime` 实例。Runtime 列不是对该 Runtime 所有间接调用的穷举。Feature ID 为实现类返回的字面值或符号引用；`ID` 表示实现类常量，名称见同一行。

## 证据总览

- 主入口：[FeatureRegistry.kt:113–237](../app/src/main/java/t/mma/hooks/core/FeatureRegistry.kt)；调用点：[ModuleEntry.java:482–484](../app/src/main/java/t/mma/ModuleEntry.java)。
- 安装统计盲区：[FeatureManager.kt:64–79](../app/src/main/java/t/mma/hooks/core/FeatureManager.kt)：`feature.install()` 正常返回即记录为 installed 并发出 `FeatureInstalled`；若 Runtime 内部捕获异常、返回 false 或版本分支静默早退，FeatureManager 不一定知道 Hook 实际未命中。
- 版本 API：[WeChatVersionApi.java:67–109](../app/src/main/java/t/mma/hooks/api/runtime/WeChatVersionApi.java)；DexKit 结果隔离和指纹规则：[AGENTS.md:1015–1016](../AGENTS.md)。这些公共能力提供定位/缓存机制，不单独构成 8.0.80 功能证据。
- 已补齐的双版 ABI 子路径：折叠标题 writer/profile [FoldedHeaderHostProfile.kt](../app/src/main/java/t/mma/hooks/items/foldedheader/FoldedHeaderHostProfile.kt)、[WECHAT_8078_8080_CHAT_UI_PROFILES.md](WECHAT_8078_8080_CHAT_UI_PROFILES.md)；聊天引用提示与浮动标题胶囊资源 profile 同见该证据文档；图库自动合并 [AutoMergeRuntime.kt](../app/src/main/java/t/mma/hooks/items/automerge/AutoMergeRuntime.kt)、[AUTO_MERGE.md](AUTO_MERGE.md)；消息菜单网格 profile [MessageMenuGridRuntime.kt](../app/src/main/java/t/mma/hooks/items/messagemenuextension/MessageMenuGridRuntime.kt)；朋友圈卡片模式 [MomentsCardFeature.kt](../app/src/main/java/t/mma/hooks/items/moments/MomentsCardFeature.kt)；安全消息表情/图片/视频来源链 [SendSecureMessageFeature.kt](../app/src/main/java/t/mma/hooks/items/securemessage/SendSecureMessageFeature.kt)、[AT_8080_EVIDENCE.md](AT_8080_EVIDENCE.md)；语音转文字 [VoiceToTextFeature.kt](../app/src/main/java/t/mma/hooks/items/voicetotext/VoiceToTextFeature.kt)、[VOICE_TO_TEXT.md](VOICE_TO_TEXT.md)；首页侧边栏启动 ABI 门 [HOME_SIDE_PANEL_8080.md](HOME_SIDE_PANEL_8080.md)；步数倍增构造器 Hook [StepMultiplierFeature.kt](../app/src/main/java/t/mma/hooks/items/stepmultiplier/StepMultiplierFeature.kt)。各项只声称经 profile/fixture 验证的特定入口，不等同完整 Feature 的实机验收。
- 仍旧限版或 fail-closed 的明确子路径：背景美化两个子 Hook [BackgroundBeautyFeature.kt:632–653、726–733](../app/src/main/java/t/mma/hooks/items/backgroundbeauty/BackgroundBeautyFeature.kt)；群横栏 8.0.80 probe-only、查询与增量成员过滤链未闭合 [GroupBarRuntime.kt](../app/src/main/java/t/mma/hooks/items/groupbar/GroupBarRuntime.kt)；隐藏艾特/表情艾特依赖 8.0.78-only 的 `OutgoingAtMessageHook` 和旧请求链 [OutgoingAtMessageHook.kt](../app/src/main/java/t/mma/hooks/api/message/OutgoingAtMessageHook.kt)、[EmojiAtLocator.kt](../app/src/main/java/t/mma/hooks/items/emojiat/EmojiAtLocator.kt)；完整 AppMsg `MsgSource` 发送 API 单独已支持 M/O 双版入口，见 [AT_8080_EVIDENCE.md](AT_8080_EVIDENCE.md)，但这不解除上述艾特 Feature 的旧 ABI 门；群资料进群时间网络恢复仅 78，80 协议回包字段未闭合 [ProfileGroupAbi.kt](../app/src/main/java/t/mma/hooks/items/profileid/ProfileGroupAbi.kt)。这些限制针对子路径，不代表父 Feature 的所有其他能力失效。
- 定向回归脚本：自动合并 `test_auto_merge.py`/`test_auto_merge_80.py`，语音 `test_voice_to_text.py`，安全消息 `test_secure_message_owner.py`，消息菜单 `test_message_menu_native_container.py`，朋友圈卡片 `test_moments_card.py`，首页侧栏 `test_home_side_panel_8080.py`，聊天资源与位置 `check_wechat_8078_8080_chat_ui_profiles.py`，兼容矩阵覆盖 `check_wechat_8080_compatibility_matrix.py`。这些是源码/JVM/SDK 桩或静态检查，不是微信进程实测。
- 当前仍无证据的广域风险：朋友圈/SNS 其他功能入口、聊天行与消息菜单的其他模块、群资料其他 ABI、步数后续上传/服务器结果，以及其他 Feature 的 80 混淆类/资源/生命周期，仍按下表维持“未核实”或注明的局部边界。

## 117 项注册映射

源码路径前缀：`app/src/main/java/t/mma/`。类别只反映当前静态证据；**未核实**项需逐功能确认宿主调用链、混淆类/成员、资源和 UI 状态，不表示其必然故障。

| # / Feature ID | 名称 | 注册类 → 直接 Runtime/入口 | 8.0.80 分类与风险 |
|---|---|---|---|
| 1 `ID` | 设置入口 | `hooks/items/settings/SettingsFeature` → 设置注册本身 | 设置/API；模块 UI，不据此推断宿主 Hook |
| 2 — | 公共 WeChat API 服务 | `hooks/api/core/WechatApiFeature` → API services | 设置/API + 双版 ABI 子路径；AppMsg 显式 MsgSource 入口 fixture 验证 78 `k0.M(dx0.r,…)` 与 80 `k0.O(xx0.r,…)`，来源写 p12；其它公共 API 仍按各自宿主路径核验 |
| 3 `native_folded_header_fix` | 原生折叠聊天标题兼容 | `hooks/items/foldedheader/FoldedHeaderFeature` → `FoldedHeaderRuntime` | 双版 ABI；78 使用 `HomeUI.s(Activity,View)`，80 使用 `HomeUI.v(Activity,View)`，未知版本关闭 |
| 4 `ID` | 沉浸式背景 | `hooks/items/backgroundbeauty/BackgroundBeautyFeature` → `BackgroundBeautyRuntime` | 需80 profile（子路径）；发现页/下拉绘制补丁仅 78，其它行为需另核 ABI |
| 5 `ID` | 隐藏条目 | `hooks/items/backgroundbeauty/MeEntryVisibilityFeature` → `MeEntryVisibilityRuntime`、`ExtraEntryVisibilityRuntime` | 双版 ABI；我页与额外入口分别使用双版 profile |
| 6 `ID` | 聊天工具栏 | `hooks/items/chattoolbar/ChatToolbarFeature` → `ChatToolbarRuntime` | 双版 ABI（引用提示子功能）；78/80 均校验 `ChattingUILayout` 与 `bki/ssr/bm2`，其它工具栏能力未核实 |
| 7 `ID` | 首页侧边栏 | `hooks/items/homesidepanel/HomeSidePanelFeature` → `HomeSidePanelRuntime` | 双版 ABI profile；安装前校验 78 `MainUI.x:r`/`n:v5` 与 80 `MainUI.w:r`/`n:b6`，实际 LauncherUI/View 树挂载仍未实机验收 |
| 8 `ID` | 首页扩展 | `hooks/items/homeextension/HomeExtensionFeature` → `HomeExtensionRuntime` | 未核实；需检查首页宿主定位 |
| 9 `ID` | 步数倍增 | `hooks/items/stepmultiplier/StepMultiplierFeature` → 本类构造器 Hook | 双版 ABI（限 `sport.model.j` 构造器 Hook）；78/80 精确版本门、七参签名和第 5 参数有合成回归；运动 protobuf 后续处理、服务端采用值与真实计步结果未核实 |
| 10 `ID` | 自动缓存 | `hooks/items/autocache/AutoCacheFeature` → `AutoCacheRuntime`、`NativeMediaCache` | 双版 ABI（附件初始化/VFS）；图像/视频其它入口仍需各自核验 |
| 11 `ID` | 莫奈引擎模块生成器 | `hooks/items/monetgenerator/MonetModuleGeneratorFeature` → 本地生成/设置逻辑 | 本地工具；产物生成不等于在微信中的主题资源已验证 |
| 12 `SecureMessageSettings.ANTI_ID` | 反安全消息 | `hooks/items/securemessage/AntiSecureMessageFeature` → `AntiSecureMessageRuntime` | 未核实；需要安全消息与消息解析宿主 ABI |
| 13 `SecureMessageSettings.SEND_ID` | 安全消息 | `hooks/items/securemessage/SendSecureMessageFeature` → `SendSecureMessageRuntime` | 双版 ABI（已核实 80 表情 `aw1.d1/f9/j82.y/gd5.c37/gd5.el0`、图片 `gd5.o37`、视频 `gd5.a47`；其它安全消息链路仍未核实） |
| 14 `ID` | 上传透明头像 | `hooks/items/transparentavatar/UploadTransparentAvatarFeature` → `UploadTransparentAvatarRuntime` | 未核实；涉及微信头像上传入口 |
| 15 `ID` | 特殊消息 | `hooks/items/specialmessage/SpecialMessageFeature` → 本类实现 | 未核实；涉及消息对象/协议 |
| 16 `ID` | 隐藏艾特 | `hooks/items/hiddenat/HiddenAtFeature` → `HiddenAtRuntime`、`HiddenAtComposerRuntime` | 需80 profile；生命周期与本地文本载体有回归，但公共 `OutgoingAtMessageHook`、`vu1.d1` source 和 `k0.U` 路由仍仅 78，80 发送子链未开 |
| 17 `ID` | 表情艾特 | `hooks/items/emojiat/EmojiAtFeature` → `EmojiAtRuntime` | 需80 profile；队列/原生参数透传/清理有回归，但定位仍依赖 78-only 公共入口和 `pc5.kk0/op` 请求项 |
| 18 `ID` | 悬浮快捷菜单 | `hooks/items/floatingshortcut/FloatingShortcutFeature` → `FloatingShortcutRuntime` | 未核实；覆盖宿主 Activity 和窗口生命周期 |
| 19 `ID` | 悬浮标题栏 | `hooks/items/floatingchat/FloatingChatHeaderFeature` → 胶囊/标题运行逻辑 | 双版 ABI（胶囊资源 profile）；78/80 均动态解析资源并进入三段式 presentation，未知版本回退，真实点击/视觉仍未实机验收 |
| 20 `ID` | 群员性别好友统计 | `hooks/items/floatingchat/GroupMemberStatisticsFeature` → 标题胶囊表面 | 未核实；胶囊资源挂载复用 #19 双版 profile，但 8.0.80 群成员统计 Contacts API 语义与真实页面展示未单独验证 |
| 21 `ID` | 自定义底栏 | `hooks/items/custombottombar/CustomBottomBarFeature` → `CustomBottomBarRuntime` | 未核实；依赖微信底栏结构、资源和页面生命周期 |
| 22 `DynamicBadgeSettings.ID` | 动态角标 | `hooks/items/dynamicbadge/DynamicBadgeFeature` → `DynamicBadgeRuntime` | 未核实；依赖消息行/未读视图绑定 |
| 23 `ID` | 圆角头像 | `hooks/items/roundavatar/RoundAvatarFeature` → `RoundAvatarRuntime` | 未核实；头像 View/绑定入口需检查 |
| 24 `ID` | 自定义头像 | `hooks/items/customfriendavatar/CustomFriendAvatarFeature` → `CustomFriendAvatarRuntime` | 未核实；依赖联系人/聊天头像绑定 |
| 25 `ID` | 实名尾字 | `hooks/items/realtail/RealNameTailFeature` → Feature 内 Hook/头像标题链 | 未核实；群昵称 holder 和联系人数据有宿主依赖 |
| 26 `ID` | 群员头衔 | `hooks/items/membertitle/MemberTitleFeature` → Feature 内 Hook | 未核实；群消息昵称绑定依赖宿主 holder/字段 |
| 27 `NicknameWidthSettings.ID` | 昵称宽度 | `hooks/items/nicknamewidth/NicknameWidthFeature` → `NicknameWidthRuntime` | 双版 ABI；78/80 各自聊天类、消息类 profile |
| 28 `AutoRedPacketFeature.ID` | 自动抢红包 | `hooks/items/payment/core/AutoRedPacketFeature` → `RedPacketRuntime` | 未核实；红包业务服务/回调属宿主结构 |
| 29 `ID` | 平板模式 | `hooks/items/tablet/WeChatTabletFeature` → Feature 内 Hook | 未核实；设备检测与登录按钮定位依赖宿主方法 |
| 30 `ID` | 自动收款 | `hooks/items/payment/transfer/AutoTransferFeature` → Feature 内支付流程 | 未核实；转账 scene/服务构造与版本方法差异需检查 |
| 31 `ID` | 伪造零钱 | `hooks/items/payment/fakebalance/FakeWalletBalanceFeature` → Feature 内 Hook | 未核实；钱包余额 UI/业务对象依赖宿主 |
| 32 `ID` | 防撤回 | `hooks/items/antirecall/AntiRecallFeature` → Feature 内 Hook | 未核实；消息存储写入/查询入口可能变化 |
| 33 `ID` | 多选撤回 | `hooks/items/multirecall/MultiRecallFeature` → `MultiRecallRuntime` | 未核实；多选菜单、消息对象和原生退出入口依赖宿主 |
| 34 `ID` | 屏蔽热更新 | `hooks/items/hotupdate/DisableHotUpdateFeature` → Feature 内 Hook/DexKit | 未核实；热更新入口需核验 |
| 35 `ID` | 资料页显示 | `hooks/items/profileid/ProfileIdFeature` → Feature 内 Hook；群进群时间另有 recovery | 需80 profile（共享资料头生命周期已修复；群进群时间恢复与建群观察仍只开放 78，80 `tn.x/tn.p` 响应字段未闭合） |
| 36 `ID` | 隐藏长按菜单 | `hooks/items/hidemenu/HideChatMenuFeature` → `HideChatMenuRuntime` | 未核实；菜单构造/点击分发需宿主定位 |
| 37 `MessageMenuExtensionSettings.ID` | 消息菜单扩展 | `hooks/items/messagemenuextension/MessageMenuExtensionFeature` → `MessageMenuGridRuntime` | 双版 ABI（网格子功能）；78 `eu5.s0/kj5.f5` 与 80 `zu5.s0/ak5.e5`、行 ID、回滚/清理均有合成回归，其他菜单扩展入口未核实 |
| 38 `ID` | 快捷设置备注和标签 | `hooks/items/quickcontactedit/QuickContactEditFeature` → `QuickContactEditRuntime` | 未核实；联系人详情/编辑入口需宿主定位 |
| 39 `ID` | 快捷设置群聊标签 | `hooks/items/grouplabel/QuickGroupChatLabelFeature` → `QuickGroupChatLabelRuntime` | 未核实；群标签/菜单入口需宿主定位 |
| 40 `ID` | 快捷查看朋友圈 | `hooks/items/quickmoments/QuickMomentsFeature` → `QuickMomentsMenuRuntime` | 未核实；联系人菜单和 SNS 页面入口需核验 |
| 41 `ID` | 快捷已读 | `hooks/items/quickread/QuickMarkReadFeature` → `QuickMarkReadDragController` / read service | 未核实；未读视图/消息存储宿主依赖 |
| 42 `ID` | 快捷终止 | `hooks/items/quickterminate/QuickTerminateFeature` → 本类/快捷入口服务 | 未核实；入口 View 可本地，宿主 Activity 路由需核验 |
| 43 `ID` | 自动回复 | `hooks/items/autoreply/AutoReplyFeature` → runtime/config 调度 | 未核实；接收消息事件及发送 API 依赖宿主 |
| 44 `ID` | 消息自动转发 | `hooks/items/automessageforward/AutoMessageForwardFeature` → `AutoMessageForwardRuntime` | 未核实；消息接收/转发入口需检查 |
| 45 `ID` | 聊天分组 | `hooks/items/conversationgroup/ConversationGroupFeature` → `ConversationGroupRuntime` | 未核实；SQL/会话列表存储依赖宿主数据库 |
| 46 `GroupBarStore.ID` | 分组横栏 | `hooks/items/groupbar/GroupBarFeature` → `GroupBarRuntime` | 需80 profile；78 native `jo5.e/jo5.z` 可用，80 只完成 `ConversationRecyclerView/z5/b6/l4` ABI probe 后 fail-closed，查询和增量成员过滤链未闭合 |
| 47 `ID` | 群聊分析 | `hooks/items/conversationanalysis/ConversationAnalysisFeature` → `ConversationAnalysisMessageMenuRuntime` | 未核实；聊天菜单和消息解析依赖宿主 |
| 48 `ID` | 发送文本格式 | `hooks/items/messageaffix/MessageAffixFeature` → Feature 内消息发送 Hook | 未核实；发送入口/序列化逻辑依赖宿主 |
| 49 `ID` | 拦截正在输入上报 | `hooks/items/typingreport/TypingReportBlockFeature` → Feature 内 Hook | 未核实；typing 上报方法需核验 |
| 50 `ID` | 禁止拍一拍 | `hooks/items/patblock/PatBlockFeature` → Feature 内 Hook | 未核实；拍一拍消息/事件入口需核验 |
| 51 `ID` | 自动勾选原图 | `hooks/items/autooriginal/AutoOriginalImageFeature` → `AutoOriginalImageRuntime` | 未核实；图库 UI 状态/控件需核验 |
| 52 `ID` | 自动勾选合并 | `hooks/items/automerge/AutoMergeFeature` → `AutoMergeRuntime` | 双版 ABI profile；78 生产 Runtime 有完整 JVM 行为回归，80 精确任务类/字段/类型及版本错配有静态 ABI contract；80 完整 Runtime JVM 执行和真实选图/发送尚未验收 |
| 53 `ID` | 自动查看原图 | `hooks/items/autovieworiginal/AutoViewOriginalFeature` → `AutoViewOriginalRuntime` | 未核实；图片消息/下载 API 混合依赖 |
| 54 `ID` | 移除转发限制 | `hooks/items/forwardlimit/RemoveForwardLimitFeature` → Feature 内 Hook | 未核实；存在 versionCode 阈值分支，80 行为需核实阈值语义 |
| 55 `ID` | 去掉转发截图 | `hooks/items/screenshotforward/ScreenshotForwardFeature` → `ScreenshotForwardRuntime` | 未核实；转发页面/截屏路径依赖宿主 |
| 56 `ID` | 屏蔽艾特所有人 | `hooks/items/atallnotify/AtAllNotificationBlockFeature` → Feature 内消息/通知 Hook | 未核实；群艾特解析依赖消息结构 |
| 57 `ID` | 移除通话媒体限制 | `hooks/items/callmedialimit/CallMediaLimitFeature` → Feature 内 DexKit Hook | 未核实；通话路由/媒体入口需定位 |
| 58 `ID` | 屏蔽通话铃声 | `hooks/items/callmedialimit/CallRingtoneBlockFeature` → Feature 内 DexKit Hook | 未核实；多路通话铃声入口、CoreV2 结构需验证 |
| 59 `ID` | 自定义通知 | `hooks/items/customnotify/CustomNotificationFeature` → Feature 内通知 Hook | 未核实；通知事件/消息对象依赖宿主 |
| 60 `ID` | 关键词通知 | `hooks/items/keywordnotify/KeywordNotificationFeature` → Feature 内通知 Hook | 未核实；消息监听依赖宿主 API |
| 61 `ID` | 文字转语音播报 | `hooks/items/textspeech/TextSpeechFeature` → `TextSpeechRuntime` | 未核实；新消息观察及 TTS 服务是混合依赖 |
| 62 `ID` | 文本转语音 | `hooks/items/textvoice/TextVoiceFeature` → `TextVoiceRuntime` | 未核实；可见 UI 为模块能力，微信文本/语音发送路径需核验 |
| 63 `ID` | 僵尸粉检测 | `hooks/items/zombiecheck/ZombieCheckFeature` → `ZombieCheckRuntime` | 未核实；好友列表/验证 API/服务管理器需宿主解析 |
| 64 `ID` | 微信强保活 | `hooks/items/keepalive/WeChatKeepAliveFeature` → Feature 内生命周期 Hook | 未核实；Android 与微信进程生命周期混合 |
| 65 `ID` | 引用问 AI | `hooks/items/quoteai/QuoteAiFeature` → `QuoteAiRuntime` | 未核实；配置/网络可本地，引用消息和媒体读取依赖宿主 |
| 66 `ID` | 删除键清引用 | `hooks/items/quoteclear/QuoteDeleteClearFeature` → `QuoteDeleteClearRuntime` | 未核实；输入栏键盘/引用 UI 结构依赖宿主 |
| 67 `ID` | 滑动手势 | `hooks/items/swipequote/SwipeQuoteFeature` → Feature 内 Hook/单消息菜单定位 | 未核实；聊天页触摸和消息对象依赖宿主 |
| 68 `ID` | 音频转换 | `hooks/items/audiotransform/AudioTransformFeature` → Feature/Android 音频逻辑 | 本地工具逻辑为主；入口/微信导入导出路由待核实 |
| 69 `ID` | 伪造语音时长 | `hooks/items/fakevoiceduration/FakeVoiceDurationFeature` → `FakeVoiceDurationRuntime` | 未核实；语音消息对象和发送路径依赖宿主 |
| 70 `ID` | 会话时间样式 | `hooks/items/chattime/ChatTimeStyleFeature` → `ChatTimeStyleRuntime` | 未核实；消息行绑定/文本 View 依赖宿主 |
| 71 `ID` | 输入框提示 | `hooks/items/inputhint/InputHintFeature` → `InputHintRuntime` | 未核实；输入框/页面生命周期依赖宿主 |
| 72 `ID` | 消息气泡 | `hooks/items/messagebubble/MessageBubbleFeature` → Feature 内绘制/绑定逻辑 | 未核实；消息 holder、drawable 与资源可能漂移 |
| 73 `ID` | 消息文本颜色 | `hooks/items/messagetextcolor/MessageTextColorFeature` → Feature 内绑定 Hook | 未核实；消息文本 View/holder 依赖宿主 |
| 74 `ID` | 加密消息标记 | `hooks/items/encryptedbadge/EncryptedMessageBadgeFeature` → Feature 内消息标记逻辑 | 未核实；消息行 View 和标记状态依赖宿主 |
| 75 `ID` | 艾特高亮 | `hooks/items/mentionhighlight/MentionHighlightFeature` → `MentionHighlightRuntime` | 未核实；消息文本和艾特解析依赖宿主 |
| 76 `ID` | 艾特提醒 | `hooks/items/mentionextension/MentionNoticeFeature` → `MentionNoticeRuntime` | 未核实；艾特协议/通知路径需核验 |
| 77 `ID` | 头像提醒 | `hooks/items/mentionextension/AvatarMentionFeature` → `AvatarMentionRuntime` | 未核实；头像 View、消息发送者字段依赖宿主 |
| 78 `ID` | 首页文字颜色 | `hooks/items/hometextcolor/HomeTextColorFeature` → `HomeTextColorRuntime` | 未核实；首页 holder/tag 与颜色资源可能漂移 |
| 79 `ID` | 隐藏头像 | `hooks/items/hideavatar/HideChatAvatarFeature` → `HideChatAvatarRuntime` | 未核实；消息行/头像绑定入口依赖宿主 |
| 80 `ID` | 屏蔽消息 | `hooks/items/messageblock/MessageBlockFeature` → Feature 内过滤 Hook | 未核实；消息接收/存储结构依赖宿主 |
| 81 `ID` | 虚拟定位 | `hooks/items/fakelocation/FakeLocationFeature` → Feature 内进程 Hook | 未核实；微信定位 API 与 Android 权限共同依赖 |
| 82 `ID` | 指定骰子猜拳 | `hooks/items/gameemoji/GameEmojiFeature` → `GameEmojiRuntime` | 未核实；表情消息构造和资源需核验 |
| 83 `ID` | 兼容低版本小程序 | `hooks/items/miniprogrambaselib/FakeMiniProgramBaseLibFeature` → `MiniProgramCompatibilityRuntime` | 未核实；小程序主进程/JSAPI 路由依赖宿主 |
| 84 `ID` | 跳过小程序视频广告 | `hooks/items/miniprogramvideoad/SkipMiniProgramVideoAdsFeature` → Feature 内进程 Hook | 未核实；广告入口/子进程需核验 |
| 85 `ID` | 跳过全局小程序开屏广告 | `hooks/items/miniprogramsplashad/SkipGlobalMiniProgramSplashAdsFeature` → `SkipGlobalMiniProgramSplashAdsRuntime` | 未核实；主/子进程桥和广告方法需核验 |
| 86 `ID` | QQ 点歌 | `hooks/items/musicorder/QQMusicOrderFeature` → `QQMusicOrderRuntime` | 未核实；聊天指令及 AppMsg 发送依赖宿主 |
| 87 `ID` | 朋友圈自动点赞 | `hooks/items/moments/MomentsAutoLikeFeature` → `MomentsAutoLikeRuntime` | 未核实；共用 SNS 存储/入库观察链 |
| 88 `ID` | 朋友圈自动评论 | `hooks/items/moments/MomentsAutoCommentFeature` → `MomentsAutoCommentRuntime` | 未核实；共用 SNS 存储、评论入口及节点结构 |
| 89 `ID` | 朋友圈自动转发 | `hooks/items/moments/MomentsAutoForwardFeature` → `MomentsAutoForwardRuntime` | 未核实；共用 SNS 对象/上传定位 |
| 90 `ID` | 朋友圈自动刷新 | `hooks/items/moments/MomentsAutoRefreshFeature` → `MomentsAutoRefreshRuntime` | 未核实；朋友圈页面/刷新控件依赖宿主 |
| 91 `ID` | 朋友圈关键词屏蔽 | `hooks/items/moments/MomentsKeywordBlockFeature` → `MomentsKeywordBlockRuntime` | 未核实；含版本能力阈值，需验证 3220 上的门限语义 |
| 92 `ID` | 朋友圈过滤 | `hooks/items/moments/MomentsContactFilterFeature` → Feature 内过滤逻辑 | 未核实；SNS 对象与 adapter 依赖宿主 |
| 93 `ID` | 朋友圈底部详情 | `hooks/items/moments/MomentsBottomDetailFeature` → `MomentsBottomDetailRuntime` | 未核实；日期 View/adapter/路由依赖宿主 |
| 94 `ID` | 朋友圈卡片模式 | `hooks/items/moments/MomentsCardFeature` → `MomentsCardRuntime` | 双版 ABI profile；legacy `et/rt`→`bu/ou` 与 Improve `yk4.f2.h`→super `yk4.o2.h`、继承 `d2.getDivider()` 的层级有 DEX-shaped 回归；见 [MOMENTS_CARD_8080.md](MOMENTS_CARD_8080.md)，SNS 页面真实展示/点击仍未实机验收 |
| 95 `ID` | 朋友圈发布通知 | `hooks/items/moments/MomentsPostNotificationFeature` → `MomentsPostNotificationRuntime` | 未核实；SNS 入库事件与好友对象依赖宿主 |
| 96 `ID` | 朋友圈原图上传 | `hooks/items/moments/OriginalMomentsUploadFeature` → Feature 内上传 Hook | 未核实；图库结果/原图上传入口依赖宿主 |
| 97 `ID` | 朋友圈上传尾巴 | `hooks/items/moments/MomentsUploadTailFeature` → Feature 内 Hook/DexFinder | 未核实；上传类与参数签名需核验 |
| 98 `ID` | 朋友圈防撤回 | `hooks/items/moments/SnsAntiRecallFeature` → Feature 内 SNS 存储 Hook | 未核实；WCDB/SnsInfo 写入路径依赖宿主 |
| 99 `ID` | 朋友圈伪互动 | `hooks/items/momentsfake/MomentsFakeInteractionFeature` → `MomentsFakeInteractionRuntime` 等 | 未核实；SNS protobuf、缓存更新和菜单调用链依赖宿主 |
| 100 `ID` | 群聊标签 | `hooks/items/grouplabel/GroupChatLabelFeature` → Feature 内群标签服务 | 未核实；联系人标签 API/数据库需核验 |
| 101 `ID` | 进退群监控 | `hooks/items/groupleave/GroupLeaveMonitorFeature` → `GroupLeaveMonitorRuntime` | 未核实；群成员变更事件和页面对象依赖宿主 |
| 102 `ID` | 改名监控 | `hooks/items/grouprename/GroupRenameMonitorFeature` → `GroupRenameMonitorRuntime` | 未核实；群名变化事件/联系人存储依赖宿主 |
| 103 `ID` | 去除朋友圈广告 | `hooks/items/moments/RemoveMomentsAdsFeature` → Feature 内过滤 Hook | 未核实；广告 cell/adapter 结构依赖宿主 |
| 104 `ID` | 修改聊天记录 | `hooks/items/editmsg/EditMessageFeature` → Feature 内编辑 Hook/菜单定位 | 未核实；消息对象与存储更新方法需核验 |
| 105 `ID` | 保存表情 | `hooks/items/emojisave/EmojiSaveFeature` → `EmojiSaveRuntime` | 未核实；消息菜单/表情文件路径依赖宿主 |
| 106 `ID` | 语音面板接管 | `hooks/items/voicepreview/VoicePreviewFeature` → `VoicePreviewRuntime`、双版 clicks/menus | 双版 ABI；profile 严格 78/3180、80/3220，其它版本失败关闭 |
| 107 `ID` | 语音转文字 | `hooks/items/voicetotext/VoiceToTextFeature` → `VoiceToTextRuntime` | 双版 ABI；78 `bq/e9/vo` 与 80 `gq/f9/gp` 精确 profile、队列/SDK/JVM 回归通过；仅覆盖收到语音正常行，不含引用/灰度入口及实机识别结果 |
| 108 `ID` | 语音转发保存 | `hooks/items/voiceforward/VoiceForwardFeature` → Feature 内语音/收藏路径 | 未核实；收藏、语音路径与菜单入口依赖宿主 |
| 109 `ID` | 群发助手 | `hooks/items/selectedmessages/SelectedMessagesFeature` → Feature 内多选菜单/发送队列 | 未核实；消息类型、MassSend 与原生退出结构依赖宿主 |
| 110 `ID` | 转发 | `hooks/items/messageforward/MessageForwardFeature` → Feature 内转发逻辑 | 未核实；转发 Activity、消息载荷与 Intent 参数需核验 |
| 111 `ID` | 定时任务 | `hooks/items/scheduledtask/ScheduledTaskFeature` → `ScheduledTaskRuntime` | 未核实；任务调度本地，但消息发送依赖公共宿主 API |
| 112 `ID` | 模拟相机扫码 | `hooks/items/fakescancamera/FakeScanCameraFeature` → Feature 内相机/扫码逻辑 | 未核实；相机页面/扫码结果回传依赖宿主 |
| 113 `ID` | Protobuf | `hooks/items/protobuf/ProtobufPacketFeature` → Feature 内协议 Hook | 未核实；协议对象和编解码结构版本敏感 |
| 114 `ID` | 解除状态词长度限制 | `hooks/items/statuslimit/StatusTextLimitFeature` → Feature 内状态 Hook | 未核实；状态编辑和上传入口依赖宿主 |
| 115 `ID` | 视频号媒体下载 | `hooks/items/shortvideo/FinderMediaDownloadFeature` → Feature 内下载逻辑 | 未核实；视频号页面、媒体 URL/下载 API 需核验 |
| 116 `ID` | 分支扩展功能 | `hooks/items/hchatextra/HchatExtraFeature` → `HchatExtraRuntime` 与大量子能力 | 未核实（高风险聚合）；内部多个消息卡片/holder/resource hook 需逐子能力拆分 |
| 117 `ID` | 脚本插件 | `hooks/items/script/ScriptPluginFeature` → Feature/脚本插件执行服务 | 未核实；脚本解释器可本地运行，脚本暴露的微信 API 与宿主对象依赖 ABI |

## 优先级与限制

1. **优先检查静默失败簇：** 先追踪没有显式版本门、但 Runtime 内部只记录/吞掉定位失败的项。重点查看 FeatureManager 状态与实际 Hook 数是否分离；不能用“功能安装流程完成”作为宿主入口命中的依据。
2. **最大成片待核验簇：朋友圈/SNS。** Registry #87–#99、#103 共 13 项，共享 SNS 入库观察、存储、菜单、adapter、protobuf/上传链。源码中无 78 硬门只代表没有按版本名屏蔽，不代表 80 ABI 已验证。
3. **第二簇：聊天消息行/菜单/视觉。** 头像、昵称、艾特、消息气泡/文本颜色、菜单、转发和消息编辑类共用 holder/adapter/资源或消息对象形态；应按 80 APK 的真实调用链分组验证。
4. “需80 profile”项需要有明确 8.0.80/3220 的 descriptor、字段类型、返回类型、调用关系和资源映射后再开放。版本字面替换不构成适配。
5. 本轮已把有明确 profile、APK 证据和定向 JVM/SDK 回归的子路径更新为“双版 ABI”；没有这三类证据的行仍保持“未核实”。“未核实”不表示已经发现故障，所有分类也不替代真实微信进程和设备验收。
