# 小微接管：独立指令与后台接入状态

## 当前状态

目标仅为微信 **8.0.80 / versionCode 3220**。
已经实现独立自定义引用指令、设置事务和备份、请求级后台接口契约，以及现有 Hchat 图文审阅面板的人工发送边界。
**微信真实小微后台请求及图文回答回填仍未接通。**
生产使用 `QuoteAiNativeBackend.Unavailable`，明确显示“小微后台回答接口尚未接通，本次任务未提交”。
之前的原生半屏转交适配器和 Runtime 分支已删除；打开原生界面不属于此功能的完成条件。
其它宿主构建忽略小微模式，原有模型引用入口与长按入口保持。

## 用户可见行为

1. 主开关打开后，可选择默认关闭的“小微接管（实验）”，无需填写或校验模型连接。
2. 打开后折叠模型方案、聊天/图片关键词、连接和请求参数；取消当前页模型目录拉取及连接测试，旧回调失效。已保存配置与模型未保存草稿保留，关闭后恢复编辑。
3. 开关下方显示“小微触发指令”，默认 `#小微`；支持引用文字、图片或表情后发送 `#小微+问题或要求`、`#小微问题`、`#小微：问题`。普通引用、其它关键词、只有指令而没有正文的消息不创建任务。
4. 指令为 1–40 个连续字符，有效修改立即单独事务保存，进入既有配置备份，不读取、迁移或校验模型方案。输入草稿与生效值分离；校验/提交失败时示例仍显示旧生效指令，模式或主开关往返恢复生效值，旧输入回调失效。
5. 小微初始引用不套用外部模型的“生新图即舍弃引用”规则。即使指令写“生成图片”，也保留被引用的文本或完整图片上下文，让后台决定实际回答类型。
6. 当前没有可用的生产后端，因此任务在本地审阅面板明确失败；检查发生在创建缓存、查询原消息、准备图片/表情之前。不会打开小微半屏、构造第三方模型客户端、伪造回答或发送失败消息到会话。
7. “长按问豆包”独立保留，继续使用已保存模型方案。切换小微模式只撤销自动引用任务，不撤销长按提问。引用指令消息自身仍按微信正常流程发送。

## 已实现的请求与结果边界

- `QuoteAiNativeBackend` 是请求级接口，不是宿主 ABI 猜测封装。`available` 必须无副作用；每个请求单独创建、执行、取消和释放。
- 自动任务固定账号、会话和路由代次。A→B→A 切换推进代次，旧进度、结果与发送动作不会因切回恢复。
- 长按任务不参与小微路由代次；关闭长按子开关仍按原菜单代次撤销长按草稿与任务。
- 取消先通知当前请求，再中断 worker；取消异常被记录且不阻断面板、Future 或其它任务清理。请求 `close()` 在 worker 真正退出的 `finally` 执行，缓存租约保持到实际退出。
- 图片输入不预设图片结果：识图可以返回文字，只有实际结果包含图片才升级为图片审阅面板。`editImage` 在小微初始引用中仅描述附件来源，不证明输出必然是图片。
- 任务完成只进入 READY；只有用户点击现有“发送”才调用聊天发送器，文字可人工修改、图片必须选择已有结果文件。取消、账号变化、模式变化、旧 revision 和运行时关闭均使迟到结果失效。
- 上述边界由显式测试后端执行验证，不代表宿主回答格式或网络请求已经适配。

## 同版证据与剩余缺口

普通 APK 的 SHA-256：

```text
024c53bfc192c463d56b66a676d9133f6d5b1cdcd435601d02d4f6632a333152
```

`libaff_biz.so`（ARM64）的 SHA-256：

```text
64aaf1738369888fe979938f7c5563970c8fd150e4a35e4295e18c59b1328acb
```

仅静态读取普通 APK、18 份 DEX 和 ELF，没有运行小微真实网络请求或读取用户数据库。

| 已核实 | 不代表 |
| --- | --- |
| 图文半屏入口、PrepareLaunch 和 SubmitTurn 确实存在 | 半屏出现、RPC 返回或页面关闭就是答案完成 |
| SubmitTurn 存在 client 消息身份与实例/修订信息 | client/query 已映射到正文、最终消息或输出图片 |
| Dart FFI 存在 GetDialogueMessagesAsync、ListMessagesAsync、GetMessageBySvridAsync 的真实业务实现 | 这些包装函数可当作 Java JNI 或普通函数指针回调使用 |
| FFI 使用 Dart scope/persistent handle、生成任务 ID 和 Dispatcher/Stub；有字符串与字节数组转换 helper | 已具备完整初始化、回调所有权与请求级取消适配 |
| `DartServiceCallerApi` 的实际九个业务方法为 backup、BS contact、live shelf、debug | 类名带 ServiceCaller 就存在任意 chatbot 调用入口 |
| `i80.m1` 绑定真实 DartExecutor 并排空消息队列 | 它本身定义了新的小微提问 operation |
| `az.x` 的真实调用者使用已确认方法号，响应解码为 `chatbot.e0.d` 整数 | 通用 byte 传输就能返回小微答案 |
| `returnToChatWithQuery` 调用旧宿主 MethodChannel 并处理返回聊天导航 | 这是无界面的请求及结果回传通道 |
| sync 生产路径经具名导出与虚表分派，在 caller 绑定为 JavaImpl 时可达 JBV/KBV；`bytesArrayToList` 原样保留 byte[] | 已复原 caller 的运行时绑定、实机确实投递到 Java，或任意通知就是本次最终回答 |
| 消息列表分支包含 protobuf 序列化 `CBTMessageRecord`；另有仅 dialogue 列表分支 | 记录的全部匿名字段、角色、完成标志以及与 headless round/SID 的关系已确定 |
| 同步通知 long 由导出端 `_z_GenTaskId` 生成 | 该 long 可作为本次提问 round/client/query ID |
| 有独立小微消息存储及图片记录模型 | 普通聊天表的 msgId/msgSvrId/imgPath 就是小微输出身份 |

消息读取 wrapper 与业务虚表对应：

| 方法 | ARM64 wrapper | 虚表字节偏移 | 实现 |
| --- | --- | --- | --- |
| GetDialogueMessagesAsync | `0x176892c` | `+120` | `0x1835988` |
| ListMessagesAsync | `0x176d39c` | `+392` | `0x1832d94` |
| GetMessageBySvridAsync | `0x176d8ec` | `+408` | `0x1843bfc` |

地址仅标记精确 APK 的证据位置，生产代码没有按地址调用。
本轮材料在工作区独立 `hc-xiaowei-background-evidence`、`hc-xiaowei-answer-evidence`、`hc-xiaowei-ffi-evidence`；历史材料在 `hc-xiaowei-evidence`。
这些材料和宿主二进制不作为 APK 资源、源码依赖或用户数据提交。

实际后台接通还需要：

1. 已确认的 Java/Dart runtime 请求桥、原生资格等价检查、初始化与请求级生命周期。现有部分资格方法会懒初始化引擎或触发迁移，不可作为无副作用 `available`。
2. 本次提交 round/SID/client/query/answer/message ID 的严格关系，排除输入回显、其它会话、系统消息与工具卡片。
3. 文本增量、替换、错误及最终完成语义；不能以暂时无更新、TTS 结束、页面状态或时间相近代替。
4. 图片任务到输出资源、完整下载及可读原文件的准确归属；上传回执不是生成结果。
5. 实机验证取消、关闭、账号变化和迟到回调；不移除或销毁宿主共享观察器。

## 回归与验收边界

- `scripts/test_quote_ai_native_backend.py` 执行真实 Runtime、Trigger、TaskState 和消息模型，使用显式注入请求夹具；覆盖命令形式、引用上下文、图文审阅、人工发送、取消/异常/重生成、路由与账号代次及长按隔离。
- `scripts/test_quote_ai_xiaowei_handoff.py` 保留历史 CI 文件名，但已经改为“本地面板、不启动原生 UI”的正反对照；验证普通引用无任务、未就绪零副作用、自定义指令和图文手动发送，并检查旧生产转交入口已删除。
- `scripts/test_quote_ai_feature.py` 验证开关不重装或移除长按菜单、不重建当前运行实例，以及停用/销毁隔离。
- `scripts/test_quote_ai_xiaowei_settings.py` 执行真实设置页、事务、备份和新进程重启；覆盖默认值零写入、非法/失败草稿与生效值分离、回滚、旧回调/ABA、精确版本、原生首入零模型迁移、模型草稿保留及四请求取消。
- `scripts/test_quote_ai_sdk.py` 使用真实 Android 36 SDK 编译当前 Feature、Runtime、模型、客户端及媒体源，不编译已删除半屏适配器。
- 所有注入式回归均不执行微信真实网络或 native 库；最终 R8 产物核验也不等于设备业务验收。
- 本版不得标记为“小微真实后台问答、生图、改图已完成”。
