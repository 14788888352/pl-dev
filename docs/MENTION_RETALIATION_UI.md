# 恶意艾特反击：设置 UI 与入口

## 入口与页面

- Feature ID：`mention_retaliation`。
- Feature：`t.mma.hooks.items.mentionretaliation.MentionRetaliationFeature`，在 `FeatureRegistry.kt` 单次注册。
- `MentionRetaliationSettingsProvider` 属于 `CATEGORY_ENHANCE`，复用既有“增强”分组；原增强功能及“聊天分组 / 其他增强功能”布局保持原样。
- 详情路由位于 `MiuixSettingsPagePart03.kt`，实际设置集中在独立的 `MentionRetaliationMiuixPage.kt`。
- Provider 同时接入既有新功能聚合、全局搜索和已开启聚合；搜索覆盖固定回复、AI 地址/密钥/模型/提示词、隐藏艾特和两类排除名单。

## 设置交互

主开关默认关闭，关闭时仅显示开关和返回入口；打开后显示回复、运行设置及排除名单。

| 设置 | 保存行为 |
| --- | --- |
| 主开关、AI 开关、隐藏艾特 | 独立提交并立即生效；保存失败时保留当前界面开关状态 |
| 固定回复内容 | 点击“保存设置”提交；留空恢复 `收到，请直接说事。` |
| AI URL、密钥、模型、提示词 | 四项独立配置，随“保存设置”提交；仅 AI 开启时显示 |
| API 密钥显示 | 仅本页显示状态，默认遮罩；关闭 AI 或主开关后恢复遮罩，不存储此显示状态 |
| 排除群聊、排除好友 | 分别复用 `ContactPickerMode.GROUPS` / `FRIENDS`，多选并显式保存；保存后仍停留选择器，手动返回设置页 |

固定回复同时作为 AI 关闭或生成失败时的回复内容。
AI 使用 OpenAI 兼容接口，URL 支持 HTTP(S) 根地址、已有 `/v1`、自定义版本路径或完整 `/chat/completions`；保存时校验 URL 和模型，密钥可留空以兼容本地服务，拒绝 userinfo、query 和 fragment。
空提示词保存时恢复约定默认值。

隐藏艾特只存储本功能的 `hidden_at`，页面不访问全局隐藏艾特配置，手动发送消息保持原样。

排除好友用于忽略所选好友在群内触发的艾特，不是私聊自动回复开关。
选择器候选完全复用现有好友/群聊数据范围，不额外列出陌生群成员，也不提供手填 ID 输入框。
现有选择器负责初始已选项置顶、搜索/筛选范围全选及标签解析；页面只接收确认后的真实联系人 ID。
两个名单使用独立 `StringSet`，保存空集合表示清空相应排除名单。
进入选择器前的主页面 `LazyListState` 保留在路由外部，返回时恢复原滚动位置；二级页面复用 `SettingsRouteTransition` 动画。

## 配置约定

统一通过 `HchatStorage.preferences(context, MentionRetaliationSettings.PREFS)` 读写。
配置库为 `Hchat_mention_retaliation_config`，共 **10** 个持久化键：

- Boolean：`enable`、`ai_enable`、`hidden_at`。
- String：`reply_text`、`ai_base_url`、`ai_api_key`、`ai_model`、`ai_prompt`。
- StringSet：`excluded_groups`、`excluded_friends`。

`DEFAULT_REPLY_TEXT` 和 `DEFAULT_AI_PROMPT` 是默认常量，不是额外存储键。
普通配置由既有 `HchatStorage` 自动发现并进入统一配置备份，不增加运行缓存或全局设置副本。
运行时与 UI 共用 StringSet、AI URL 形式以及空密钥语义；完整触发、去重、AI 与生命周期说明见 [恶意艾特反击](MENTION_RETALIATION.md)。

## 验证

执行独立 UI 回归（无需 Gradle）：

```powershell
python scripts/test_mention_retaliation_ui.py
```

离线执行需已有 JDK、Kotlin 编译库以及 `org.json:json:20240303` JAR；脚本使用现有工具链发现逻辑，`JSON_JAR` 可指定本地 JSON 依赖。
只读静态接线检查：

```powershell
python scripts/test_mention_retaliation_ui.py --static-only
```

覆盖范围：

- 真实独立页面、Settings、HchatStorage、HchatConfigBackup 与注册/聚合源码的 JVM 编译执行。
- 主开关关闭隐藏、AI 条件显示、默认值、独立字段、URL/模型校验、密钥遮罩、失败保存、开关即时提交。
- 联系人选择器请求模式、已选恢复、显式保存与手动返回、取消未保存选择、空集合、主页面滚动状态对象保留。
- 真实配置备份启用/禁用 ZIP 往返、10 个键及两类 StringSet、运行缓存排除、全局隐藏艾特配置保持。
- 静态检查单次 Feature 注册、增强分组、子项搜索、详情路由，以及真实共享 ContactPicker 的已选置顶/范围全选/真实 ID 确认语义。
- 测试前后生产源码 SHA256 一致。

JVM UI 测试使用 Compose/Android 外围桩，不等同 Android 真机视觉、动画和触摸验收；页面的真实 Compose/Miuix/Android API 编译由独立 SDK 检查负责。
