# 小微接管：原生入口、手动交接与自动回传边界

## 当前状态

**生产路径支持用户确认复制、在微信提问、手动回填文字、审核后发送。三个入口都不是已经验证的自动回答接口。**

在模块设置中搜索「小微接管」「问小微」「复制问题」或「回填回答」都能进入同一个「引用问 AI」设置页。先开启「引用问 AI」，再开启「小微接管」。

已完成开关、模型区折叠、模型配置保留、两种模式互斥、切换取消、实例级原生后端契约、已核实提交回执/回答元数据的有界解析器，以及仅消费已归属事件的有界文本快照收集器。原生后端的测试实现已经通过真实 Runtime 验证引用输入、取消、回填审核态与人工发送；生产仍默认 `Unavailable`，没有安装真实微信回答适配器。

原生后端不可用时，Runtime 在准备引用媒体和创建请求之前进入 `HANDOFF`。外部模型继续暂停，不向小微自动提交，不安装答案观察器，不读取最近回答、聊天历史或剪贴板。实际操作见 [引用问AI](QUOTE_AI.md)。

用户已确认账号属于小微内测，微信主页右滑可进入小微。接入应使用已经开放的宿主能力，保留微信现有资格、青少年模式及业务场景检查。用户资格不是当前未完成的原因；缺口在于回答内容接口及其请求关联尚未获得足够证据。

运行时边界复核：任务记录 wxid 观察代次；每当 Runtime 实际读取到不同账号，就递增代次并拒绝旧任务结果和账号敏感操作。当前 `WeChatAccountApi` 只查询当前资料，`WeChatLifecycleApi` 只报告 Activity 生命周期，没有可订阅的登录／退出或账号切换通知。若 A→B→A 全程没有一次 Runtime 读取观察到 B，字符串与代次都会保持原值，因此静默 ABA 仍未解决；任务仍会在可执行操作前重查当前账号，并在观察到不匹配时立即撤销，不将轮询或 Activity 生命周期冒充为可靠账号事件。

## 三个原生入口：微信 Android 8.0.80（3220）

这里区分“入口可见”“用户完成授权或提问”“生成完成且回答归属本任务”。行号 D 指该版工作区 `dexdump-80.txt`，E 指同版反编译的 `uy/e3.java`，分支方向以原始 DEX 为准。本节核查的是用户提供的三条路径，不把其他场景的 `image_edit`（21）、`weapp_pull_down_ask`（72）套到这些入口。

| 入口 | 同版证据 | 交接方式 |
| --- | --- | --- |
| 主页右滑 | D 16859602–16859621、16858842–16858866、16859084–16859101、16858560–16858593：主页 `MultiTaskChatbotUIC.X0` 在特定折叠→展开转换记录 `slide_into_xiaowei_succ`，`S7(1)` 调用 `notifyPanelEnterSource`，另有条件初始化与预加载。 | 来源通知不携带问题或回答。用户自行滑入；若离开聊天导致原 Activity 销毁，旧任务结束。 |
| 聊天输入栏「＋ → 问小微」 | D 15765817–15765856、15766538–15766602，E 346–349、462–505：逻辑工具号 10，不是固定格位。原生检查工具状态和服务，`Rj` 上报，`Vj` 用当前 Activity、会话 ID、昵称、单群类型打开 `chat` 半屏。场景为单聊/群聊 2/3，复用键为会话 ID，聊天记录授权策略为 `Required`。 | 没有问题或图片参数，调用点未传回答回调。仅应用户点击尝试展开真实「＋」，用户自行点工具、授权、粘贴并提问。 |
| 长按文字／选文「问小微」 | D 5003993–5004025、6594871–6594923、6611249–6611301、4992829–4992835、5013038–5013044：收发气泡菜单 185 和选文局部菜单 5 均走 `Xj`。E 218–236、661–904：`chat_msg_bubble` 携带会话 ID、昵称、单群类型、服务器消息号（`G0()`，非本地 ID）及一份正文或选文，授权策略为 `Required`。 | 正文会处理群前缀、引用 XML 标题等，再进入原生上行输入；不是“原消息 + 独立问题”两个参数。保留微信原有菜单和资格判断，不新增 HC 长按触发。 |

长按入口还可能复用页面：D 8695498–8695519 要求实例存活、会话 ID 和规范化内容命中缓存；此处分支不比较消息号，JADX 的条件还原存在取反差异。菜单消费成功、页面复用、滑入成功、授权或点击上报均不代表小微已回答，不能按时间、最近一条或相同文字认领结果。

### 生产交接与失效处理

- `QuoteAiChatPlus` 仅在包名、名称和版本码同时匹配 `com.tencent.mm`、`8.0.80`、`3220` 时读取该版输入栏成员。D 25416607–25416618、25417062–25417065、25422260–25422262、24076920–24076947、25412115–25412138：对当前窗口唯一可见的 `ChatFooter` 检查 `getChattingContext().c()`，核对 `getAppPanel()`、`getPanelType()` 与 `B` 所指的 `0x7f0a0f5f` 真实 `ImageButton`。已处于类型 3 或面板已显示时不点击；按钮身份、窗口、可见性、启用和监听器均匹配才派发一次点击。键盘切换可异步完成，派发成功不代表工具已显示。其他版本只检查唯一可见输入栏和公共会话信息，手动打开入口。
- `currentTalker()` 可能返回缓存，因此需要额外验证可见输入栏。打开、复制、恢复、审核和发送都检查当前任务、开关、账号、原 Activity 和会话。识别不到原输入栏时阻止操作，可退回原聊天重试；Runtime 观察到归属不匹配则撤销。收起只隐藏对话框，同一窗口的多个任务共用返回按钮容器；长按对应按钮取消，最后一个任务结束时移除容器。
- 问题由去关键词的指令初始化。只对类型 1、长度不超过 60000、去空白后不以 `<` 开头且前 64 个位置没有 `:\n` 起始的文本提供可选引用；不自动加入消息正文。仅点击复制时写剪贴板，复制失败保留面板。“仅收起”不改剪贴板。图片或表情按需在微信另选，不伪造媒体完成状态。
- `HANDOFF` 期间不显示模型等待动画、结果编辑器或发送按钮；后端进度、完成和重绘都不能接管手动任务。用户回填非空回答并审核后仅允许一次 `HANDOFF → READY`，可以继续编辑；独立点击发送才发到任务绑定的原聊天。没有原生回答监听或自动图片回填。

## 静态材料与版本边界

本轮核验同版完整 APK：包名 `com.tencent.mm`，`versionName=8.0.80`、`versionCode=3220`，文件大小 286320088 字节，包内只有 `arm64-v8a`。18 份 DEX 的 SHA-256 与此前各原始分析输入逐一相同。

包内 `libaff_biz.so` 为标准 ARM64 ELF，大小 45376432 字节，SHA-256：

```text
64aaf1738369888fe979938f7c5563970c8fd150e4a35e4295e18c59b1328acb
```

Flutter AOT 载体 `libapp.$cso.so` 的偏移 16 为标准 Zstd 帧。仅普通解压该帧后得到 80085952 字节 ARM64 ELF，SHA-256：

```text
b7aba2640e853dfe6e2970c18ea08b81b34a14a3245278eb5f2697a29e31c6df
```

普通 ZIP/Zstd 解压、标准 ELF 符号及明文元数据用于接口核查，没有执行库、解密、改写资格或抓取用户会话。静态证据不能替代真实调用与设备互操作验证；本轮没有 ARM32 或其它微信版本的对应接口验证。

## 已核实：图片与指令上行

微信现有图片编辑入口可走以下 Java 链：

```text
fi5.n0.c(uy.l8.class) -> uy.e3
  -> Mj()                      原可用状态及防嵌套检查
  -> Pj("image_edit",reuseKey)  查询原实例是否存活
  -> r24.f.a(imagePath,imageMd5,reuseKey,query,shortcuts,reportParams,alive)
  -> chatbot.b2
  -> e3.bk(activity,config,onDismiss,onPresent)
  -> h00.p / h00.n
  -> chatbot.l2.b.k(configBytes)  prepareLaunch
```

`r24.f.a` 的形参语义来自真实参数检查和调用点；不是根据混淆签名猜测。

- 新实例在 `initialUplinkInput` 中添加原图和非空 query。
- 复用实例在 `reuseUplinkInput` 中只添加本次 query；同图已有会话的前提必须由实际 reuseKey 保证。
- 空 query 分支是 reopen-only，不是自动提问。
- helper 固定 `businessId=image_edit`、`enterScene=21`，另有该场景的实验配置；主页小微入口已开放不代表图片编辑场景检查可以省略。
- 半屏展示、关闭回调及异步准备返回值均没有已证实的回答正文。该链不能单独满足“回答回填 HC”。
- Java `e3.bk` 要求存活 `Activity`；`h00.p.x` 会先排队异步准备并立即返回空 `byte[]`，真正的 `PrepareLaunch` 在 `h00.n.run` 中执行。同步返回、present/dismiss 回调都不是提交回执或答案事件。
- `CreateWithoutPresent` 仍要求宿主并创建 `headless_voice_placeholder`；它不能证明存在不经 Flutter 的图片提交链。`SubmitTurn` 还要求实例已有非空 SID，`AttachSession` 只附着已有 SID；独立 SID 创建与唯一提交所有权尚未证明。

## 已核实：原生文字轮次、ID 与取消

宿主 `up4.l0.a()` 明确以 `startTextRound` 调用：

```text
up4.q0.a(sugText,bypassDetail,reopenOnly,reuseKey) -> chatbot.l3
chatbot.j3.b.h(l3.toByteArray()) -> bytes -> chatbot.p3
```

服务名虽为 `CBTHeadlessVoiceApi`，真实消费者证明它也用于文字轮次。启动需校验 `errorCode=None` 且 `p3.d` 为非零 `roundId`；启动返回不含答案。

文字工厂固定 `businessId=weapp_pull_down_ask`、`enterScene=72`、输入类型 Text、`OnAgentDecision` 展示策略，使用 `y1/x2/w2` 构造文字项。业务场景及上下文不能任意替换成未经核实的值，也没有证据证明图片可直接填入该文字请求。

状态观察器 `n3/o3` 过滤 incoming roundId 与自身 AtomicLong，`j3.f(theSameObserver)` 注销；`j3.d(ownRoundId,reason)` 取消本轮，宿主使用 2=ExternalInterrupt、3=UIGiveUp。

结果观察器 `g3/h3` 经 `ZIDL_A0FCPZSNeB` 按 `p.v[roundId]` 查本轮，CAS 一次后移除；早到结果以 roundId 暂存。生成桥接硬转型到宿主实际实现类，不是可任意传入动态代理的普通接口。

`chatbot.e3` 最终被转换成 `h00.y0(type,roundId,errCode,errMsg,decision)`。`HalfScreenPresented` 只表示页面展示；`FunctionCallSucceeded` 也不是文字答案完成。具名 `CBTHeadlessRoundResult` 描述表已明确 tag6=`business_id`、tag7=`reuse_key`，二者不是正文、会话 ID 或图片地址。

`j3.g(ownRoundId)` 的 JNI `ZIDL_NvbKk8gPK.ZIDL_J(JJ)[B` 与 Dart `CBTHeadlessVoiceApi_GetVoiceSessionID` 调用同一业务 thunk `0x1743004`，其实际 API 名称是 GetVoiceSessionID。具体 getter `0x187c26c` 按 roundId 查询 context，返回 `context+192` 字符串；不存在时返回空字符串。

异步绑定函数 `0x187a994` 同时写入该字段和 `manager+128[同一字符串]=roundId`。下行 callback route 经 `0x18778c4` 查询完全相同的反向索引并验证 round 仍存在。因此自有有效 round 的非空 getter 结果与 callback 的非空 route 可以做精确相等匹配，不再仅凭二者都是字符串推断。

启动成功与 SID 异步绑定不是同一步；getter 暂时为空时不能接收广播。`StartVoiceInput` 拒绝空 `reuseKey`，错误发生在 round 分配前。宿主普通启动通常生成 `headless_72_sug_<millis>`，符合 reopen 条件时沿用旧 key；native 按账号、businessId 和 reuseKey 派生 instanceKey，异步启动回调按该 key 查 SID，查到已有非空 SID 时复用，缺失时走 CreateSession。

派生 instanceKey 有 hash64 压缩，原始 reuseKey 未在相同 instanceKey 下做二次消歧；时间戳 key 可同毫秒重复；候选 session 字符串也不等于已返回 SID 的全局唯一性证明。CancelVoiceInput 标记 round 并触发 generation 变化，实际清理 worker 可能等待 300 秒，只有 round/generation/instance 所有权仍匹配时才销毁 session；取消不表示 SID 立即销毁或迟到回调已排空。因而只有先证明本任务的 SID 在接收期独占绑定到 ownRound，才可把 route 用作会话级归属；它仍不替代本次 client/query/output/message ID、最终完成和 exactly-once 关联。具体创建/复用与清理分支见[第十轮会话身份核查](../../hc-xiaowei-evidence/round10-identity-links/report.md)。

## 已核实：SubmitTurn 的 Java/JNI 对应关系

半屏发送接口已经取得准确 Java 映射，不再仅有 Dart 导出名：

```text
ZIDL_YYLZF5l5tK.ZIDL_KB(long handler, byte[] instanceKey,
                      long launchRevision, byte[] finalString): byte[]

Dart SubmitTurn @0x177429c ─┐
                          ├─ shared thunk @0x173f248
JNI ZIDL_KB @0x179872c ────┘
  -> vtable +0x138 -> concrete @0x187e53c
  -> serialized CBTHalfScreenLaunchResult
```

- 第二个 long 是 `launch_revision`，不是 requestId。两个 byte[] 经 JNI 转为 `std::string`；最后一个字符串的业务含义尚未确认，不能猜成 prompt 或 protobuf。
- 这两条是调用相同 native 实现的平行包装层；Hook Java `ZIDL_KB` 不会自动捕获 Dart FFI 发起的 SubmitTurn。
- `PrepareLaunch` 对应 `ZIDL_HB`。已看到其返回实例键、修订号、复用动作和错误；不能由返回模型含 tag6 就假定每次 PrepareLaunch 都有提交消息 ID。
- SubmitTurn 实现存在填充 tag6 的正常发送和 carry/幂等分支，但还需要完整的实例/修订生命周期与实际调用资格。不能在宿主已经提交后主动再调用以获取 ID，从而重复发问。

进一步核验的生命周期约束：

- PrepareLaunch 注册会话记录并保存带 revision 的配置快照，也有宿主上传/缓存协调副作用，不是纯 DTO 工厂。新记录的真实 SID 字段初始为空；PrepareLaunch 写入的 chatId 与 SID 不在同一字段，对象返回基址也不同，不能只按数字偏移等同。
- ClaimLatestPendingLaunch 在锁内选择最大 pending revision 并将状态从 0 写为 1。SubmitTurn 则按实例选择最新快照，读取循环不筛 claimed 状态，也没有按输入 revision 精确选取配置。因此日志 `no claimed snapshot` 只表示没有可取快照，不能解释为必须先调用 Claim，输入 revision 也不是完整配置 CAS。
- 真正进入普通发送分支时，SubmitTurn 必须取得该实例的非空已附着 SID；为空返回 error=18。AttachSession 只向已有记录附着已有 SID，不创建网络会话。不能写入虚构 SID，也不能据此将 PrepareLaunch→SubmitTurn 直接当成无 Flutter 的完整发送链。
- carried 与 headless-committed 的同 revision 分支可跳过部分已发送输入，但没有证明普通并发提交及 Flutter/Java 双入口的全生命周期 exactly-once。不能为了拿回执重复调用 KB。
- 最后 string 仍命名 `unknownString`。入口没有像 key/revision 一样保存它，不足以证明所有辅助函数都未使用它；既不将其命名 prompt，也不宣称确证 unused。

### Headless SID 与 image_edit 的组合边界

静态上可以把 headless round getter 返回的 SID 写入已有 image_edit 半屏实例，但这还不是一条已证实的 HC 图文请求：StartVoiceInput 的宿主 Text 配置带有初始文字输入，本身不是“只创建 SID”的预约操作；半屏 instance/revision 与 headless round 是不同状态对象；AttachSession 只给已有实例记录写入 SID，没有证据证明它校验来源、切换提交所有权或保证该 SID 适配 image_edit。即便 SubmitTurn 通过非空 SID 检查，也仍缺本次 query/client/output/message ID 到正文、完成事件和图片结果文件的映射。该组合目前只保留静态候选，不能作为生产图文 adapter。细节见[Headless SID 路由](../../hc-xiaowei-evidence/round4-session/report.md)、[SubmitTurn 生命周期](../../hc-xiaowei-evidence/round5-image/report.md)与[文本完成身份边界](../../hc-xiaowei-evidence/round5-stream/report.md)。

提交回执字段：

| tag | 类型 | 名称 |
|---:|---|---|
| 1 | string | instance_key |
| 2 | uint64 | launch_revision |
| 3 | enum | reuse_action |
| 4 | enum | error_code |
| 5 | string | error_message |
| 6 | repeated message | CBTHalfScreenSubmitWrapMsgId |

其中 SubmitWrapMsgId 的 tag1=`wrap_id:uint32`、tag2=`ai_client_msgid:string`、tag3=`is_text:bool`、tag4=`display_on_screen:bool`。`error_code=0` 表示 None；缺失错误码不作为成功，非零及未知错误码均不认领其消息 ID。

## 已实现：有界消息解析与严格归属

`QuoteAiNativeWire` 只读取同版具名描述表和 Java protobuf 交叉核实的字段：

| DownlinkSideInfo tag | 类型 | 名称 |
|---:|---|---|
| 6 | string | text_output |
| 7 | message，子 tag1 string | meta.trace_msgid |
| 17 | int32 | text_output_seq |
| 18 | uint32 | text_output_source |
| 20 | bytes | asst_card，保持不透明载荷 |
| 21 | string | text_output_id |
| 22 | string | trace_msgid |
| 24 | string | app_trace_id |
| 28 | message，子 tag1 int64 | error_msg.err_code |
| 29 | message | ai_query_info |
| 30 | message | ai_answer_info |

`ai_query_info`：tag1 client ID、tag2 query ID、tag3 QA sequence、tag4 creat_ms。
`ai_answer_info`：tag1 query ID、tag2 answer ID、tag3 timestamp、tag4 client ID、tag5 QA sequence。
`CBTMsgStorageInfo` 的 local/server/dialogue/createTime/client/trace/QA 七字段也按具名描述表解析，不把任意两类 ID 自动等同。

解析器保持缺失与显式零值/空值的区别，严格检查 wire type、长度、varint 溢出、UTF-8、重复单值字段和身份控制字符；上限为单消息 1 MiB、全树 4096 个字段、单文本/卡片 256 KiB、ID 1024 UTF-8 字节、32 个提交 wrap。未知字段只跳过，不递归解释匿名图片载荷。

`submittedClientIds` 仅接受本任务已知实例键和修订号精确匹配、错误码显式为零、wrap/client ID 完整且无重复的真实 SubmitTurn 回执；回执只是提交身份，不是回答。

`QuoteAiNativeIdentity` 为每个任务保存独立且有界的 client→query→answer 关系，同一 query 的 QA sequence 跨事件保持一致。冲突事件在任何映射写入前整条丢弃；没有本轮 metadata 的文本、同时间/同正文/同 session 的事件均不认领。关闭后清空映射且不可恢复。它不判断 assistant 角色、不拼接正文、不以 `seq=-2` 自动完成任务。

`TtsExtraInfo` 按具名描述表及 Java `za` 解析 tag1=`msg_id:string`、tag2=`finish_reason:enum`。保留未知数值和字段缺失，不把 msg_id 自动等同于 text_output_id、trace、client 或 query ID。

## 已核实并实现：文本快照消费规则

十八个同版 DEX 的接口/继承树核查定位到 `uy.n8` 的具体消费者 `c91.m`。原始 `i6` / `Q5` 指令而非 JADX 友好字段名证明：

- source=1 是 ASR 分支；ASR seq=-2 提示重新说话后返回，不是回答完成。其它 source 在该消费者中统一进入 non-ASR 分支，未为所有数值猜枚举名。
- non-ASR seq=0 清空旧 answer 后追加本段；其它 seq 按实际到达顺序直接追加，包括负数。没有按 seq 排序、去重、全文替换或按 outputId 多缓冲。
- 完成原因原始 `ya.f` 对应 `FINISH_REASON_COMPLETED`，wire=1；INTERRUPTED=2。`SV→Handler.post(o00.l)→n8.Q5` 在 COMPLETED 且缓冲非空白时执行“保存文本快照→清空缓冲→回调快照”。
- Q5 完整字段访问集合没有读取 `za.msg_id`，也没有核对 outputId/trace。完成 msg_id 与正文 ID 的 native 同源关系仍未知；复用 SID 下不能只凭相同 route 接纳另一轮 COMPLETED。此消费者也没有不可逆 per-request done latch，更没有证明图片/工具结果一定先于 TTS 完成。

`QuoteAiNativeText` 将上述规则实现为纯快照收集器，但调用前必须独立证明**每个正文和完成事件**都属于本次请求。它不建立消息归属，不安装 Hook，不执行 native，也不产出整轮图文成功。相比宿主增加明确的失败关闭边界：必须先见 seq=0，严格 UTF-16/UTF-8 检查，最多 256 KiB 编码文本及 4096 片段；畸形、超限、INTERRUPTED 后清空并失效，close 后永久丢弃迟到结果。正常 COMPLETED 仅取出非空白文本快照，不以 -2、超时或无新文字判定结束。

## 原生回答内容确实存在，但 Java 接入链尚未闭合

同版标准 ELF 的动态符号确有以下 Dart FFI 导出：

```text
ZidlDart_ChatbotDartNative2CPPCaller_SendTextMsgToBot
ZidlDart_CBTHalfScreenSessionNative2CPPCaller_SubmitTurn
ZidlDart_ChatbotDartNative2CPPCaller_GetDialogueMessagesAsync
ZidlDart_ChatbotDartNative2CPPCaller_ListMessagesAsync
ZidlDart_ChatbotDartNative2CPPCaller_GetMessageBySvridAsync
ZidlDart_ChatbotDartNative2CPPCaller_GetImageRecordListAsync
ZidlDart_ChatbotDartCPP2DartCaller_OnRecvStreamTextWithParsedContentAsync
ZidlDart_ChatbotDartCPP2DartCaller_OnQueryIdReceivedAsync
ZidlDart_ChatbotDartCPP2DartCaller_OnMsgStorageIdReadyAsync
```

C++ 签名还出现 `CBTStreamTextWrap`、`CBTMsgStorageInfo` 等内容模型。因此“现有 Java 状态回调没有答案”不能扩大成“微信 native 没有答案接口”。但导出符号存在也不等于 HC 可直接通过 Java/JNI 调用；需要核实对象构造、准确 ABI、真实参数语义、回调注册、请求关联与最终完成条件。

现有 Java `ChatbotUICPP2NativeCaller` 的文本/消息回调按 `voipSessionID` 路由到 VoIP 会话。headless round getter 与下行 route 的双向索引已证实；空路由在宿主会广播全部 VoIP 会话，适配器不能用这个广播扩大本任务的接收范围。

原生正文派发的已确认调用点为 `0x17f51f0`，TEXT_OUTPUT=3 跳表准确进入该分支。HV 七个业务参数依次为 text、seq、source、outputId、traceId、appTraceId、route；回调前没有 source/seq 过滤，-2 确实透传 Java。QueryId 通知的第二业务字符串也是 trace_msgid，不是 client ID。

raw DownlinkSideInfo 的三个调用点为 `0x17f59ac / 0x17f5d14 / 0x17f5d28`，分别属于 AI speaking、ASSISTANT_DIALOGUE 历史及其第二 caller；正文分支不经过这些 raw 回调。Java 的 QV runnable `o00.j.run` 更只遍历 listener 调用 getClass，没有消费 payload。因此现有 raw 通道不能被当作每个正文帧 query/answer 元数据的公共来源。

### 请求、query 与 Java 下行回调的身份边界

进一步核验确认，原生 `SendTextMsgToBotImpl` 生成的 `ai_client_msgid` 被同值写进文字上行 SideInfo tag41；外层 `ILinkRUDPCmd` 另有 `req_id` tag3 与 `session_id` tag5。`req_id` 是独立的时间值，不由 client/query 字段生成，也没有找到发送/接收 req_id 到 client/query 的匹配边。正常 query 分支确实会把 `route + query + trace` 报告到 Java，`ZIDL_A` 能按 session→round 保存 query/trace；这补上了会话级 query 报告路径，但它没有同时传递 client、answer 或正文输出 ID。

正常场景解析出的 `DownlinkSideInfo` 有 tag29 `ai_query_info` 与 tag30 `ai_answer_info`，但正文 Java 回调只收到 text/seq/source/outputId/trace/appTrace/route，TTS 回调只收到 `msg_id/finish_reason/route`，两者都没有拿到 query/answer 元数据。CmdType=2003 且 scene 为 0/14 时，raw `CmdBuffer`、scene、route、req_id 会传到 Java `ZIDL_CV`；该 Java consumer 未读取 req_id，后续 `weapp_agent` 调用把对应 long 参数置为 0，且其 `Agent2ClientEvent` payload 尚未证明包含 query/answer 元数据。该分支也不会进入正常 DownlinkSideInfo/正文/TTS 分发。

因此已知的是 client→文字上行同值、session→round→query/trace 报告可达，以及会话级正文/TTS 路由；仍缺 req_id 与请求身份的配对、client/query 与 `text_output_id` 的映射、该输出与 TTS `msg_id` 的映射，以及本轮图文的最终完成和图片文件读取链。完整地址与分支证据见[第十轮请求/回答身份核查](../../hc-xiaowei-evidence/round10-identity-links/report.md)。

文本拼接和宿主文本快照规则已闭合，但本次请求的完成事件归属、真实生产者顺序及图片/工具整轮最终态仍未闭合；不能用超时、短暂无文字、单 parser 结束或 storage ID 就绪替代生成完成。会话附件接口名 `TakeSessionImagePaths` / `PeekSessionFilePath` 也不证明其返回本次生成图片，仍缺“生成结果 ID→已核实宿主本地读取→HC”的完整链。

第七轮定点核查发现 `ZIDL_rrTrfAiZB.ZIDL_EV` 同时携带 `imagePaths`、`filePaths`、`fileNames`、`chatUsernames` 和 card wraps。第八轮用固定 DEX 与方法哈希复验了它到 `k00.e0.c` 的调用：该共享处理器先记录 `imageCount` 与 `referMsgLen`，再按 `isOpen` 分支；非零分支检查 `RECORD_AUDIO` 并进入录音请求处理，零值分支调用 `u5.c` 并序列化到 `ZIDL_BV` native stub。固定扫描现覆盖 18 份 DEX、255001 个类定义、8 个目标类定义和 82 个相关直接调用方法；除 `k00.e0.c` 外，还确认 `k00.e0.f` 与 `Lo00.d0.e` 直接调用 `u5.c`。前两者处于录音控制链；`Lo00.d0.e` 属于以 `voipSessionID` 登记的 VoIP 会话，携带 `roomScene`、`transferCtx` 与 `imagePaths`。其四个直接调用方分别覆盖 `c91.m.g` 的 `open_voice_control`（空图片列表）、`nd1.t3.c` 的 `updateMicStatus`（`responseState=7`、空图片列表）以及 `s00.k.V3`、`zy.v.V3` 的录音开始/停止（图片列表为空）。这些具体调用场景是语音控制、麦克风状态与录音状态；不能据此称为用户文字提问 API。首个 String 对应的 protobuf 字段业务名也尚未恢复。

`dart-jni-call-matches.tsv` 中 `SendTextMsgToBot` 的业务调用目标为其它共享 JNI/native 方法；位于 `0x17695dc/5e8/f0/fc` 的 `0x15368e0` 匹配是通用临时对象清理 helper 的注册别名，不是 `SendTextMsgToBot → ZIDL_BV` 业务调用证据。继续追踪 Java path 后，已将 `u5.c → ZIDL_BV` 映射到具体 `ChatbotDeviceNative2CPPCallerDispatcherBridgeCppImpl`：JNI create 注册的 `GenChatbotDeviceNative2CPPCallerDispatcher` 构造 DispatcherBase，并经 `0x25886d0 → DispatcherBase::AttachStub_` 附着该 bridge；`ZIDL_BV` 再经 `DispatcherBase::Stub_Ev` 和 bridge vtable `+32` 间接派发。JNI wrapper `0x17942f8` 的同体字符串引用明确为 `JniUpdateMicStatusAsync`，对应固定 DEX 消费者中的麦克风状态、录音和语音控制调用。因此这条路径已确认属于设备/麦克风状态，不是通用文字问答或引用图文提交入口。Dart `SendTextMsgToBot` 仍走不同的返回对象 vtable `+152` 路径。地址、哈希和具体指令见[固定 JNI 调用匹配表](../../hc-xiaowei-evidence/round3-read/dart-jni-call-matches.tsv)、[JNI 方法表](../../hc-xiaowei-evidence/native-assets/jni-native-methods.tsv)、[第八轮原始指令](../../hc-xiaowei-evidence/round8-k00-consumer/raw-methods.txt)与[独立 dispatch 记录](../../hc-xiaowei-evidence/round8-k00-consumer/zidl-bv-native-dispatch.md)。

`[Multimodal] SendTextMsgToBotImpl` 日志 XREF 位于 `0x1833014 → 0x1817114` 的 CoreService 链；目前没有证据把该日志链、ELF typed `AsstService::SendTextMsgToBotImpl` 或 Java `u5.c` 认作同一业务入口。参数形状相近只保留为待证候选。`u5.c` payload 语义、`k00.a0/z` 的 request ID 通知与本轮生成答案的身份关联都未确认。证据没有建立 payload、路径或 taskId 与本轮生成答案的关联，也没有证明这些路径来自本轮生成图片；这些静态入口都不能替代生成结果读取链。

其它排除结果：

- `n6.u(String,int,String)` 是另一条已证实的 Java `SendTextMsg` 包装，位于 `ChatbotUINative2CPPCaller@Get`。两个固定 DEX 调用点都传 `(text, 0, existingVoipSessionId)`，并要求页面/OVC owner 已持有非空 `d0` session；方法返回 `void`，不返回 request/client/query ID。会话初始化通过原 VoIP manager 成功取得非空 SID 后登记全局 session map，并调用 `n6.p(SID)` 改变 active session。它证明已有 VoIP/OVC session 内可发文字，不证明普通聊天可独立建会话、提交引用图片或取得本轮最终答案；同 family 的 RUDP 只证实中断语音和转发不透明字节，CDN/自消息上传在固定 DEX 中没有 Java 调用者。详见[第九轮 Java SendTextMsg 核查](../../hc-xiaowei-evidence/round9-n6-java-sendtext/report.md)。
- `n6.x` 经真实消费者确认为 VoIP `startSession`，不是通用文字发问。
- `n5/az.t` 有传输 requestId 校验，但公开 `lb` 只见配置、邀请和权限事件，没有已核实提问 operation。
- `z5.a(String):String` 的实际 Java 消费者读取授权收藏 ID 的 KV，不是答案查询。
- 泛消息同步回调的 records/cursor 没有已核实的回答 protobuf、角色及完成标志，不能无界监听并捞取其它会话结果。

## 2026-12-20 新补充的 ID 与图片下载证据

普通 `SubmitTurn` 发送侧已直接追到每项生成的 `ai_client_msgid` 写入 SideInfo tag41、序列化进 ILinkRUDPCmd.CmdBuffer 并交给 transport；下行 `ai_query_info` 明确携带 client 与 query，native 按 client 查索引并登记 query，随后通过自身 SID 向 Java 报告 query/trace。Java report 不携带 client、`text_output_id` 或 TTS `msg_id`。下行 client→query 关联已证实，但尚未证明每个当前提交的 client 都成功登记到该索引；query/client→正文输出 ID 与完成 ID 仍未知。

第十二轮又对正文派发、TTS bytes 解析和 18 份 DEX 显式字段读写做了定点复核，仍未找到 query/client→`text_output_id` 或 `TtsExtraInfo.msg_id` 的实际来源或比较；这是“目前未获得映射证据”，不等于证明 ID 相同或不同。扫描范围与指令地址见[第十二轮回答身份证据](../../hc-xiaowei-evidence/round12-response-identity/report.md)。

独立接入审查确认：若实现能证明本任务创建并独占一个新 SID、该 SID 只提交一轮、且所有迟到/重用事件都被隔离，那么 SID 级归属理论上可替代逐消息 ID 映射；但当前材料没有证明 SubmitTurn 成功回执/client 与 HC 自有 SID 的绑定、单轮限制及迟到事件隔离。故这是可验证的实现方向，不是现成生产契约，暂不据此启用答案收集。

图片下载段已确认宿主封装 `uy.c.a(url,fileId,aesKey,fileType,long,int,Object):String` 调用 Java JNI 包装 `chatbot.l0.a(String,String,String,String,long,k0)`，回调将下载路径写入具体 `uy.b` 并唤醒等待者；该方法最多等待 60 秒，成功后返回路径。`fileType` 默认值为 `"2"`，附加 `long` 的业务意义仍未知。这证明下载段可在给定参数后返回本地路径，仍未证明本次生成图记录如何提供这些参数、如何绑定到 HC 请求；`CBTHalfScreenCDNResultEntry` 属于 `NotifyCDNUploadDone`，不能代替生成结果记录。

另有 `chatbot://page/asst/continueEditImage` 路由接收 `sessionId`、`imagePath`、`imageUrl`、`fileId`、`aesKey`、`fileType` 等参数；`n00.y0` 解析后经 `uy.c.a` 下载，再把路径和 sessionId 交给 `tf0.j2.Fj`。该宿主编辑回流链只按 sessionId 传递，未核验本次 client/query/revision；它证明微信已有继续改图流程，不证明 HC 能从生成结果中取得该路由参数或将图片严格归到某个引用任务。

图片下载入口、六个实际调用者、继续改图路由和本轮缺失的结果归属边详见[第十一轮图片结果证据](../../hc-xiaowei-evidence/round11-image-download/report.md)。

## 接入验收条件

后续适配器至少需要同时取得并验证：

1. 对当前资格和业务场景有效的图文提交方法，以及准确字段和返回 ID。
2. 与自身 round/query/session/message ID 严格关联的正文/图片事件或限定查询。
3. 消息角色、流式拼接、错误及真正生成完成标记，而非 RPC 应答或页面状态。
4. 只取消本任务、移除自身观察器的完整生命周期，不销毁宿主全局观察器。
5. 两种模式互斥、账号变化、取消、重新描述、迟到结果、真实设备及所支持微信版本的验证。

这些自动回传条件尚未全部满足，当前使用手动交接且不回退外部 API。交接的实机验收需分别核对单聊/群聊、三入口、键盘或发送键占位、退回原聊天、切换账号和 Activity 销毁后的表现，并确认空回答、审核、取消都不会自动发送。

## 当前生产源码回归

- 原生 wire/identity/TTS：12348 项检查，包括畸形 wire、长度/UTF-8/身份边界、确定性随机输入、提交回执准入、跨请求与跨事件 QA 冲突、原子拒绝和关闭隔离。
- 原生文本快照收集器：14389 项检查，包括宿主式追加/重置、ASR 排除、负 seq 非 final、完成枚举、字节/片段上限、Unicode、中断/关闭、并发追加与确定性片段重放。输入是已归属事件夹具，不证明真实归属或微信接通。
- Runtime/状态/触发：1877 条断言；原生后端契约/Runtime：763 条断言。共用覆盖包含五类手动交接、账号/会话/页面/模式变化、空回答、一次审核和独立发送，分开报告而不叠加成独立覆盖量。保留 revision 目录租约、忽略中断的 worker、旧结果回收和引用原图跨重试检查。
- 生产输入栏适配与提取的表单 51 项、四类任务 × 十阶段进度绑定 379 条断言通过。View、对话框、剪贴板和宿主为夹具；包括按钮隐藏或失效、面板已展开、错误版本、恢复失败重试和多任务关闭。
- 设置事务、备份、新 JVM 重启、四客户端取消和 ABA 通过；Feature 生命周期 40 项、方案 UI 42 项、预设 14 cases/265 checks 与独立重启 7 项、缓存 81 项通过。
- 真实 Android36 联合 K2/javac 检查：78 项公共签名、21 个生产类输出，包括新后端、wire、身份匹配器和文本收集器。
- 原始证据复验：会话路由 12 项、正文派发 11 项、文本消费者 15 项、图片提交生命周期 13 项、完成事件身份边界 11 项全部通过；第八轮固定哈希扫描覆盖 18 份 DEX、255001 个类定义、8 个目标类和 82 个相关直接调用方法，并固定校验十三个关键方法哈希，确认共享 `ZIDL_EV` 的录音/工具消费者边界及 `u5.c` 的语音控制、麦克风状态和 VoIP 录音调用上下文；这些是原始 ELF/DEX 静态证据，不是成功请求样本。
- Kotlin 2.4.0、真实 Compose compiler 和 65 个缓存 AAR 编译完整生产设置页通过。
- 以上为静态核查及本地非 Gradle 回归，正式签名构建另走 GitHub Actions。尚无真实设备的入口、授权、提问或回答回传验收。
