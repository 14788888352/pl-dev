# 小微文字完成与显式采用：2026-12-27 证据记录

## 适用范围与交付语义

仅微信 **8.0.80 / versionCode 3220**。
用户在 v6.6.1 的图片识图现场中看到完整文字，但面板仍在生成且只有取消。
正文显示证明已取得快照，不证明宿主已结束整轮图文生成。
本次保留严格自动完成，增加用户主动“停止等待，采用当前文字”，再编辑并单独发送。
该动作明确停止等待后续文字或图片，不伪造 native final。

## 固定只读输入

| 材料 | SHA-256 |
| --- | --- |
| 微信普通 APK | `024c53bfc192c463d56b66a676d9133f6d5b1cdcd435601d02d4f6632a333152` |
| `libaff_biz.so`，ARM64 | `64aaf1738369888fe979938f7c5563970c8fd150e4a35e4295e18c59b1328acb` |
| Nice 1.0.139 / code 148 APK | `c72d938ec8f56f2fe8356008e00ea8d3fe330a0c0503d622a1ac88acec4dcb6f` |
| Nice 原始单 DEX | `30860179e834455a1e08e299f716764e2d4a131984dcc3e4cfef21d369f8dc14` |

下列地址均是该固定 ARM64 ELF 的虚拟地址，不是生产调用入口。
生产没有按地址调用 native，也没有执行参考 APK 或读取用户数据库。

## 1. report 的三个来源与参数

扫描 `.text` 对 dispatcher `0x1877be8` 的直接 B/BL 引用，得到三个 caller：

| caller | type | 具名含义 | 关键参数 |
| --- | --- | --- | --- |
| `0x17f4f5c` | 1 | query_id_ready | query、SID、trace；answer/length 为 0 |
| `0x1877ff8` | 2 | answer_first_token | 首个正文 packet 与长度 |
| `0x189e318` | 3 | answer_complete | 已存 query/answer 与累计正文长度 |

Java 零基参数顺序是 `[type, SID, queryId, answerServerId, length, timestamp, trace]`。
dispatcher 最后两参原为 trace/time，closure 转交 typed observer 时整理为 time/trace；因此 arg4 不是错误码，arg5 不是答案 ID。

`0x189e19c` 读取 card+32：枚举值 15 进入 completion，101 至多走 stream-packet 通知。
completion 还要求 SID 非空且 `0x18778c4` 的 headless 资格检查命中。
该资格检查先从 service+128 找 SID→round，再用 round 查 service+48/+56 的 context。
本地分支没有 picture 布尔排除条件，所以只能说图片 launch 缺少必得该报告的保证，不能说所有图片永远没有 type3。

## 2. answerServerId 与 trace 的值来源

主接收链闭合为：

```text
DownlinkSideInfo.tag30 ai_answer_info（getter field-index21）
  → AiAnswerExtraInfo+40 / tag2 ai_answer_msgid
  → x20
  → svrid 日志 / 卡片 ExtraInfo+72 / stream 调用参数 x3
  → 0x189e19c
  → per-SID state+16（旧值为0且新值>0时回填）
  → type3 Java arg3
```

加载点为 `0x17f5f08..0x17f5f10`，svrid 日志为 `0x17f67c4`，卡片赋值为 `0x17f6814`，转交 stream 为 `0x17f6b14`。
已有 stream packet 也写同一 state+16；completion 保留已有正值。
completion 局部没有最终 answer>0 或成功码检查，故 type3 可带 0，现有 Host 继续忽略非正答案。
不能从“出现 type3”单独推导整轮图文成功。

trace 来自 `DownlinkSideInfo.tag22 trace_msgid`，不是 tag24 app_trace_id。
query-ready 使用当前 trace；query 改变会重置该 SID 的 report 状态，非空 trace 在旧 trace 为空时保存到 state+32。
type2/3 从 state+32 复制 trace，不直接使用 enum15 当前 packet 的 trace。
因此单个 type3 的 trace 为空不必然导致丢失 final，先前 type1 的有效 trace 可以保留。
没有证据把当前现场症状归因于 trace 丢失。

report query-ready 来自 tag29 `AiQueryExtraInfo.ai_query_msgid`；存储路径另取 tag30 的同名字段，日志称 dialogueId，且 `CBTMsgStorageInfo.dialogue_id` 本身又是独立 tag3。
这些来源/用途不能仅凭名字合并成 `report.query == 任意 DB dialogueId` 的新硬门。
生产继续用随机编号与提交前 baseline 独立绑定 DB dialogue，再校验 trace、sequence 与卡片双 ID。

## 3. 落库 seq=-2 的决定性反证

`CBTAsstCardWrap.tag16.StreamTextInfo.tag3` 是 source，native 偏移 +48；tag5 才是 seq，偏移 +64。
旧 descriptor 导出中的编码偏移是这组 native 偏移的两倍，不能把显示值直接当内存偏移。
`onRecvAsstCardFlutter` 在 `0x1810998` 取 source，在 `0x181099c` 取 seq，并按具名日志与实际参数转发。

上下文转存储卡片的函数 `0x189ae88..0x189b01c` 包含：

```text
0x189aebc mov  w9,#30                // type30
0x189aec8 bl   0x16c8f00             // tag16 可写子消息 getter
0x189aef4 str  w9,[stream,+48]        // source
0x189aefc movn w10,#1                // -2
0x189af04 str  w10,[stream,+64]       // tag5 seq，一律写 -2
```

输入 seq != -2 分支在 `0x1899e30/34` 跳至 `0x1899fd8`，首次插入于 `0x189a008 → 0x2622988 → 0x189ae88` 调用同一转换，再把卡片写入 DBItem+96 并 doInsert。
后续非 final 节流更新也在 `0x189a0f8` 调用同一转换；真实 final 则于 `0x189a510` 调用它。
所以中途与最终快照的持久化 seq 都可能是 -2，即使 marker/trace/svrid 精确匹配也不能区分结束。

DBItem+96 经 ORM 注册、访问器 vptr `0x2747fe8` 与 RTTI 闭合为 `ChatbotMessageDBItem.cardWrapListData / WCDB::Data`。
这证明持久化卡片承载中途快照，而非只保存最终结果。

其它候选也没有被提升成 final：

- `streamStatus` 的两处引用在视频号直播资料函数中，属于 finderLiveID/liveStatus/replayStatus，而非小微文字表。
- `stream_text_end` 为 RuntimeTest completion_signal 字符串；有真实单流结束来源，但未取得请求级可注册 Java observer 或对应数据库列。
- `CBTMessageMeta_MsgOrderInfo.tag4 last_flag` 仅确认分包/排序模型布尔字段，尚未闭合为整轮助手终态。

## 4. Nice 候选采用与本次实现

Nice 图片 prepare 分支早于 headless 文字 request/observer 并直接返回；Bridge 仅在 Input.text() 为真时转交 completedAnswer。
其 `offersText` 在引用源不是 type1 时跳过 answerComplete，但仍要求有效阶段、非空文字、无 imagePending/结果文件/生成资源片段。
真正 ended 仍是 completedAnswer==正文行 svrid，不因可采用候选而变成 true。
这支持区分“可由用户采用的当前文字”和“宿主 final”，不是放宽自动完成的依据。

本次采用事务核对 native 标志、WORKING、无图片结果、非空文字、expected revision 与 visibleText 完全相同。
成功后 revision+1、原文字 READY，捕获并撤销旧 request/Future；晚到正文、图片、返回、异常、超时均无权覆盖。
没有关闭审阅页，也没有自动发送；用户可编辑后单独点原发送按钮。
新旧 worker 各自保留真实退出与目录租约；native owner 仍等待宿主清理确认。

## 5. 可复验证据与验收分层

完整原字派生材料在工作区独立目录 `hc-xiaowei-text-final-20261227`，不作为 APK 资源或源码依赖提交：

- `report-evidence/verify_report_evidence.py` 与 `report-facts.json`：固定 ELF/DEX 摘要、三个 caller、参数换序、字段源、trace、资格门、Nice ended/offersText 的定向断言；原字见 `native-original-words.txt` 与 `nice-original-words.txt`。
- `storage-evidence/test_storage_final.py`：固定字节、descriptor、非 final 调用边、DBItem 访问器与 RTTI 共 9 项；核心指令见 `card-serialization.txt:14–41`、`storage-stream-full.txt:219–225,328–410,648–671`。
- 仓库 Session→Coordinator、Runtime/TaskState、Panel/JVM/Android SDK 夹具验证实现门槛与竞态，不执行目标 native 或真实服务。

同版本静态语义、离线生产代码夹具、正式 R8 APK 静态核验、设备网络业务验收是四层不同证据。
用户 v6.6.1 截图只证明现场已有文字且未进入发送；新版文字采用、编辑和原会话送达仍需设备复测，不能由本地夹具或签名发布替代。
