# 自动勾选合并

## 需求和入口

独立功能 `auto_merge`，显示名“自动勾选合并”，默认关闭。聊天分组、新功能、搜索和已开启聚合复用同一个 Provider 与配置开关；设置沿用现有 Miuix 页面和导航。

最终计数要求：在聊天相册中，已选照片和视频合计达到3项时自动勾选“发送后合并展示”。支持纯照片、纯视频、照片视频混选。少于3项时模块不操作，是否取消由微信原生逻辑决定。模块不点击发送按钮。

手动取消勾选后不立即抢回；下次原生选择刷新完成时，若仍满足条件会再次自动勾选。微信原生不允许合并、隐藏合并项、特殊媒体过滤或业务限制仍然生效，不绕过宿主限制。

## 逆向依据和兼容边界

当前保留已核实的微信8.0.78/3180、8.0.80/3220双 profile；本轮新增适配只对8.0.80/3220生效。运行时严格检查 versionName 与 versionCode 的组合，每个入口在安装前完整解析自己的字段和方法类型。8078保留两个旧页面整体预解析；8080将两个旧页面与新版 picker reducer 分别解析、分别安装，任何一个入口失败不再连带阻断另外两个。不将这些混淆名称套用到其他版本；未适配版本会停止安装并记录 HLog 错误。8.0.76/8.0.77本地存在部分材料，本次未完成横向适配；项目约定其他默认版本未取得本功能完整证据。相同版本的其他ABI、热更新变体也没有实机验证。

证据来自本轮静态抽取的微信 APK DEX 与 JADX 输出：

- 微信 8.0.78 APK：`C:\Users\Administrator\AppData\Local\Temp\微信8.0.78.apk`，相关抽取 DEX 位于 `C:\Users\Administrator\AppData\Local\Temp\hchat-audit-dex\wx78-classes10.dex`，页面 JADX 输出为 `C:\Users\Administrator\AppData\Local\Temp\hchat-audit-out\Album78.java` 与 `Image78.java`。
- 微信 8.0.80 APK：`C:\Users\Administrator\AppData\Local\Temp\微信8.0.80.apk`，相关抽取 DEX 位于 `C:\Users\Administrator\AppData\Local\Temp\hchat-audit-dex\wx80-classes10.dex`，页面 JADX 输出为 `C:\Users\Administrator\AppData\Local\Temp\hchat-audit-out\Album80.java` 与 `Image80.java`；任务类输出为 `C:\Users\Administrator\Documents\deepseek-harness\default-workspace\.toolchain\jadx-v5-new\task80-full\sources\db3\e0$$e.java` 与 `s3$$k.java`。

78 证据对应原始逆向材料中的：

- `smali_classes10/com/tencent/mm/plugin/gallery/ui/AlbumPreviewUI.smali`：`y8(int)`在选择刷新后异步计算可合并数量；`k7(AlbumPreviewUI)`将数量交给主线程 `l93.c0$$f.run()`。该任务少于3项时取消勾选并隐藏选项，满足时执行原生展示。模块在该任务完成后判断当前已选媒体，不重做文件大小、GIF等原生过滤。
- 相册页字段：`m`适配器的`g`是已选 MediaItem；`j2`合并容器、`k2`勾选框、`i2`实际发送状态。
- `smali_classes4/l93/q0.smali`：容器点击翻转`i2`并同步`k2`。发送结果通过`key_send_as_media_group`传递。
- `smali_classes10/com/tencent/mm/plugin/gallery/ui/ImagePreviewUI.smali`：`d8()`异步计算条件，`l93.q3$$h`调用`l7()`，随后主线程`l93.q3$$k.run()`刷新显示与取消状态。模块在最后一个任务完成后执行。
- 预览页字段：`n`是媒体对象列表，`m`是已选路径；计数时按`MediaItem.e`与已选路径交集过滤，避免把未选预览项计入。合并字段为`U1/V1/T1`，点击监听`l93.z3`同步实际发送状态和勾选框。
- `GalleryItem$MediaItem.getType()`：1是照片，2是视频；其他类型不计入触发数量。

8.0.80/3220 使用独立 ABI profile，不能复用 8.0.78 字段：

- `AlbumPreviewUI` 的任务类为 `db3.e0$$e(AlbumPreviewUI,int,int)`，无参 `run()` 调回 `AlbumPreviewUI.I7(AlbumPreviewUI,int,int)`；合并容器、勾选框、发送状态分别是 `l2:View`、`m2:CheckBox`、`k2:boolean`，适配器仍从页面 `m:db3.a` 的 `g:List<MediaItem>` 读取已选媒体。JADX 输出将该 DEX 字段 `m2` 显示为 `f710m2`；运行时按 DEX 成员名反射。
- `ImagePreviewUI` 的任务类为 `db3.s3$$k(ImagePreviewUI,int,int)`，无参 `run()` 执行异步计数结果；合并容器、勾选框、发送状态分别是 `V1:View`、`W1:CheckBox`、`U1:boolean`，预览媒体列表为 `n`，已选路径仍为 `m`。
- 80 任务类和字段均在各入口完整解析后才安装 Hook；任何 profile 字段、任务类、任务 `d` 参数或成员类型不匹配只停止该入口，避免把 78 的 `j2/k2/i2`、`U1/V1/T1` 误用于 80，同时保留另外的并行业务入口。

旧相册View路径同时要求聊天来源为3、`GalleryUI_ToUser`非空、主线程、Activity未结束/销毁、合并容器原生可见且可用、勾选框可用且当前未勾选。8080的Album页读取宿主初始化完成的`R1:int`，其他旧路径继续要求Intent的`query_source_type == 3`。只调用合并容器`performClick()`，并检查布尔状态和勾选框同步；不单独改写勾选框或绕过宿主展示条件。现代picker按下述宿主线程计算纯状态，不复用旧View路径的主线程约束。

### 8080补充修复：真实来源、异步版本和独立入口

本轮重新核对同一APK的原始DEX和页面输出，复现并修正三个局部缺口：

1. `AlbumPreviewUI.onCreate`首次创建时按`getIntExtra("query_source_type", 3)`初始化`R1`，重建时改从Bundle的`constants_key_query_source`恢复；旧模块却在刷新后重新读Intent并把缺省值当成-1，导致缺少该extra但宿主确认为聊天的页面被跳过，也忽略恢复后的真实业务来源。现在仅8080 Album使用`R1:I`为权威来源，既接纳宿主默认3，也继续拒绝恢复为其他来源的页面；`ImagePreviewUI`原生`getIntExtra(..., 0)`没有相同缺省约定，因此保持原guard，未一并放宽。
2. 旧任务的`e:I`保存计算版本、`f:I`保存原生过滤后的可合并数量。Album的`I7`先比较任务`e`与`v2:I`，Image任务先比较`e`与`x2:I`，版本失效即返回。原after-Hook此前仍可能在这个空返回之后点击残留可见容器；原生数量不足时Album隐藏动画也可能还未结束。现在仅8080复核版本一致和`f>=3`，再执行已有原生可见/可用和当前媒体计数校验，淘汰过时或原生不满足阈值的结果。
3. 8080原先在尝试新版picker前预解析两个旧页面，任一旧页面字段/任务缺失都会提前抛出，连带阻断已核实的新版入口。现在分别解析、安装和登记资源；单入口安装失败按入口记录HLog并继续其余入口，三个都失败才使本次启用失败。8078的既有整体预解析及行为保持。

静态依据：本机`Album80.java`的357–374行、4441–4469行和`Image80.java`的2775–2780行；原始DEX确认`AlbumPreviewUI.R1:I`、`v2:I`，`ImagePreviewUI.x2:I`（后两项volatile），以及`db3.e0$$e`/`db3.s3$$k`的`d:Activity`、`e:I`、`f:I`。`e0$$e.run()`调用`I7(d,e,f)`，`s3$$k.run()`在更新前检查版本。新增绑定字段仅用于精确8080，不套到8078。

### 8080失效根因：新增 picker 与旧相册并行可达

原实现只调查了 classes10 的旧 gallery 页面；8080聊天新增独立 picker，正常进入此分支时不会执行上述 `db3` 任务。旧任务类和字段本身并未失效，删掉旧路径或只改字段名都不能解决问题。

本轮从同一8.0.80 APK的 classes5、classes11、classes4 交叉核实：

1. classes11 的 `com.tencent.mm.ui.chatting.h4.Y(boolean,int,int,int,int,String,String,Intent)`，`false` 分支调用 `com.tencent.mm.pluginsdk.ui.tools.q7.g(...)`保留旧相册；`true` 分支日志为 `trySelectPicFromMMGalleryWithExperienceOpt`，构造 `ChattingLocalMediaPickerFeatureArguments`，创建 `LocalMediaPickerUI` Intent，写入 `local_media_picker_feature_provider` / `local_media_picker_feature_arguments` 后调用 `startActivityForResult` 或 callback target 的 `startActivity`。这不是仅凭新类存在推测入口。
2. classes5 的 `ChattingLocalMediaPickerFeatureProvider.createFeatures`创建 `tx3.w2` 聊天 reducer，并把同一个状态源交给原图 feature `tx3.v1` 和合并 feature `tx3.d1`。`LocalMediaPickerUI`与`preview.LocalMediaPreviewUI`通过同一个 `wx3.q2` session和跨页面状态桥共享聊天feature。
3. `tx3.w2.l(...)`先根据聊天目标、GIF、文件投递等原生条件计算 `tx3.e`（SelectionChanged）；`tx3.q.d(tx3.r2,tx3.e)`按原生可用数量 `>=3`及 canShow 得到合并可见状态，不是简单按预览列表长度显示。
4. `tx3.w2.d(eg5.a,eg5.d)`先完整处理 SelectionChanged、原图验证/发送取消等状态与effects；`tx3.c.b`为原生 MediaGroupClicked action。其原生分支仅在合并可见、原图验证IDLE、发送IDLE时翻转实际发送状态。
5. `tx3.z0`将 `r2.i/r2.m`映射到合并UI，`tx3.y0`调用 `LocalMediaPickerMediaGroupBarView.setMediaGroupChecked`；发送规划读取的也是 `r2.m`。仅改 View 的checked会脱离实际发送状态。

8080专属 Hook 在 **SelectionChanged reducer 返回后、状态中心消费前** 工作：检查 `toUser`非空、原生filtered count `h>=3`、原生可见 `i`、未选 `m`、原图验证/发送均IDLE，调用宿主 reducer 的原生 MediaGroupClicked，再用宿主 `Transition.copy$default`仅替换状态，并原样保留原 SelectionChanged 的effects列表引用。此操作保持宿主原有计算线程，具体原因见下一节。既不重做原生媒体过滤，也不直接写final状态字段、不发送、不修改发送计划。手动点击取消是另一action，不触发自动勾选；只有后续原生选择刷新或页面重新挂载才重新判断。

精确 DEX ABI（已直接核对原始表，未采用JADX显示别名）：

| 成员 | DEX签名/字段 |
| --- | --- |
| reducer | `tx3.w2.d(Leg5/a;Leg5/d;)Lcom/tencent/mm/sdk/statecenter/enhanced/l;` |
| reducer参数 | `tx3.w2.a:ChattingLocalMediaPickerFeatureArguments`，`getToUser()Ljava/lang/String;` |
| 原生选择action | `tx3.e`，原生点击单例 `tx3.c.b:Ltx3/c;` |
| reducer状态 | `tx3.r2.h:I` count、`i:Z` visible、`m:Z` checked、`n:Ltx3/e1;` validation、`o:Ltx3/j2;` sending |
| 两个IDLE常量 | **`tx3.e1.d` / `tx3.j2.d`**；JADX把它们显示成IDLE，真实字段名并不是IDLE |
| transition | `enhanced.l.a:Leg5/a;`、`b:Ljava/util/List;` |
| transition copy | `enhanced.l.a(Lenhanced/l;Leg5/a;Ljava/util/List;ILjava/lang/Object;)Lenhanced/l;`，mask=2保留effects |

局部逆向产物位于工作区未跟踪目录 `.toolchain/gallery-8080`：`ChattingGallery80.java`（启动分流1028–1180行）、`ChattingArguments80.java`、`GroupBar80.java`、`OriginalPhase80.java`/`SendPhase80.java`（fallback校验真实枚举字段），以及 `dex5/sources` 内的provider、`tx3/w2.java`、`q.java`、`r2.java`、`z0.java`/`y0.java`和transition。它们仅作本机证据，不提交第三方反编译源码。

原始DEX SHA-256：

- classes5：`b2e423ff8c558759592644362ae33b977ae0e7ed55c5ffe663af319d8c1bf7b8`
- classes11：`b1168447015341f2226500557f6a26884a188533058d5a3d4a826125e8516659`
- classes10：`db838be3243ff483953da52d733d2a96d82d24a207c029754b837a76380e2faf`

classes5全量JADX导出有其他类的23处反编译错误；本功能相关调用点、字段和方法已单独核对，状态枚举额外核对原始DEX表与fallback输出。没有将全量反编译exit 1描述为完整无错输出。

### 半屏“最近项目”反例：后台状态计算与恢复旁路

用户提供的反例是在聊天底部半屏“最近项目”中选择3项，原生合并项可见但未勾选。该UI可由同版资源表直接对应：`0x7f106d19(string/q21)`是“最近项目”，`0x7f106d13(string/q1v)`是现代picker的“发送后合并展示”。设置页残留“仅微信8.0.78”是当前源码也存在的旧文案，单凭它不能判定用户仍装旧版；本轮同步改为准确的两个精确profile。

本轮从同版classes5/16/8/主DEX继续追踪实际事件，而非只重复直接调用`w2.d`的fixture：

1. `w2.f(fx3.o0,eb6.l)`挂载surface时先调用`q(q.d(current,l(selection,session)))`直接恢复选中状态，**不经过**`w2.d`；随后注册`u2/v2`，选择或媒体信息变化才派发`SelectionChanged`。因而已有三项的恢复/重复打开存在独立漏边。
2. `u2.invoke(List)`/`v2.invoke()`调用传入dispatch；`fx3.k`转到`enhanced.h.z4(eg5.d)`。`h.z4`使用`nf5.i.a`即`launchDefault`，进入`LifecycleScope.d`；它使用`f()`返回的专属dispatcher，`nf5.k.invoke`在默认threadCount=1时调用`t0.d.p(scopeName)`创建执行器。
3. `enhanced.d.invokeSuspend`在此工作线程遍历注册reducers；`fx3.i.invoke`进一步调用`w2.d`。它先替换状态/执行processors，之后才通过`nf5.i.c`即`launchMain`发布UI观察。旧Hook错误要求`Looper.myLooper()==main`，因此真实后台选择事件被跳过；之前fixture在主线程直接调reducer，把错误约束验证成了“正确”。
4. 修复仅移除现代picker纯状态计算的主线程拒绝，不转发线程、不异步重放事件、不操作View；原生所有过滤、验证、发送busy状态仍被校验。结果仍在宿主提交前产生，原effects对象保持同一引用，避免排队后读取旧选择。
5. 恢复旁路只在具体`w2.f`同步调用帧中拦截同一实例`w2.q(tx3.r2)`的入参，复用同一原生点击reducer计算。线程局部栈在after（含异常）清理；普通`q`、跨实例发布和手动反选不触发。三个modern Hook安装任一步失败会回滚已安装句柄，其余两个旧页面保持可用；关闭期间再次检查scope/prefs并丢弃模块结果。

新增精确ABI是`w2.f(Lfx3/o0;Leb6/l;)V`、`w2.q(Ltx3/r2;)V`。本机独立有界提取位于未跟踪`.toolchain/album-half-8080/sources`：`enhanced/h.java:117`、`enhanced/d.java:92`、`sdk/coroutines/LifecycleScope.java:59`、`nf5/i.java:9`、`nf5/k.java:19`；selection/attach证据继续使用`gallery-8080/dex5/sources/tx3/w2.java:729`及`u2/v2`。提取只读取同版明文DEX，未执行微信代码。

生产旧实现`dad5f70`可通过测试环境变量`HCHAT_AUTO_MERGE_PICKER_SOURCE`替换指定picker源码，在新增Main→工作线程→reducer→Main发布fixture的三项断言处失败；当前实现通过。该反例与直接设置`Looper.mainThread=false`不同，fixture真正使用独立单线程执行器，并从半屏surface observer入口发事件。

## 生命周期和开销

`PreferenceRuntimeOwner`监听唯一开关键，启用时安装两个精确旧任务Hook，8080另外安装聊天reducer/attach/publish三个具体Hook，关闭时通过`FeatureResourceScope`和`HookRegistry.unhook`全部释放。功能销毁时移除配置监听并清理Hook。已排队宿主任务、已取得的旧回调经过关闭检查后不会继续自动勾选。8080任何一个入口的合约解析或Hook安装失败只报告该入口错误，其余已核实的入口继续安装；8078保留原有完整profile解析失败整体回退。

不新增线程、轮询、全局View Hook或磁盘运行缓存，不持有Activity集合。反射成员在每次启用时解析一次，运行时只遍历当前选中媒体/预览列表。错误每个启用周期仅报告一次，走HLog.e。

## 配置备份

普通用户库：`Hchat_auto_merge_config`；键：`auto_merge_enable`；默认false。通过`HchatStorage.preferences`自动纳入统一v2备份，不新增专属导入导出路径。

运行状态仅驻留内存，不写入用户配置。本功能无外部受管理资源。备份测试创建名为`Hchat_auto_merge_method_cache`的模拟运行库，验证运行库被排除，生产实现不创建此缓存。

## 已完成验证与剩余边界

- `python scripts/test_auto_merge.py`：执行实际功能、运行时、配置类、Provider和生命周期Owner源码；Android、Xposed、宿主对象、反射适配器和存储使用明确JVM桩，**71条执行时断言**通过。覆盖8.0.78的1/2/3/4项、两种照片视频混选、纯视频、未知类型、预览已选路径、原生状态同步、重复回调、手动取消、业务/可见/线程/销毁边界、默认关闭、20次启停和销毁释放，以及未适配版本停止安装。
- `python scripts/test_auto_merge_80.py`：先运行上述71条旧版回归，再编译并执行实际8080旧Album/Image与新版reducer Hook、原图Hook和生命周期源码，**151条执行时断言**（合计222条）通过。新增半屏surface observer→实际独立worker→reducer→主线程UI发布、三项临界/反选后重选、metadata刷新、恢复和重复打开、跨实例发布隔离、后台合并取消、点击中关闭开关、modern部分安装失败回滚；effects原引用保持。旧8080相册/原图/来源/异步/filtered count/验证/send busy/空目标/20次启停/精确版本均保留。将正式旧picker源码注入新增fixture时，在worker第三项断言失败，当前源码通过。JVM里的微信业务对象和statecenter是明确还原调度边界的fixture，不是执行APK。
- `python scripts/test_auto_merge_sdk.py`：完整9份原图/合并生产源码对SDK36直接编译通过。本工作区没有已有项目编译ABI，实际走明确的core/dependency source fixture；若存在ABI脚本才走实际核心源码/缓存依赖路径，输出会说明所用模式。不能把当前fixture编译称为完整工程依赖编译或Android构建。
- `python3 scripts/tests/config_backup/archive.py`：实际HchatStorage和HchatConfigBackup配合文件存储/Android桩执行ZIP导出导入，使用实际AutoMergeSettings常量；默认关闭、true/false往返、运行库排除通过，原有归档回归通过。
- 本轮`git diff --check`通过；不改动其他团队成员的文件，不运行本地Gradle，不提交或推送。

本轮源码与定向回归不构成微信进程实测；真实选图/预览切换、发送后的合并结果和真实微信 Hook 时序仍需新版 APK 验收。JVM 与 SDK 检查只验证 fixture、源码编译和局部 ABI 合约。
