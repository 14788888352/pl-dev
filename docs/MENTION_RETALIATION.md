# 恶意艾特反击

## 使用

入口：**Hchat → 实用 → 增强 → 恶意艾特反击**。默认关闭，开启后监听后续新消息。

- **固定回复内容**：自行填写，点击“保存设置”；空内容恢复“收到，请直接说事。”。
- **启用 AI 回复**：支持独立 OpenAI 兼容 API 地址、密钥、模型与提示词。仅开启后显示相关输入框；密钥可留空，适配本地服务。生成失败或返回空正文时使用固定回复。
- **隐藏艾特**：每条本功能回复携带原发送人的真实艾特名单，但不额外拼接可见的“@昵称”。关闭时发送普通可见艾特。只作用本功能回复，不修改手动消息，不开启或修改全局隐藏艾特。
- **排除群聊**：所选群内完全跳过。
- **排除好友**：忽略所选好友在各个群内的艾特。复用已有好友/群聊多选页，保存后手动返回。

开关与排除名单立即保存；内容和 AI 文本配置通过“保存设置”提交。搜索、新功能和已开启功能聚合复用现有 Provider。

## 触发与发送

1. 只消费公共 `WeChatApis.message().observe()`，不另装消息数据库或 AddMsg Hook。观察器在 PB 可用时使用 PB 入站；数据库仅在 PB 不可用时补偿新增入站记录。
2. 仅群聊、入站、服务器 ID 有效、时间有效且属于启用后的新消息参与处理；本功能运行时无常驻轮询、历史扫描或重复发送定时器。
3. 使用 `WeChatMessage.msgSource` 原字段和 `classifyAtMention` 判断明确艾特本人，不使用正文兜底提取。正文里单独输入“@昵称”、艾特其他人、艾特全体、公告以及引用内容内部的旧艾特均跳过。由于公共 PB 解析存在把正文 XML 提升为 source 的兼容行为，普通文本正文含 `<msgsource>`（包括转义形态）时也跳过，避免手打 XML 触发。
4. 当前账号由公共账号 API 的 `getSelfProfileField(FIELD_WXID)` 实时读取，避免使用缓存账号发送。观察回调将消息绑定到接收当时的实时账号，替代共享观察器的缓存身份；入队后再次校验该账号，换号后的新消息可以工作，旧队列不跨账号发送。账号未就绪、发送者缺失或为本人时跳过。
5. 每个有效触发仅回复原会话，并仅艾特该条消息的原发送人。固定文本直接进入后台发送；AI 模式在有界单工作线程中完成请求后再发送。
6. 发送前复核主开关、完整配置快照、当前账号、消息有效时间及运行代际；生成期间停用或修改配置时丢弃旧结果。
7. 同账号/群/服务器 ID 的触发在发送前同步持久化占位，失败或结果不确定时保持占位，不重发。对同一群同一发送人最短三秒响应一次，首条立即；间隔内跳过的触发也占位，之后重复通知不会补发。

新消息时间换算兼容秒与毫秒，启用边界容许一秒精度误差，并要求消息时间在当前时间前后五分钟内。运行队列最多 32 项，满载跳过，不阻塞宿主消息回调。去重库最多保留 4096 个十分钟内的触发身份；达到上限时停止接受新触发，而非淘汰仍有效的身份导致重放。超期身份在后续占位时清理。

## AI 接口

使用独立无历史的 OpenAI Chat Completions 请求，不共享“引用问AI”或“自动回复”的密钥、会话或启用状态。

- 根地址自动补 `/v1/chat/completions`。
- `/v1` 或其它自定义路径前缀补 `/chat/completions`。
- 已含完整 `/chat/completions` 的地址直接使用。
- HTTP(S) URL 不接受 userinfo、query 或 fragment；密钥走可选 Bearer 请求头。
- 请求包含 system 提示词、当前触发消息 user 正文、模型、`stream=false` 和 `max_tokens=600`。
- 输入限制 8000 字符，回复限制 2000 字符，响应体限制 1 MiB，总请求超时 30 秒。
- 不自动重试 HTTP 请求，不跟随重定向；停用取消本运行实例的请求。
- 支持 `choices[0].message.content` 字符串或 text 分段数组；空结果回退固定回复。
- 日志只记录本地固定失败原因和异常类型，不输出密钥、远程响应正文或请求 URL。

## 生命周期与配置

Feature 在主进程通过 `PreferenceRuntimeOwner` 按开关创建独立资源域，通过 `DexInstallScheduler.Stage.WARMUP` 等待公共 API。关闭时取消安装 ticket、取消订阅、清空等待队列并取消 AI；已进入宿主发送边界的提交不作中断或补发。重新开启创建新的运行实例。

用户配置：`Hchat_mention_retaliation_config`，通过 `HchatStorage.preferences` 自动纳入统一配置备份。字段与页面交互详见 [UI 说明](MENTION_RETALIATION_UI.md)。

运行去重：`Hchat_mention_retaliation_seen`，通过 `runtimePreferences` 登记，显式排除备份。名单使用两个独立 StringSet，保留旧设置和其它功能原值。

## 验证命令

无需 Gradle：

```sh
python scripts/test_mention_retaliation_runtime.py
python scripts/test_mention_retaliation_ui.py
python scripts/test_mention_retaliation_lifecycle.py
python scripts/check_mention_retaliation_sdk.py --offline
```

引擎回归编译完整真实 Engine、Config 和公共消息模型，注入时钟、AI、去重存储和发送端；UI 回归使用真实页面、Settings、Storage、Backup 和注册/聚合逻辑，外围 Android/Compose 为测试替身。SDK 检查使用真实 Android/Compose/Miuix/OkHttp 依赖及明确的项目服务 ABI 桩，AI 客户端 fixture 只访问本机 loopback 测试服务。

这些验证不代替微信实机的消息接收、通知投递与页面视觉验收；此功能复用已有公共发送及观察接口，没有新增微信内部定位或声称新的版本横向验证结果。

账号绑定锚定在同步观察回调进入本功能时，不是原始网络传输账号证明。共享观察器没有可信的独立传输账号字段；已在回调前迟到、且同时艾特两个账号的旧事件无法在本功能内进一步区分。普通文本包含 `<msgsource>` 的保守过滤也会跳过确实艾特本人但正文正在讨论该 XML 的消息。
