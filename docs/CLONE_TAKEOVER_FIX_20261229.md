# 分身语音／小微接管修复与绘制工作量验证（2026-12-29）

## 范围与证据边界

本轮针对微信 **8.0.80 / versionCode 3220** 的分身宿主上下文、ClassLoader 接线和语音同步拒绝打开路径做窄范围修复，同时减少语音绘制中的重复对象与集合工作量。
主号原有功能入口、开关、人工发送、账号隔离和资源所有权继续保留；8.0.78/3180 的语音旧路径及其它版本原有实现继续保留。

本轮没有设备连接，也没有取得故障现场的分身运行日志或 Perfetto／FrameMetrics trace。
以下缺陷可以通过生产代码和可执行离线回归复现，但这不等于已唯一确定截图中 `XW-S1` 的实际原因，也不保证所有厂商或第三方分身环境均适用。
绘制计数是桌面 JVM 执行生产代码的工作量对照，不是 Android 实机 FPS、ART 对象分配、GC 或帧耗时测量。
正式流水线验收单独记录。

## 小微：固定宿主加载器与分身准入

### 已证实缺口

- [QuoteAiFeature](../app/src/main/java/t/mma/hooks/items/quoteai/QuoteAiFeature.kt) 原先构建 Runtime 时没有显式传递 `FeatureContext.hostClassLoader()`，默认 Backend 依赖 `Context.classLoader`；两者不同的宿主环境可能在已有正确 loader 的情况下仍走错加载器。
- [QuoteAiXiaoweiBackend](../app/src/main/java/t/mma/hooks/items/quoteai/QuoteAiXiaoweiBackend.kt) 原来的主包名硬判断会排除已有宿主入口接纳的改包名分身。
- 原 `XW-S1` 只说明初始化后台接口失败，未区分接口解析、服务初始化、注册、原生句柄和 Hook 安装，单凭截图不足以继续定位。

### 窄修复与保持项

1. Feature 显式构造 `QuoteAiXiaoweiBackend(host, context.hostClassLoader())` 后交给 Runtime；Backend 的描述符准入、消息库 Store、宿主 Session 和 Media 下载器固定使用同一个 loader，任务期间不按 Context 重新选择。
2. 包名准入沿用宿主 `com.tencent.mm` 前缀语义，但版本信息只查询**当前包**，仍必须精确为 `8.0.80/3220`；不查询主包来替代当前分身版本。
3. 准入阶段只做不触发类初始化的加载和精确描述符检查，不读取服务单例、不构造宿主业务对象，也不调用资格、数据库或 JNI 接口；真正任务仍遵守原服务初始化顺序。
4. 当前账号就绪、请求单飞、marker／水位、SID／轮次／trace／卡片归属、取消和清理围栏保持；不引入自动发送，不改回外部模型，也不扩展宿主 ABI 猜测。

源码入口：[Backend](../app/src/main/java/t/mma/hooks/items/quoteai/QuoteAiXiaoweiBackend.kt)、[Store](../app/src/main/java/t/mma/hooks/items/quoteai/xiaowei/XiaoweiMessageStore.kt)、[Session](../app/src/main/java/t/mma/hooks/items/quoteai/xiaowei/XiaoweiHostSession.kt)、[Media](../app/src/main/java/t/mma/hooks/items/quoteai/xiaowei/XiaoweiMediaDownloader.kt)。

### S1 子阶段诊断

[本地错误契约](../app/src/main/java/t/mma/hooks/items/quoteai/xiaowei/XiaoweiContracts.kt)为 `XW-S1` 增加固定子码：

| 子码 | 本地含义 |
| --- | --- |
| A1 | 接口解析 |
| A2 | 宿主服务 |
| A3 | 接收器注册 |
| A4 | 原生句柄 |
| A5 | 安装 Hook |

面板只展示固定阶段、子码和受控异常类别，不拼入宿主错误正文、账号、路径、SQL、请求内容或任意异常类名。
原始 Throwable／cause 链继续交给 `HLog.e(...)`，反射包装异常仍保留真实原因；失败后的通知、取消及清理所有权保持原约束。

## 语音：分身身份与同步拒绝打开时放行原生

### 已证实缺口

- 原 Activity 包名相等判断可能排除同一个宿主 Application 下、Context 包名为另一微信别名的页面。
- 8.0.80 共享播放器因账号尚未就绪等原因同步返回 `show=false` 时，[Feature](../app/src/main/java/t/mma/hooks/items/voicepreview/VoicePreviewFeature.kt) 原先仍返回已消费，导致原生点击被吞掉而面板没有打开；同步抛错路径有同类结果。
- 拒绝打开时，刚建立但尚未交付的 preparation 也需要有明确释放路径。

### 窄修复与保持项

- [Activity 身份判断](../app/src/main/java/t/mma/hooks/items/voicepreview/VoicePanelActivityIdentity.kt)仅在精确 8.0.80/3220 路径允许 Context 别名：宿主与 Activity 包名均有微信宿主前缀，且 `activity.application` 必须与捕获的宿主 Application 为**同一实例**，页面还必须存活。
- 不因前缀相同就接纳另一 Application，不回退查询主包版本；[播放入口](../app/src/main/java/t/mma/hooks/items/voicepreview/VoicePanelMessageClicks.kt)和[菜单入口](../app/src/main/java/t/mma/hooks/items/voicepreview/VoicePanelMenus.kt)共用相同身份规则。
- 8.0.80 floating 路径依据同步 `show` 返回值决定是否消费原点击：同步准入／打开请求拒绝（`false`）或同步抛错时放行原生并保留本地错误反馈；同步返回 `true` 时仍消费。
- [VoiceFloatingRuntime](../app/src/main/java/t/mma/hooks/items/voicepreview/VoiceFloatingRuntime.kt)在同步拒绝页面、账号不就绪或同步打开抛错时释放传入的 preparation；复用既有会话时释放丢弃的新 preparation。
- 当前账号、账号切换 epoch、数据库重新确认、迟到回调、转发前账号复查和文件租约继续保留，不以放宽账号门槛换取分身可用性。
- 8.0.78/3180 沿用原包名身份判断和既有失败消费语义；本轮不改原生 Hook 签名、其它版本入口或全局宿主进程准入。

同步返回 `true` 表示打开请求已被接受，不代表下一帧面板已经挂载。
`openPanel` 先通过 `postOnAnimation` 安排下一帧挂载，再同步返回 `true`；下一帧挂载抛错时保留原错误日志并 `retire`，未实际显示时也 `retire`，均沿用既有销毁／资源清理而不重放原点击。
这是本轮明确保留的异步边界；“同步拒绝打开时放行原生”不扩大为异步挂载失败后的原生重放。

## 性能：保持绘制结果的工作量缩减

### 悬浮时间文字 FontMetrics

[VoiceFloatingPlayerView](../app/src/main/java/t/mma/hooks/items/voicepreview/VoiceFloatingPlayerView.kt)改为 View 内复用一个 `Paint.FontMetrics`，每次设置绘制字号后用 `getFontMetrics(reused)` 更新，不再通过分配式 getter 反复创建对象。

[完整新旧 View 回归](../scripts/test_voice_floating_player.py)已执行 **4 样式 × 3 缩放（0.5／1／2）× 3 时长（0／185000／Int.MAX_VALUE）= 36 配置**，每配置分别绘制 240 帧。
对照版本只恢复旧的 FontMetrics getter，其余生产 View 保持一致；文字、x/y、字号、颜色、时间胶囊、关闭圆和 arc 绘制计数逐项相同。

| 每配置、初始化完成后 240 帧 | 旧 FontMetrics 构造次数 | 新构造次数 |
| --- | ---: | ---: |
| 胶囊／标准／唱片，各样式 | 240 | 0 |
| 横条 | 480 | 0 |

### 8.0.80 波浪 Path 直接累积

[VoicePreviewPanelDialog](../app/src/main/java/t/mma/ui/miuix/VoicePreviewPanelDialog.kt)只在当前包精确为 8.0.80/3220 时，为每条时间轴记住一个 Path，逐帧 reset 后按原公式直接累积坐标，去掉该分支的 `map` 点集合、`drop(1)` 副本及每帧新 Path。
旧 `timelineWavePoints` 和 `drawTimeline` 函数完整保留，回归逐块校验它们与固定 Git 基线相同；其它版本及版本读取失败时继续走旧分支。

可见性／ready／剩余时长的动画门控、1.6 秒相位周期、播放直线、波浪透明度、描边、两端收束、进度标记、拖动及无障碍语义保持。
暂停时只要仍可见、已准备且还有剩余，波浪继续原有动画；后台、销毁和已到末尾停止帧循环。

[波浪完整回归](../scripts/test_voice_panel_geometry.py)固定基线 `e6bbfa61fec03803b27cbe3c1a29f842c414e2b1`，已通过：

- 17,856 组 raw-float 有序 Canvas／Path／颜色／描边／端帽轨迹逐项等价。
- 3,706 组波形边界、72 次重复 Path 清空／复用帧、93 项精确版本／SDK／读取失败门控。
- 原 23,760 组 timeline、1,296 组波形边界、70 组 seek、968 组居中模型及 33 项负向变异。

以下为暂停位置 250、总时长 1000 的 **120 帧生产函数执行计数**：

| 宽度 | 旧 Path 构造 | 旧 map 调用／处理点 | 旧 drop 调用／复制项 | 新 Path／map／drop | 新 reset |
| --- | ---: | ---: | ---: | --- | ---: |
| 360px | 120 | 120／16,320 | 120／16,200 | 0／0／0 | 120 |
| 4096px | 120 | 120／184,440 | 120／184,320 | 0／0／0 | 120 |

两种宽度的 `lineTo` 分别仍为 16,200 和 184,320 次，绘制坐标及顺序相同，没有通过减少采样点降低工作量。
记录器自身分配排除在这些计数之外；Compose `Offset` 是值类，构造调用次数不能直接换算 ART 堆对象数。

## 回归状态与复跑入口

本轮源码稳定后，负责代理已完成以下相关回归，最终执行均通过；最后补跑的 runtime／SDK 与 recovery／media／Kava 八个入口另有明确 `exitCode=0` 记录。

| 验证项 | 已确认结果／入口 |
| --- | --- |
| 公共边界 | [账号刷新](../scripts/test_wechat_account_refresh.py)、[精确反射签名](../scripts/test_kava_reflector_signatures.py)、[内存压力回调](../scripts/test_memory_pressure_callbacks.py)、[并行 CI 门禁](../scripts/test_ci_regression_parallel.py)、[统一发布约束](../scripts/test_unified_release.py)五项通过 |
| 小微定向 | [Feature](../scripts/test_quote_ai_feature.py)64 断言；[Coordinator](../scripts/test_quote_ai_xiaowei_coordinator.py)26 场景／386 断言；[Session](../scripts/test_quote_ai_xiaowei_session.py)12 组通过 |
| 小微／通用 runtime | [Native Backend](../scripts/test_quote_ai_native_backend.py)1,033 断言；[Handoff](../scripts/test_quote_ai_xiaowei_handoff.py)173；[小微 runtime](../scripts/test_quote_ai_xiaowei_runtime.py)682；[通用 runtime](../scripts/test_quote_ai_runtime.py)2,059，全部通过 |
| 小微数据链路 | [Wire](../scripts/test_quote_ai_xiaowei_wire.py)4,333 项检查／207 个独立 protobuf 向量；[Store](../scripts/test_quote_ai_xiaowei_store.py)48 用例／353 断言，另含 Store／Wire／Coordinator 集成及 Markdown 6 个 SQLite 场景，全部通过 |
| 小微恢复与媒体 | [Recovery](../scripts/test_xiaowei_backend_recovery.py)的 Session／Wire／Store／Coordinator 四套全部通过；[Media](../scripts/test_quote_ai_xiaowei_media.py)119 断言及真实 Android36／Kava 类型编译通过 |
| 小微 SDK 与反射边界 | [SDK](../scripts/test_quote_ai_sdk.py)84 项公共签名检查、33 个生产源文件／27 个主类输出，覆盖全部 6 个小微生产文件；[Kava](../scripts/test_kava_reflector_signatures.py)41 断言、5 个旧助手负对照及 cause identity 检查通过 |
| 语音入口与同步拒绝放行 | [8080 点击／菜单](../scripts/test_voice_panel_8080.py)、[完整 Feature runtime](../scripts/test_voice_panel_runtime.py)、[悬浮所有权与 View](../scripts/test_voice_floating_player.py)通过 |
| 语音行为 | [生命周期](../scripts/test_voice_panel_lifecycle.py)、[转发](../scripts/test_voice_panel_forward.py)、[完整几何与工作量对照](../scripts/test_voice_panel_geometry.py)通过 |
| 语音周边 | [播放器](../scripts/test_voice_panel_player.py)、[音频准备](../scripts/test_voice_panel_audio.py)、[加密封装](../scripts/test_voice_panel_encrypted.py)、[悬浮封面](../scripts/test_voice_floating_artwork.py)、[风险提示](../scripts/test_voice_panel_warning.py)通过；[native 配置约束](../scripts/check_voice_panel_native_apk.py)以无 `--apk` 模式通过生产 profiles／菜单／message accessor 检查，未执行宿主 APK 或设备 |
| 真实 SDK 编译 | [离线 UI SDK 检查](../scripts/check_voice_panel_ui_sdk.py)完整生产目标通过 Android36／Compose／Miuix 编译；不执行 Gradle |
| 语音源码契约 | [源码契约](../scripts/test_voice_panel_contracts.py)已同步新增时间轴参数，保留原布局／ready／visible 约束并补充精确门控、Path 复用和双绘制分流；28 项负向变异全部检出，完整几何与生命周期重跑通过 |

语音代理最终独立执行的 11 个入口均退出 0：上表“语音入口与同步拒绝放行”3 项、“语音周边”6 项，加上生命周期与账号刷新。
转发与真实 UI SDK 由 lead 整合执行，源码契约与完整几何由波浪代理执行；这些结果分别记录，不计为语音代理重复执行。

本轮新增行为嵌入原有无参入口，[正式 workflow](../.github/workflows/android-single.yml)的 voice／quote-ai 分组继续执行全套。
几何回归的 `--equivalence-only`／`--baseline-only` 只用于局部诊断，正式分组保持无参，默认读取 `HCHAT_REGRESSION_BASELINE`（CI 为 `HEAD^`）后固定解析为完整提交再提取原生产函数。
本地 UI SDK 检查依赖预先存在的真实 Compose 工具链，未新增 CI 依赖准备或修改工作流；正式 APK 继续由原流水线完整编译。

```sh
# 本地整合固定本轮修复前基线；全套运行，不加快速／仅基线模式。
HCHAT_REGRESSION_BASELINE=e6bbfa61fec03803b27cbe3c1a29f842c414e2b1 \
  python3 -B scripts/test_voice_panel_geometry.py
python3 -B scripts/test_voice_panel_8080.py
python3 -B scripts/test_voice_panel_runtime.py
python3 -B scripts/test_voice_floating_player.py
python3 -B scripts/test_voice_panel_lifecycle.py
python3 -B scripts/test_voice_panel_forward.py
python3 -B scripts/test_voice_panel_contracts.py
python3 -B scripts/check_voice_panel_native_apk.py
python3 -B scripts/test_voice_panel_player.py
python3 -B scripts/test_voice_panel_audio.py
python3 -B scripts/test_voice_panel_encrypted.py
python3 -B scripts/test_voice_floating_artwork.py
python3 -B scripts/test_voice_panel_warning.py
python3 -B scripts/check_voice_panel_ui_sdk.py --offline
python3 -B scripts/test_quote_ai_feature.py
python3 -B scripts/test_quote_ai_xiaowei_coordinator.py
python3 -B scripts/test_quote_ai_xiaowei_session.py
python3 -B scripts/test_quote_ai_native_backend.py
python3 -B scripts/test_quote_ai_xiaowei_handoff.py
python3 -B scripts/test_quote_ai_xiaowei_runtime.py
python3 -B scripts/test_quote_ai_runtime.py
python3 -B scripts/test_quote_ai_xiaowei_wire.py
python3 -B scripts/test_quote_ai_xiaowei_store.py
python3 -B scripts/test_quote_ai_xiaowei_media.py
python3 -B scripts/test_xiaowei_backend_recovery.py
python3 -B scripts/test_quote_ai_sdk.py
python3 -B scripts/test_wechat_account_refresh.py
python3 -B scripts/test_kava_reflector_signatures.py
python3 -B scripts/test_memory_pressure_callbacks.py
python3 -B scripts/test_ci_regression_parallel.py
python3 -B scripts/test_unified_release.py
git diff --check
```

## 后续设备验收与发布

- 在主号及实际分身分别记录当前包版本、主进程、宿主 loader 来源和完整失败 cause；S1 失败时按 A1～A5 子阶段核对，不凭截图推定某一阶段为唯一根因。
- 核对接管成功、账号尚未就绪等同步拒绝打开时放行原生、下一帧挂载异常的既有清理边界、关闭重开、账号切换、转发取消与确认，以及主号其它已有功能入口。
- 在同一设备、页面、刷新率、配置和操作下对比优化前后帧耗时／trace，区分布局、绘制、渲染提交与后台工作；现有离线计数不作掉帧或 FPS 改善承诺。
- 不在本记录预填新版 tag／SHA；APK 版本、官方签名、双 ABI、R8／资源压缩、下载摘要与同提交压缩映射由[正式流水线验收](BUILD_PIPELINE.md)单独记录。
