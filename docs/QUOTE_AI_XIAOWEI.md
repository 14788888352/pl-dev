# 小微接管：微信 8.0.80 后台接口接入

## 当前状态

目标仅为微信 **8.0.80 / versionCode 3220**。
生产默认使用 `QuoteAiXiaoweiBackend`，参照 Nice 1.0.139 的普通 DEX 实现已编码 headless 文字提交、图片 launch/claim/revision、专属 report observer、消息落库读取、图文卡片解析和宿主图片下载。
此前已修复 API 102 构造拦截的确定性故障：在当前 API 102 适配实现与本地宿主夹具中，`c3(d3)` 构造回调的 `thisObject` 可能为空，当前夹具已复现为空；会话现在按线程栈和精确构造参数跟踪后续 `readyForLifeCycle`，不再依赖提前读取实例。水位连接分支对齐后，本轮已取得 v6.5.9 真机日志，继续修复公共反射空参数错选重载的问题，并补充安全子阶段诊断。
图文结果回填现有 Hchat 审阅面板，文字处理中展示完整快照；宿主确认完成后允许编辑与发送。8.0.80/3220 的原生图片识图如果只产生文字快照但没有 headless final 报告，面板提供明确的“停止等待，采用当前文字”人工收尾，不把这项选择冒充宿主 final；之后仍需用户单独点击发送。
用户在 v6.6.0 发布后的反馈中确认“小微可以接通”，截图显示已收到回答及改图资源链接；这确认了该现场链路已推进到返回结果，不等于图片预览、保存、重绘和人工发送已验收。
旧的原生 UI 转交适配器与 Runtime 分支继续保持删除状态；半屏出现、页面关闭、RPC 回执或短暂无更新均不是回答完成。
其它宿主构建忽略小微模式，原有模型引用入口与长按入口保持。

## 用户可见行为

1. 主开关打开后，可选择默认关闭的“小微接管（实验）”，无需填写或校验模型连接。
2. 打开后折叠模型方案、聊天/图片关键词、连接和请求参数；取消当前页模型目录拉取及连接测试，旧回调失效。已保存配置与模型未保存草稿保留，关闭后恢复编辑。
3. 开关下方显示“小微触发指令”，默认 `#小微`；支持引用文字、图片或表情后发送 `#小微+问题或要求`、`#小微问题`、`#小微：问题`。普通引用、其它关键词、只有指令而没有正文的消息不创建任务。
4. 指令为 1–40 个连续字符，有效修改立即单独事务保存，进入既有配置备份，不读取、迁移或校验模型方案。输入草稿与生效值分离；校验/提交失败时示例仍显示旧生效指令，模式或主开关往返恢复生效值，旧输入回调失效。
5. 小微初始引用不套用外部模型的“生新图即舍弃引用”规则。即使指令写“生成图片”，也保留被引用的文本或完整图片上下文，让后台决定实际回答类型。
6. 精确版本与必要描述符检查通过后才准备本轮原文/媒体并提交宿主后台接口。接口缺失时在缓存、原消息与媒体工作前停止，错误仅显示在本地面板；不会构造第三方模型客户端或向会话发送失败消息。
7. “长按问豆包”独立保留，继续使用已保存模型方案。切换小微模式只撤销自动引用任务，不撤销长按提问。引用指令消息自身仍按微信正常流程发送。
8. Hchat 只抑制本次 business/instance 认领成功的原生小微半屏回调，其它小微实例继续原流程。审阅页真实绘制、焦点与可见状态反馈给本请求；它不是绕过审阅的静默自动发送功能。

### 2026-12-26：小微图片复用模型图片审阅界面

- 用户反馈已接通，但改图结果以 `![](http://wxapp.tc.qq.com/.../stodownload?...&is_aigc=1...)` 出现在文字框内，面板仍显示“小微正在生成”。原适配器只把 type1 资源卡片当作图片，type30 的这类生成图片 Markdown 一直留在文字链路。
- 现在在消息水位、dialogue/trace 绑定和卡片双 ID 检查之后，识别该生成资源 endpoint 的完整 Markdown 图片，保留原签名 URL，转换为现有图片资源描述。仅处理 `http(s)`、精确主机/路径形状、非空 `filekey` 与唯一 `is_aigc=1`；普通网址、普通 Markdown 链接、代码片段及未完成链接保留文字，不从引用内容猜资源。
- 新资源继续经既有宿主下载器及大小、尺寸、解码校验，结果通过 `QuoteAiResult.images` 自动切换同一个模型图片任务面板，不新增小微独立图片窗口。引用图与新图滑动对比、保存相册、描述生新图及人工发送均复用原实现；文字识图无资源时仍使用文字审阅，不把所有引用图片强制当作改图。
- 图与文卡片可能用不同的服务端 ID 重复描述同一张图。每张卡片先独立核对双 ID，只有来源为 Markdown/结构卡片互补、绑定相同、完整 URL 逐字一致、类型与非空凭据无冲突时才允许复用一个完整描述；不从两张卡片拼接 `fileId` 和密钥。不同资源、同类来源的不同结果以及冲突凭据仍拒绝。
- 图片就绪仍沿用既有 type1 规则：匹配资源并完成下载校验，不等同确认宿主文字轮次 final。下载期间不继续轮询消息库，因此文字说明可能是首次资源出现时的快照，不能据此宣称整轮后续资源已全部审查；纯文字的原有 `report3.answerId==textSVRID` 规则保持不变。
- 回归使用脱敏合成 URL，覆盖完整/分片 Markdown、纯图、空文字、代码块、来源与凭据冲突、真实 SQLite 跨卡片/跨轮询、下载失败和共享面板状态；不访问用户截图内的实际资源。新版图片预览、保存、重新描述与人工发送仍需安装后设备复测。

### 2026-12-27：文字快照的人工收尾与宿主完成信号

- 用户现场截图中已有可读的小微全文，但面板仍显示生成中且只有取消。实际状态链是：消息库快照可先到达；自动 READY 仍要求 `report type3.answerId == 当前正文 svrid` 且 trace 一致；面板只在 READY 才显示文字发送按钮。这不是将任意正文或静默时长推断为 final 的理由。
- 对同版微信 ARM64 native 的只读证据已闭合 headless report 的关键字段：type1 为 query-ready，type2 为 first-token，type3 的通知点处于 answer-complete 分支（仅特定 headless message enum 15）；type3 的 answer ID 来自 `AiAnswerExtraInfo.ai_answer_msgid`，同一值以 svrid 名义写入消息卡片扩展并作为 report answer ID；type3 另带累计正文长度与时间戳。type3 的 trace 是该 SID report state 保留的 query-ready trace，类型/顺序与账号、SID、round 绑定继续作为门槛。固定版本、文件摘要、原生 caller 与字段指令证据索引见[文字完成信号只读证据](QUOTE_AI_XIAOWEI_TEXT_COMPLETION_20261227.md)。
- 这条 native final 语义只证明 headless report 的 `answerId` 是答案服务器 ID，不证明图片 launch 已建立同一个 headless round/report 所有权。图片路径会返回文字时，不能放宽成“有文字就是完成”；同版卡片存储适配还会把流式输入的 seq 规范化成 `-2`，不能用落库 seq 当 final。
- 当非空文字快照已显示、当前仍处于原生任务 WORKING、没有已下载结果图时，用户可主动点“停止等待，采用当前文字”。仅目标版本小微任务显示该按钮，动作核对当前 revision 和按钮所见正文，提升 revision 后冻结原文字为 READY，使其可编辑；它会停止等待后续文字或图片，不代表宿主已发送最终完成，也不发聊天消息。旧 report、文字回调、返回值、失败和超时都由 revision 门拒绝，worker/native 清理与缓存释放仍等真实退出/cleanup；用户之后单独点击原“发送”按钮。
- 空白正文、正文已更新但 UI 仍显示旧正文或旧 revision、普通模型任务、下载阶段、已下载结果图、失败/取消/发送中/已发送与关闭面板均不能采用。自动完成规则保持严格，原文字保持只读直到自动 final 或用户明确采用。
- 增补 Session→Coordinator 联合夹具覆盖无 report、仅 query-ready/first-token、无效答案 ID、SID/trace 未完成、迟到且正文不变的真实 final 与图片 launch 无 headless final 的情况；Runtime 和面板继续验证 stale revision 与用户单独发送。离线静态/JVM/SDK 测试不等于当前设备上的微信真机复验。

### 2026-12-26：冷启动注册顺序与失败阶段

- 旧实现先读取 `n8.a` 并要求等于 `h00.v.a`，图片流程稍后才通过 `fi5.n0.c(uy.l8.class)` 获取宿主服务；目标版 `uy.e3.onCreate(Context)` 才是注册 `n8.a = h00.v.a` 的拥有者。因此宿主服务尚未惰性初始化时，会在有机会请求正常初始化之前提前失败，文字路径更没有该服务读取机会。
- 现在在主线程执行请求时先走上述宿主服务入口，再校验 canonical 注册；复用该请求内的服务准备图片上下文，不自行写注册字段，不跳过缺失/外部注册检查，也不在 `available` 准入里触发初始化。
- 目标版原始 DEX 同步路径已核对：`n0.c → f0.call → n0.j → transitLifecycleStatusOnDemand(INACTIVE→ACTIVATED, wait=true) → v/u.compute → w.access$1000 → uy.e3.onCreate`；已有主 Looper 时使用 `ForkJoinTask.invoke/join` 等待激活阶段，正常冷服务成功解析后才返回。热服务无需每次再次 onCreate；服务管理器未初始化、服务异常或重入等仍由 lookup 后类型/注册检查早停。
- Session 夹具默认从 `n8.a=null` 的冷状态开始，由服务 lookup 模拟宿主 onCreate；新增文字/图片冷启动成功、服务缺失、未注册和“lookup 后仍为外部注册”的早停测试，原有专属 observer、构造空 receiver、嵌套/并发外部 observer、SID 与清理回归保持。真实冷服务 onCreate 无条件写入 canonical creator，外部注册夹具不是“宿主冷初始化保留外部注册”的证据。
- 相同夹具的仓库外历史对照直接使用 `e1a59b0c91efa731db99cbc6f0fffd46fb87cc7f` 的原始 Session：冷文字/图片均在任何服务事件之前报“启动接收器尚未注册”；当前两种均只 lookup 一次、先于 observer 并进入各自提交链，finish 后 hook 清理断言通过。
- 面板将已分类的内部错误显示为固定本地阶段和错误编号，例如“初始化后台接口（XW-S1）”“建立回答监听（XW-S2）”“读取消息水位（XW-D1）”“提交图片要求（XW-P4）”“下载结果图片（XW-M1）”；错误原因链保留给限频日志，不把正文、URL、请求编号、SID 或凭据拼进提示。等待回答超时单独显示，不再等同主动中断；未知异常保留通用失败提示。
- 阶段操作期间若取消先发生，宿主/Store 的失效守卫即使抛普通 I/O 或状态异常，也归一为带原始 cause 的中断，而非新的阶段失败。正式 CI 的重复入口竞态捕获了这个窗口；新增水位、读取、下载内部取消的确定性用例，保持取消后零交付与最终释放。
- 截图的旧通用错误覆盖多个真实失败分支，单凭截图无法指定唯一现场根因。本轮确认并修复的是可复现的初始化顺序缺口，离线测试不代替真实微信服务验收。

## 后台调用与结果归属

### 2026-12-26：XW-D1 水位连接分支与诊断

- XW-D1 覆盖 Store 构造及 `begin`，发生在本次 Session 提交之前；单凭面板编号不能区分目录、构造、字段或查询失败。以下是 v6.5.9 的互操作修正，当时没有设备异常链，不把它们表述成已确定的现场根因；后续真机日志定位见下一节。
- 原始 Nice DEX 的 `connect(File)`（code-item `0x605a08`）只构造 core/wrapper 后返回 `isOpened`。图片的 `initialPosition(File)`（`0x605b54`）在该值为真时走 WCDB 水位查询，为假时以 Android `SQLiteDatabase.openDatabase(path,null,17,errorHandler)` 查询同一水位；没有“捕获任意 WCDB 查询异常后换连接”的分支。Nice 文字 `watch` 的 marker 为 null，不读取初始水位；Hchat 仍为两种输入保留随机编号和提交前水位，这是自身更严格的结果隔离策略。
- 旧 Hchat 在决定 `isOpened` 分支之前先执行字段查询，并把 false 一律视作失败；现在先判路由。true 时继续验证固定字段并读取水位；false 且文件确实存在时，只为初始水位打开私有 Android 只读连接，使用 `OPEN_READONLY | NO_LOCALIZED_COLLATORS`（17）、空损坏回调、字段检查及同一 `MAX(localId)` 查询。所有 Cursor 和私有连接都通过 `use` 关闭，空损坏回调避免 Android 默认损坏处理删除宿主文件。
- 文件不存在才保留 baseline=0 等待落库，绝不创建数据库。只读打开、字段、查询或构造异常均明确失败，不改为水位零、不重发请求；尚未成功建立 native reader 时允许等待宿主连接变为可用，已验证句柄失效或已绑定数据源消失仍失败。不会关闭可能共享的宿主 WCDB pool。
- core 与 compat 构造改用已有 `KavaReflector.newInstanceOrThrow`，不再把原始异常吞成 null；面板仍使用固定 XW-D1 提示，原始 cause 留给既有日志。最终 v6.5.8 DEX 已证实 nullable helper 会丢失 cause，该缺陷与源码一致，未发现 R8 新增的数组展平、Cursor ABI 收窄或反射名字破坏，因此没有增加宽泛 keep。
- 目标版 `compat.SQLiteDatabase.rawQuery`（`0x48e2c4`）会立即 prepare、取列数/列名、物化 rows 并返回 `ValueCursor`，所以“LIMIT 0 未 moveToFirst 导致无列名”不是本轮依据。`Database` 的父链 `CppObject.<clinit>`（`0x48aed4`）正常调用 `CsoLoader.f("WCDB")`，也没有证据支持“必须先启动小微才加载 WCDB”的说法。当时尚缺现场 cause；后续日志显示失败发生在反射调用参数检查，未取得 `isOpened` 返回值，不能再把本次失败解释为返回 false。
- 离线夹具新增 false-route、只读打开/查询/字段/空 Cursor 故障、取消释放与两级构造 cause 检查；真实 Store+Wire+Coordinator 联合执行验证只读水位排除旧 PB 请求和答案。历史源码在 false-route 夹具中失败，新代码通过，这证明分支修正与隔离行为，不证明截图必定命中该分支或真实小微网络已经接通。

### 2026-12-26：v6.5.9 真机 XW-D1 的零参数重载修复

- 用户确认重装并复测后仍失败；21 点前从手机导出的本次日志记录于 `20:53:47.490`。原始导出 SHA-256 为 `2b2242d8871cc573a1dcb7b08ecf3107e535257b2a7de00bd8b1e3dfcd51874b`，原始日志仅保存在仓库外，不提交账号或聊天数据。
- 原因链为 `读取小微消息初始水位失败 → IllegalArgumentException: Wrong number of arguments; expected 1, got 0 → Method.invoke → KavaReflector.invokeOrThrow → ej.u.g:92`。对应 v6.5.9 映射 ID `2c429abc59294bfee1544fd42c69ebeec79fe5f3afc6f3670407215331c46cf6`，`ej.u.g:86–101` 还原为 Store `connect` 的 `isOpened` 调用（源行 218）。这次已取得现场 cause，不再用截图时间或旧进程推测解释失败。
- 微信 8.0.80 原始 DEX 的 `Database` 同时声明 `private static native isOpened(long):boolean`（method 31569）和 `public isOpened():boolean`（code-item `0x48fef8`）；两者返回类型相同。旧封装对零参数调用只执行 KavaRef `parameters(*emptyArray())`；1.1.0 的该操作只是追加空条件，不限定参数数量，因此可能选到前一个一参数静态重载。仅校验 Boolean 返回值不足以区分。
- 公共 `KavaReflector.findDeclaredMethod/findConstructor` 现在对空参数数组使用 `emptyParameters()`；非空参数保持原先精确类型条件。`findMethod` 的继承回退与 `findMethodRecursive` 随之得到真正零参数签名，不通过传假句柄或改调用参数规避问题。Store 再校验 `isOpened` 必须零参数、非静态、返回 primitive boolean，`rawQuery` 必须非静态。
- 该公共修复纠正精确签名查找契约，而不是新增其它微信版本适配。既有调用方审查包含无参构造、getter、缓存描述符恢复和递归查找；唯一已确认的仓库内按名称取任意参数候选 `SettingsDexFinder.resolveAccountInfoReturns1` 改用 DexKit `MethodData.getMethodInstance(classLoader)` 恢复完整签名，再经 `KavaReflector.accessible` 校验 owner/name/int，保留有参候选和缓存往返。需要同名通配的代码继续显式枚举 `declaredMethods`，不依赖空参数冒充通配；脚本接口文档同步说明零参数精确含义，仓库外脚本未作全量验证。独立公共回归执行真实 KavaReflector/KavaRef，并以同形状旧 helper 作稳定负对照；Store 夹具也加入真实 `isOpened(long)` 静态 native 重载，不再只放一个无参方法。
- 后续 D1 在面板显示固定子码与受限类型：A1 接口，A2 文档目录，A3 文件，B1 core 构造，B2 wrapper，B3 连接状态，C1/C2 WCDB 字段/水位，R1/R2/R3/R4 私有只读打开/字段/水位/关闭。所有标签和异常类别均为本地常量，不显示原始 message、类名、路径、SQL、URL、SID 或正文；原始 Throwable 仍保留在日志 cause。文件缺失和 `isOpened=false` 继续是等待/路由事实，不变成失败或假成功。
- 回归验证精确步骤、原始 cause、查询主异常与关闭异常的 suppressed 关系、失败前零 Session/提交、面板 120 字上限与取消；不改变水位隔离、不切换查询失败路径、不关闭宿主共享 pool，也不自动重发或发送结果。通过本地回归或正式 R8 构建，均不等于本轮新包在真实设备完成问答/改图；结果恢复以新包复测为准。
- 现场日志入口为 Hchat 底部“设置 → 诊断 → 运行日志”：先开启记录、复现、刷新，再导出。现有导出只导出运行日志正文；系统可能把扩展名保存为 `.bin`，可直接按 UTF-8 读取，不需要转换或解密。

### 请求准备与提交

- `QuoteAiXiaoweiBackend.available` 只检查包名、精确版本和反射描述符：类加载使用 `initialize=false`，不读取宿主单例、不构造引擎/observer、不调用资格、数据库或 JNI。它表示接口形状可尝试，不保证账号资格、服务可用或本次提交成功。
- 请求固定账号并持有进程内 single-flight owner；前项 worker 与宿主清理尚未完成时，后项明确报告忙碌，避免复用尚未释放的输入或观察器。
- 引用原图/表情继续走 Hchat 现有消息身份与完整媒体来源验证，然后为宿主提交创建独立私有输入副本。副本不随外层 worker 中断立即删除，而要等本轮宿主清理完成；原引用文件从不由此后端删除。
- 每次文字或图片提交都生成随机 `[请求编号 <UUID>]`，在提交前记录数据库 `MAX(localId)` 水位，再把编号放入本轮指令。
- 文字 PB 使用 `l3`：tag3=6、tag4=2（`CBTHeadlessPresentPolicy_OnFinish`）、tag8 初始输入、tag13=1；通过 `j3.h(byte[])` 启动。正文保留“引用原文”和“我的指令”，上限分别为 8192 和 2048 个字符。
- 图片 PB 使用 `b2` launch config，scene tag4=22、初始图片输入模式 tag2=2；图像与文本分别成项，带本地路径、md5 与 `image_edit_ask_msg` JSON，并填入同版宿主 launch context。次序为 `l2.k` → `ZIDL_IB` → `ZIDL_LB` → `ZIDL_KB`，每阶段核对 instance、SID、revision 和错误回执。

### 专属会话、数据库与快照

- report marker 是实际新建的 `ia3.y5(ia3.a6.a)`，再创建 `c3(d3)` observer；**不是以 Proxy 代替 report marker**。其它 completion 接口可以使用按真实接口构造的 Proxy，两者用途分开。
- `c3(d3)` 的 API 102 构造回调不提供可用 receiver，不能在 constructor `beforeHookedMethod` 中保存 `thisObject`；生产 Session 使用线程局部构造帧，记录每个精确 `c3(d3)` 的 marker 归属，并只在同线程、同精确类的 `readyForLifeCycle` 中认领本请求 observer。
- 构造帧按栈处理同线程嵌套 observer，并按线程隔离并发的 host-global observer；外部 observer 继续原生命周期，既不被本请求 attach/detach，也不被本请求 destructor 清理。
- hook `ZIDL_E4jAvA0rDGB.ZIDL_A(...)` 后先比 receiver 内 marker 对象同一性，只消费本请求 signal1/3。早到报告有界暂存，SID、query 与 trace 冲突会失败。
- 文字会话要求 `j3.g(ownRound) == l2.j(ownInstance)` 且双方非空后才接受该 SID；这是会话域门槛，不单凭该等值声称 query、DB dialogue、answer 已完整配对。
- `XiaoweiMessageStore` 用普通 WCDB 按路径读取宿主小微消息落库。先由提交后、晚于 baseline、包含随机编号的唯一发出记录绑定 DB `dialogueId/trace/userQaSeq`；不再把 report query 参数直接当作 DB dialogue ID。
- 回复同时受 baseline、已绑定 dialogue、trace/sequence 和卡片 metadata 双 ID 约束。多个 distinct 绑定、trace 冲突、超大/损坏 PB、文字或图片候选歧义均失败，而不是选择最近或第一个结果。
- 文字 wrap type30 的 tag16/tag2 内容按顺序组成**全量快照**，重复读取去重并替换面板内容，不累加多份完整正文。生成期间保持只读，成功进入 READY 后才恢复人工编辑与发送。
- 图片 wrap type1 解析 URL、fileId、key、fileType；匹配后调用宿主 `chatbot.l0.a(...,uy.b)` 下载，完成后复制进本任务目录并校验文件大小及解码得到的格式/尺寸。当前这里使用 `inJustDecodeBounds` 探测，不宣称逐像素完整解码或真实服务下载终态已经验收。结果路径属于本轮输出目录；原宿主下载文件保留原有所有权。

### 自动完成规则、已证语义与边界

协调器先要求 DB 绑定 trace 与本请求 report trace 一致，再按参考实现的 `report3.answerId == 当前文字行 svrid` 规则完成文字。
早到 type3 可以等同一文字记录到达再完成；不以正文稳定几秒、TTS 结束、UI 状态、轮询次数或时间相近充当 final。
图片匹配、下载和校验通过后直接就绪，不等待文字 final。

同版 native 的独立静态证据已将 type3 的 `answer_complete` 分支、回答 server ID 来源与 Java arg3 参数位置闭合。它可能携带 0 answer，且局部没有业务成功码检查；现有 Host 继续忽略非正答案 ID，不把单个 type3 当作整轮图文成功。
该证据不保证图片 launch 已登记 headless round/context，也不保证本机服务必定产生该报告。无报告时只允许用户明确采用当前已绑定文字，不新增正文非空、静默计时、超时或持久化 `seq=-2` 自动门；详见[证据与反证](QUOTE_AI_XIAOWEI_TEXT_COMPLETION_20261227.md)。
`report.arg2 == DB dialogueId` 的旧静态缺口也未被声称闭合；当前通过随机编号与 baseline 独立绑定 DB dialogue，保持 report query 与 DB dialogue 分层。
report 未知信号、尚未映射的宿主错误以及网络失败可能表现为明确错误或有界超时，仍需设备测试确认真实时序。

## 已实现的请求与结果边界

- `QuoteAiNativeBackend` 是请求级接口，`executeWithUpdates` 传递完整文字快照，`presentation` 接收现有审阅面板的真实可见状态；`Unavailable` 继续作为明确失败的测试后端保留，而非生产默认值。
- 自动任务固定账号、会话和路由代次。A→B→A 切换推进代次，旧进度、结果与发送动作不会因切回恢复。
- 长按任务不参与小微路由代次；关闭长按子开关仍按原菜单代次撤销长按草稿与任务。
- 取消或显式采用先终止本次请求句柄，再中断捕获的旧 Future；取消异常被记录且不阻断 `close()`、Future 或其它任务清理。请求句柄的取消与 worker `finally` 共享一次性释放门，`close()` 可先发起异步宿主清理，但后端 owner/私有输入仍等待 worker 真正退出和宿主清理确认；任务目录也不以 `Future.cancel` 返回冒充真实退出。
- Session 只退订、取消和销毁本请求认领的 observer/round/instance，不清空宿主全局监听器。清理回调、worker 退出和输入副本释放共同构成后端 owner 的释放门；未确认清理完成时保留隔离状态。
- 图片输入不预设图片结果：识图可以返回文字，只有实际结果包含图片才升级为图片审阅面板。`editImage` 在小微初始引用中仅描述附件来源，不证明输出必然是图片。
- 任务完成只进入 READY；只有用户点击现有“发送”才调用聊天发送器，文字可人工修改、图片必须选择已有结果文件。取消、账号变化、模式变化、旧 revision 和运行时关闭均使迟到结果失效。
- Runtime 契约由显式测试后端验证；Wire/Session/Store/Media/Coordinator 另运行真实生产代码与精确宿主夹具。真实服务仍属于独立设备验收层。

## 同版证据与静态边界

普通 APK 的 SHA-256：

```text
024c53bfc192c463d56b66a676d9133f6d5b1cdcd435601d02d4f6632a333152
```

`libaff_biz.so`（ARM64）的 SHA-256：

```text
64aaf1738369888fe979938f7c5563970c8fd150e4a35e4295e18c59b1328acb
```

Nice 参考 APK 为 `com.nice.mm / 1.0.139 / 148`，APK SHA-256 为 `c72d938ec8f56f2fe8356008e00ea8d3fe330a0c0503d622a1ac88acec4dcb6f`，单 DEX SHA-256 为 `30860179e834455a1e08e299f716764e2d4a131984dcc3e4cfef21d369f8dc14`。
参考代码关键分支另外对照原始 DEX，纠正过局部 JADX 错误重构；没有执行参考 APK。
宿主静态验证读取普通 APK、DEX/ELF并执行本地合成夹具；本轮另在用户授权后通过 ADB 读取设备版本、进程与用户导出的故障日志，尚未在修复后的新包上完成小微真实网络验收，也未复制用户真实数据库。

| 静态证据或当前实现 | 验证边界 |
| --- | --- |
| Nice 使用 `j3.h` 文字、`l2.k` 及 claim/revision 图片接口 | 请求接口存在与回执成功不等于真实答案完成 |
| 专属 `ia3.y5` / `c3(d3)` report，文字 round/instance 双 SID | 会话身份一致不自动证明 report query、DB dialogue、answer 属于同一标识域 |
| 当前 Store 随机编号 + baseline 绑定 DB dialogue，trace 与卡片双 ID 校验 | 夹具通过不等于真实服务必定保留编号、即时落库或返回相同卡片结构 |
| native type3 answer-complete 分支及 arg3 回答服务器 ID 来源已闭合 | 不保证图片 launch 具备 headless round/context，不把非正答案 ID 或单个报告当整轮图文成功 |
| 持久化流卡片的 tag5(seq) 会被无条件规范化成 -2 | 非 final 首次插入/节流更新也如此，不能作自动 final |
| 用户明确停止等待并采用当前文字后提升 revision、进入 READY | 这是用户选择，不是宿主 final；仍需单独编辑确认并发送 |
| 本实例 half-screen 拦截和 Hchat 审阅可见回执 | 不是全局阻止原生页面，也不表示其它 UI 来源全部静默 |
| 宿主下载完成后的私有结果复制与图片校验 | 上传回执、下载进度或缩略图不能作为生成结果 |
| 历史 FFI 消息查询与 sync JBV/KBV 路径存在 | 本实现不按 ELF 地址、猜测函数指针或未闭合的 JavaImpl caller 绑定取答案 |

本轮参考材料在工作区独立 `hc-xiaowei-reference-evidence`；历史材料在 `hc-xiaowei-background-evidence`、`hc-xiaowei-answer-evidence`、`hc-xiaowei-ffi-evidence`、`hc-xiaowei-caller-evidence` 与 `hc-xiaowei-evidence`。
这些材料和宿主二进制不作为 APK 资源、源码依赖或用户数据提交。

## 回归与验收边界

- `scripts/test_quote_ai_native_backend.py` 执行真实 Runtime、Trigger、TaskState 和消息模型，使用显式注入请求夹具；覆盖命令形式、引用上下文、图文审阅、人工发送、取消/异常/重生成、路由与账号代次及长按隔离。
- `scripts/test_kava_reflector_signatures.py` 直接编译公共 KavaReflector/KavaRef 与独立签名夹具，验证空参数的精确含义、宿主同形状静态/实例重载、仅有一参数成员时不得误命中、构造/继承/递归和原始异常；同形状旧 helper 稳定负对照独立执行，不依赖 Git 历史或 JVM 重载枚举顺序，不覆盖生产代码。另在仓库外编译正式 `8a72e1d` 原 helper 作本轮历史实现复核。
- `scripts/test_settings_dex_method_signature.py` 逐字提取设置定位器与缓存方法，验证零参/有参/重载、primitive/array、私有可访问、失效候选继续、完整描述符缓存恢复；旧 name-only 定位器配精确 helper 必须稳定失败，并对真实 DexKit 2.0.1 / Android 36 SDK 编译同一生产片段。执行时 DexKit 查询结果是明确夹具，不执行 native 查询或宿主 UI。
- `scripts/test_quote_ai_xiaowei_handoff.py` 保留历史 CI 文件名，验证生产默认 backend/版本和描述符门的接线、显式未就绪夹具零副作用、自定义指令、普通引用、其它版本、独立长按和人工发送，并检查旧 UI 转交入口保持删除。
- `scripts/test_quote_ai_xiaowei_wire.py`：生产 wire/card parser 的请求字段、编号、双 ID、UTF-8、损坏 PB 和资源解析。
- `scripts/test_quote_ai_xiaowei_session.py`：生产 Session 与宿主反射/Xposed 夹具，覆盖真实 marker、专属 observer、SID、早到报告、实例过滤、presentation 及清理。
- `scripts/test_xiaowei_backend_recovery.py`：串行执行 Session、Wire、Store、Coordinator 生产回归，Session 夹具额外把构造 callback receiver 固定为 `null`，并覆盖同线程/跨线程 foreign observer 隔离。
- `scripts/test_quote_ai_xiaowei_store.py`：生产 Store 与真实内存 SQLite SQL/宿主签名夹具，覆盖提交前 baseline、false-route 私有只读水位与释放、构造原因链、中断原样传播、随机编号唯一绑定、trace/sequence、真实卡片联合执行、旧缓存和冲突拒绝。Android openDatabase 边界使用明确夹具，非设备 SQLite/WCDB 联网验收。
- `scripts/test_quote_ai_xiaowei_media.py`：生产下载器与宿主媒体/Android 解码夹具，覆盖结果归属、宿主回调、私有复制、格式尺寸、取消和迟到清理。
- `scripts/test_quote_ai_xiaowei_coordinator.py`：生产 Backend/Coordinator，覆盖无副作用精确准入、report/DB 分层、早到或乱序 final、冲突、single-flight、worker/宿主释放门和私有输入副本。
- `scripts/test_quote_ai_xiaowei_runtime.py`：生产 Runtime/State/Panel 契约，覆盖完整文字快照、终态编辑发送、实际 presentation 转发及取消代次。
- `scripts/test_xiaowei_backend_recovery.py`：在不执行 Gradle 的前提下串行复跑 Session、Wire、Store、Coordinator 四个生产套件，并保留 `build/reports/quote-ai-xiaowei-recovery/result.json` 及子套件日志。
- `scripts/test_quote_ai_feature.py` 验证开关不重装或移除长按菜单、不重建当前运行实例，以及停用/销毁隔离。
- `scripts/test_quote_ai_xiaowei_settings.py` 执行真实设置页、事务、备份和新进程重启；覆盖默认值零写入、非法/失败草稿与生效值分离、回滚、旧回调/ABA、精确版本、原生首入零模型迁移、模型草稿保留及四请求取消。
- `scripts/test_quote_ai_sdk.py` 使用真实 Android 36 SDK 联合编译 Feature、Runtime、模型、客户端、原媒体源、`QuoteAiXiaoweiBackend` 与 `xiaowei/*.kt` 全部生产文件，以及真实 KavaReflector/KavaRef/HookRegistry；Xposed dispatch 和宿主服务为明确签名夹具，不以空 backend 替换待编译生产类。
- `android-single.yml` 的 `quote-ai` 分组执行上述六个新小微套件及既有回归；正式主线签名、R8、资源压缩与 ARM 64/32 构建规则保持。
- 本次零参修复的本地预检覆盖当前 `quote-ai` 全部 35 条命令，另通过完整 Compose 页面、语音面板、DPI、负一屏 SDK 及发布门共 7 项扩展检查；1,155 份生产 Kotlin/Java 源文件在验证前后指纹一致。正式 `8a72e1d` 原 helper 在仓库外编译后稳定违反零参契约，连续 5 次零参数调用产生参数个数异常；修复版通过相同检查。该结果是离线互操作回归，不是手机小微真实业务恢复验收。
- 所有注入式回归均不执行微信真实网络或 native 库；最终 R8 产物核验也不等于设备业务验收。

此前 Session 初始化修复的证据是同一版本的 API 102 Xposed 适配和可复现实验：`ModernXposedRuntime` 从 `chain.getThisObject()` 取得构造拦截 receiver，当前构造夹具把尚未完成构造的 receiver 复现为空；旧 Session 在 constructor before 保存 `param.thisObject`，随后以对象相等性等待 `readyForLifeCycle`，因此该实现路径无法完成专属 observer 生命周期认领。该证据未把“receiver 必为空”提升为 API 102 官方普遍契约。Nice 参考实现没有依赖 constructor receiver，而是在 `readyForLifeCycle` 的具体对象上建立 destructor；现有修复以精确 `c3(d3)` 参数 marker + 线程局部构造栈关联同一请求，并保留外部 observer 原始路径。离线夹具把 constructor receiver 固定为 `null`，另覆盖同线程嵌套和跨线程 foreign observer，9 组 Session 全部通过。本次 v6.5.9 现场 D1 的直接原因则是上节独立记录的反射参数错配，二者不混用。

设备验收应覆盖：账号具备/缺少小微资格，单聊和群聊的引用文字、原图、表情，识图返回文字、生成/编辑图片，编号和 trace 落库，自动 type3 与最终 svrid 的时序，识图文字无 final 后的显式采用与单独发送，取消、超时、页面隐藏、账号切换和迟到回调，以及其它小微会话继续正常展示。
只有在实际结果可见并人工点击发送后检查原会话送达；本地编译、夹具、正式签名 APK 或 Release 发布本身均不能替代这项验收。
