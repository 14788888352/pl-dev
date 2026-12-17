# 8.0.80 艾特发送 AppMsg ABI 证据

目标 APK：微信 8.0.80 / versionCode 3220，SHA-256 `024c53bfc192c463d56b66a676d9133f6d5b1cdcd435601d02d4f6632a333152`。

## 完整来源入口

- 完整来源入口为 `com.tencent.mm.pluginsdk.model.app.k0.O(xx0.r, String, String, String, String, byte[], String, String, String, MsgIdTalker, boolean, String, String): Pair`。
- `O` 的 `p12` 是完整 MsgSource；`p8` 是 `sec_msg_node.uuid`，发送完整来源时仍留空。短重载不能携带完整来源。
- 8.0.78/3180 保留对应的 `k0.M(dx0.r, …)` 完整入口。运行时同时核对 versionName、versionCode、方法名、声明类、静态修饰、返回类型及全部 13 个参数类型。
- 不含 MsgSource 的普通 AppMsg 发送继续使用 DexFinder 已选入口，不切换到完整来源重载。

## 8.0.80 共同消息入库与方向 ABI

- `com.tencent.mm.storage.g9.Zb(f9):long` 是带有精确错误日志的消息入库包装入口，调用同 owner 的 `a(f9,false,true)`；`g9.a(f9,boolean,boolean):long` 是存储核心。JADX：`wx8080-storage-g9.java:1680-1695`，其中 `Zb` 保留 `MsgInfo processAddMsg insert db error` 锚点；DEX：`dexdump-80.txt:5920302-5920304` 证明 `lm.d8.A0():int` 直接读取 `field_isSend`。
- 消息实例为 `com.tencent.mm.storage.f9`，talker 由继承的 `lm.d8.O0():String` 读取；`lm.d8.getType():int`、`getMsgId():long`、`j():String`、`r3(String):void` 和 `G:String` 是共享 profile 校验的本地消息成员。
- `lm.d8.field_isSend` 在 DEX 中为 private `int`（`dexdump-80.txt:5919789-5919791`）；`A0()` 的 getter 方法体只有 `iget field_isSend; return`（`5920292-5920304`）。`f9.z0():String` 是另一种语义，不能作为方向 accessor；80 profile 通过反射读 `field_isSend`。8.0.78 仍使用其旧 `z0():int`。
- AppMsg 路由是 `com.tencent.mm.pluginsdk.model.app.k0.W(s0):boolean`，为静态单参方法（DEX 对应 `wx8080-k0.java:1289`）。80 profile 要求路由修饰符、参数、返回值和消息类成员均与该版本匹配；插入缓存命中也重新验证完整消息 ABI。

## 文本/Type57 carrier 与 source 生成

- `k0.r(xx0.r)` 依据 `rVar.i` 将 XML AppMsg 类型映射到消息 raw type：type 1 返回 `16777265` (`0x01000031`)，type 57 返回 `822083633` (`0x31000031`)；JADX：`wx8080-k0.java:2061-2066,2140-2143,2197-2198`。
- `k0.O` 构造 `f9` 时调用 `setType(r(rVar))`；`p12` 有显式 MsgSource 时直接设置到 `f9.G`，只有 `p12` 为空才调用 `q61.k1.Ej(f9)` 生成默认 source（`wx8080-k0.java:829-840`）。对于 type 57，原生路径仍可能再合并引用来源（`841-849`）。
- `q61.k1.Ej(f9)` 将消息交给 `aw1.u0.a(f9)` 返回 source（`wx8080-source-builder.java:19-24`）；空 source 生成与显式 p12 两种分支均必须保持各自原生语义。
- 现有共享隐藏艾特 runtime 对 80 profile 使用 `f9.O0()` 和 `field_isSend`；原生消息观察按出站群聊、普通文本 type 1 筛选，匿名/全体 Type57 与文本卡片 type 1 替代发送都会登记精确的 talker/local-ID pending。80 source Hook 只对这两种 AppMsg raw type 的精确 pending 记录合并 `G` 并走 fallback。入库观察以真实插入的 `f9` 对象、群聊和方向做过滤，不把旧 `z0:int` 逻辑沿用到 80。

## 最终 NetScene source 字段

- 最终请求链已闭合：`d4.doScene` 从存储消息的 `f9` 调用实例方法 `aw1.d1.a(f9):String`，返回非空时直接写入 `gd5.h9.set(11, source)`；返回空时读取同一条消息的 `f9.G`，经 `w41.oa.a(String)` 归一化后写入 index 11，随后读取该字段并进入 dispatch。DEX：`6513337-3352`、`6513699-3716`；schema 中 index 11 对应 MsgSource，定义见 `5656524` 起、字段区 `5656590-6604`。
- `aw1.d1.a(f9)` 先调用 `l51.z.h(f9.O0())`；true 分支对 `f9.G` 调用 `m51.r.f`，false 分支调用 `w41.oa.f(null)`。`h` 依赖 BizInfo / EnterpriseBizInfo `child_type == 1` 与状态位，不是普通群聊判断，因此不能单凭 chatroom 后缀判断哪个分支会执行。DEX：`6416255-6274`、`5907263-7274`、`5907108-7119`、`6907488-7520`、`6357103-7134`。
- `w41.oa.f(null)` 可以构造非空默认 source；若直接在 `aw1.d1.a` 的返回字符串中补名单，会让 `d4.doScene` 跳过对原 `G` 的 fallback，覆盖原消息里的其它元数据。生产 Hook 只在精确匹配的待处理会话、本地消息 ID 及 AppMsg raw type 后，将名单合入同一 `f9.G` 并用 `r3` 回写；只有读回校验通过后才把 provider 返回值设为空，强制走 `w41.oa.a(G)`。`oa.a` 发现已有非空 `atuserlist` 时原样返回输入 XML，保留其它原节点；若合并或回写失败则保留 provider 原返回值。DEX：`6286579-6286791`；运行时精确校验 owner、实例方法、参数与返回 ABI。
- 因此现在可证明名单进入最终 NetScene `MsgSource` 字段并随请求 dispatch；这项静态与 fixture 证据不证明服务端接受、接收端提醒展示或 8.0.80 实机验收。

## 替代发送结果

8.0.80 的 W 路由可能返回 `Pair(0, null)`，该结果没有本地消息行 ID。带显式 MsgSource 的替代发送只有在 `Pair.first == 0` 且 `Pair.second` 是正数时才记为成功，并登记本地回退事件；缺少正数 ID 时两者都不发生。8.0.78 保留既有 Pair 判定语义。

正数 ID 只确认本地消息行已建立，不证明服务端接受或收件端展示提醒。

## 定向验证

`scripts/test_appmsg_source_abi.cjs` 编译并执行 `WeChatMessageApi` 的实际参数构造、签名检查和结果判定方法，覆盖 8.0.78/3180、8.0.80/3220、错误版本组合、完整来源参数位置、无来源路径及本地 ID 门槛。`scripts/test_outgoing_at_profile.py` 核验两版 source owner、方法签名和 80 fallback profile；`scripts/test_mention_all_pipeline.py` 与 `scripts/test_text_hidden_at_pipeline.py` 覆盖共享 runtime 的方向差异及 80 将名单并入原 `G`、保留其它节点并强制 fallback 的行为。以上 fixture 不连接微信，也不发送消息。
