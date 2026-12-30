# 微信 8.0.80/3220：原版设置与界面冷启动异常隔离

## 范围与结论

本轮新增行为只针对精确微信 `8.0.80 / versionCode 3220`，其它版本保留原入口、重试与异常语义。涉及负一屏、莫奈引擎、全局背景及背景美化，不将 Hchat 全设置应用改造成 WeKit，也不重写原负一屏冻结 UI。

用户报告的“负一屏开关不生效”和首次启动外观缺失，本轮未通过 ADB 或真机复现。正常基线 `2baef5eac86600a0d3addeb40624ef1a125ad6b8` 的完整 Runtime 正常用例本就通过；已核对 3220 的 `Q7` getter 与 `FrameLayout` parent 正确。以下结论区分确定的故障注入传播链与仍需设备验收的实际效果，不把候选时序直接宣称为用户现场根因。

## 原版功能设置入口

- 精确 3220：已有 **实用 → 美化 → 主页侧滑面板**，默认关闭；列表与全局搜索使用原 `FeatureRow` 的 `SwitchFeature` 分支，整行切换一次，无专属三级页。
- 复用原 `SwitchWidget`，不叠 Miuix 点击层、箭头、分隔线或卡片；其他功能的连续片段保持原顺序及原卡片。
- 深链和程序打开只归一到现有美化分类、定位该行，零偏好写入；开关点击只写现有 `KEY_ENABLE`，不触及布局、头像和隐藏标题。
- 负一屏内部齿轮、进入编辑模式和卡片设置继续原状态机：卡片配置归草稿，顶栏配置即时保存。其它版本仍走旧 Miuix 页。
- 原 17 个 UI/控件正文与三语言 570 项资源冻结不变，新增行逐字比对原 Switch 分支。来源及精确保真边界见 [负一屏原版迁入](HOME_SIDE_PANEL_ORIGINAL.md)。

## 负一屏：可选失败不再连带拆除侧栏

修前故障注入可稳定变红的传播链有三类：

1. Feature 的快捷已读、原生数据、lifecycle、chat 或 current-activity 任一可选步骤抛错，外层 catch 整体 stop，导致本已可用的侧栏也被释放。
2. 可选 Compose 顶栏构造异常传播到 Session 级清理，Drawer 与右划入口一起被撤销。
3. Runtime bootstrap 查询 current-activity API 抛错，中断后续原生 accessor 发现，即使原生当前 Activity 可获得也不继续。

正式旧 HEAD 的完整 Feature 对照另有 145 项 baseline 检查通过，确认五个可选故障在 cold/warm 两种路径都触发旧有 whole-UI stop；这是旧故障行为的确认，不是修复后的 162 项行为与八个负控。

精确 3220 现逐 stage 捕获并保留原始 Throwable，隔离可选能力失败；必需 Runtime 安装返回 false 或抛错仍清理本次资源，但必须核对同一 owner，防止重入期间旧调用销毁新 owner。关闭或销毁后迟到资源按原 scope 所有权释放。

顶栏失败保留已挂载 Drawer，右划入口仍可用；仅真实 layout/resume 事件触发、且距失败至少 1500 ms 才补装，不新增定时轮询。current API 抛错记录原异常后继续原生发现，维持原最多 40 次有界 bootstrap。其它版本保持原安装顺序和错误传播语义。

## 莫奈：Application 阶段只恢复已有缓存

在 `Application.after` 中、初始化线程启动前，只有精确 3220、API ≥ 30、主进程且 Terms 已通过时才尝试早恢复。早恢复要求已有 binding 缓存与 table 缓存同时命中并通过当前 runtime/fingerprint 核验；miss 路径不执行 Dex 定位、表构建、prune，也不改写用户 enabled 配置，仍交后续正式初始化处理。

正式初始化在同一 Application、ClassLoader 与 fingerprint 一致时 adopt 早恢复 owner，避免重复 detach/attach；身份或指纹变化不误收旧 owner。失败与停用路径仍按所有权释放。

**cache-only 不等于零 IO。** 早恢复可能包含 PackageManager、文件 stat、JSON、ZIP 与 runtimeKey 计算，runtimeKey 还可能递归访问相关元数据；没有将该路径宣称为无磁盘访问或零主线程成本。

## 全局背景与背景美化

### 全局背景

精确 3220 的首轮解码返回 null 后以 80 ms 做有限补偿；每 revision 一轮最多两次解码、最多三轮，合计上限六次，resume 补偿预算为两次。generation 与独立 identity token 共同核对任务和 receipt，拒绝旧 callback、同 revision ABA、停用或更换图片后的迟到回灌；旧版本不增加本轮 retry。

### 背景美化

精确 3220 通过 preload 与 resume 补装 Hook，六个 installer 均逐项执行，单项抛错不阻断其余项。legacy 分支保留原有顺序、首项异常后的原传播/中止语义，不把 3220 隔离逻辑扩展到其它版本。

## 测试矩阵与证据边界

| 回归入口 | 执行内容与边界 |
| --- | --- |
| `test_wekit_panel_original.py` | 原 17 UI/控件正文及 570 资源冻结；真实 SDK/K2/Compose 原版生产源码闭包、模型与桥接。编译、JVM 与设备视觉分别计证。 |
| `test_wekit_panel_settings.py` | 新原开关分支逐字保真、完整适配与原控件 SDK 编译、四个完整 caller 函数闭包及实际路由/分段/开关逻辑执行；不是整个约 5.7 万行设置页面。默认固定哈希、可选本地 reference，Miuix/SDK 路径支持 CI 环境变量。 |
| `test_wekit_settings_shell.py` | 实际 shell 初始化/openFeature 与 Part03 原版路由分支片段，执行旧版隔离、深链不切换等逻辑及可执行负控；不是全 Miuix 页编译。 |
| `test_home_side_panel_3220_attach.py` | 完整生产 Runtime/Drawer/Host/手势，真实 Kava；Android、Xposed、Compose 宿主边界使用 double。同冻结 fixture 的正常旧 HEAD normal 85 项加 3180 legacy 10 项已通过，toolbar/current 两专项分别修前红；故障注入与生产/变异体结果分别记录。 |
| `test_home_side_panel_feature_start.py` | 完整生产 Feature、真实 FeatureResourceScope/Kava；Runtime、原生数据和公共 API 等协作者是可控 double，覆盖可选阶段、mandatory false/throw、重入 owner 与清理。 |
| `test_monet_cold_start.py` | 完整生产 MonetRuntime/MonetRuntimeTables/MonetEngineFeature 的真实编译/JVM 回归；包含缓存命中/miss、早恢复 adopt、旧版隔离和三个实编负控。Android/宿主/外部服务由明确 fixture 边界提供。 |
| `test_globalbackground_cold_start.py` | 完整 GlobalBackgroundRuntime，当前 11 组行为与三个可执行 mutant；Beauty 为五个核心完整方法抽取、五组行为（含 legacy throw 后续不执行且 gate 保持已消费），不是完整 Beauty 类或整 SDK 应用编译。 |
| `test_ui_cold_boot.py` | 六个真实 Java 完整启动方法组成闭包，验证启动先后、进程过滤与 installer 委托隔离，并执行三项 mutant；Android、Xposed、具体 installer 与异步 Thread 调度为可观察 double，莫奈版本/API/Terms/cache 内部门槛由独立莫奈 suite 验证，不把外围宿主 fixture 当成完整微信进程。 |

下表记录已完整收集的最终结果，不以早先单项运行数拼成整轮“全通过”数字。源码保真、完整生产类执行、函数闭包、fixture 边界、可执行负控各自说明，不相互替代。

### 本轮已确认的最终离线结果

以下为最终验证实际收集到退出码 0 的项目，不与旧 HEAD 正常基线或首次迁入结果混算：

| 项目 | 已确认结果 |
| --- | --- |
| 原版闭包 `original-final03` | 17 UI/控件、570 资源保真；68 个完整生产源码 SDK37 编译；67 models、13 bridge、56 native、17 routes。 |
| 原版设置 retained 重跑 | 27 项行为、68 源码 SDK37、4 个完整 caller 函数闭包均通过；`fullHchatSettingsPageCompiled=false`。首轮在检查通过后发生 Windows 临时目录清理 Win145，最终以保留工作目录重跑的退出码 0 为准。 |
| 设置 shell | 13 项行为、3 个实际执行的 mutation、真实 SDK37 selected-block 编译通过；覆盖完整初始化/openFeature 逻辑及 Part03 完整新增分支，不是完整 `FeatureSettingsPage`。 |
| 消息菜单相邻编译 | 使用真实 normalize 依赖的 SDK 检查通过。 |
| CI 接线契约 | 10 exact、30 mutation 全契约通过；这是接线契约检查，不表示已执行远端 Actions 构建。 |
| Feature 安装隔离 `fixed03` | 完整生产 Feature 的 162 项行为、8 个实际编译 mutant 全通过；负控严格要求退出码 42 与各自唯一专属 marker。 |
| Runtime 最终冻结回归 | 3220 normal 85 + toolbar 26 + current 12，合计 123 项；3180 完整 Runtime legacy 10 项；6 个实际编译 mutant 全通过，负控严格要求退出码 42 与各自专属 marker。 |
| 莫奈冷启动 | 18 项行为、3 个实际编译严格负控通过。 |
| 启动接线 | 6 个完整 Java 方法闭包的 10 项行为、3 个 mutant 通过；具体 installer/Thread 调度仍为 double。 |
| 全局背景/Beauty | 完整 Global 的 11 组行为、3 个实际编译 mutant 通过；Beauty 的 5 个完整方法、5 组行为通过。 |

Runtime 默认命令包含 normal、toolbar/current 两专项的一次生产编译、legacy 独立编译及六个 mutant，不依赖 HEAD、DEX、APK 或下载。正式旧 HEAD 基线对照另行执行，未混入默认离线入口。

相邻旧 editor 闭包已补齐真实 `supports` 完整函数提取，以及 R/moduleContext 显式外端口，真实 `HomeSidePanelFeature` metadata 完整生产类仍参与编译。完整 `test_panel_editor.py`（JVM 含 121 moves）与独立 `check_panel_sdk.py` 均已实际退出码 0；全 CI 接线契约也再次通过（10 exact、30 负控及既有八 suite/cache/release 约束）。这些结果仍不是整个 Miuix 设置闭包或正式 APK 编译。

### 首轮正式远端运行状态

首轮正式 Run `52765719254` 对应提交 `dd1bf78`：build 签名构建成功，莫奈、背景等新增行为回归通过，但部分回归 gate 失败，Release 因 gate 被跳过；该轮不是发布成功记录。已确认失败来自旧 source 契约未同步、shell 默认依赖/SDK 路径未采用 runner 路径，以及旧 SDK/消息菜单 JVM fixture 遗漏新增 `supports`/`normalize` 依赖。

后续修正限定为五个测试脚本，生产 source 与 workflow 均零变化，保留全部原断言并增加 source 负控、路径 discover 断言。修正后 panel 尾部十项已实际退出码 0，包含 editor 完整 SDK、switch/performance；旧 source 契约与全 CI 契约也独立退出码 0。popup-route、prompt 以及使用固定 MONET/Miuix 依赖的完整 settings-ui 尾部也已全部退出码 0，包含实际 Compose K2、Android SDK 编译与原菜单子测试。主代理将在测试修正提交后重新正式 push，不对旧提交重复 dispatch，也不发送 Telegram 消息。上述离线结果不等于本轮远端回归 gate 或 Release 已通过。

### 唯一正式工作流接线

新增命令已接入 `.github/workflows/android-single.yml` 既有八 suite 矩阵：`contracts` 运行启动顺序回归，`ui1970` 运行背景回归，`monet` 运行莫奈及三个负控，`panel` 运行原版设置/shell/挂载/Feature 与既有原版闭包回归。没有增加第二发布工作流。

可单项执行：

```sh
python -B scripts/test_wekit_panel_settings.py
python -B scripts/test_wekit_settings_shell.py
python -B scripts/test_home_side_panel_3220_attach.py
python -B scripts/test_home_side_panel_feature_start.py
python -B scripts/test_monet_cold_start.py
python -B scripts/test_monet_cold_start.py --negative-control no-early
python -B scripts/test_monet_cold_start.py --negative-control no-adopt
python -B scripts/test_monet_cold_start.py --negative-control early-build
python -B scripts/test_globalbackground_cold_start.py
python -B scripts/test_ui_cold_boot.py
```

依赖先由现有 Monet/原版负一屏准备器准备；`MONET_TEST_DEPS`、`WEKIT_PANEL_TEST_DEPS`、`WEKIT_PANEL_ANDROID_JAR` / `ANDROID_JAR` 按环境指定，测试自身不为设置回归下载未锁依赖。本轮没有本地 Gradle 或 ADB 真机复验；冷启动实际画面、右划/头像入口、卡片编辑、真实状态/余额及首次背景观感仍须最终包设备验收。
