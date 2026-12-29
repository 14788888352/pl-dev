# 屏蔽热更新定向修复（2026-12-29）

## 范围与结论

本轮只新增微信 **8.0.80 / versionCode 3220** 的精确 profile；其它版本保留原有兼容路径和配置行为。基线为 `679cb08f6e77b031a7a2a6142d3e8666cafaab61`（Hchat `v6.6.4` / versionCode `632`）。

目标版现在使用两个经本地 APK 静态核实的入口，分别阻止补丁**加载**和已观察到的补丁接收／**应用**路径。它不是网络下载屏蔽器，也没有新增补丁文件删除或内存补丁卸载功能。已加载的补丁、已经运行或投递的 patch service，不能据此视为已被撤销。

证据分两层：

- 宿主证据：对确定样本的全部 18 个 DEX 与 Manifest 做静态声明、invoke 和控制流核验，证明 ABI、原生禁用码和可达路径；没有采集用户设备故障会话的现场因果证据。
- 修复证据：未改写的生产 Kotlin 源码在离线 JVM 合成宿主中通过 21 项行为案例，另有 1 项 ModuleEntry 源码接线契约，合计 **22/22、整体 exit 0**；这不等同于 Android 设备、ART/Xposed、真实服务或网络验收。

## 已证实的旧实现缺口

基线生产源码和同一组 fixture 对照证明：

1. `installEarly(...)` 只有条件检查与注释，没有安装操作；即使开关已开启，也未在本轮 Tinker 加载前挂上 loader Hook。
2. late 的多个候选查找／安装结束后，无条件记录该 ClassLoader 已安装；其中一个方法安装失败后，下一次调用直接命中完成标记，缺失入口不再补装。
3. 旧路径仅在安装时检查启用状态，callback 不再读取当前开关，关闭后仍会短路原方法；启动时关闭的 Feature 也直接返回，没有监听后续开启。
4. 目标 APK 中，旧 consumer 的两句 MD5 锚点只命中 `xf3.p.c(TinkerSyncResponse)`，这是 type4 Hdiff APK 的 MD5 改写 helper，不是总消费／提交入口。旧 upgrade 三句字符串的同方法 AND 交集为 0，不能把分散在不同方法的字符串当作一次成功匹配。

设置仍使用原来的 `Hchat_disable_hot_update_config` / `disable_hot_update_enable`，默认关闭；没有证据支持把故障归因为配置 key 错配，因此没有迁移或改名。

历史注释曾将 early 返回值替换与 `(1,-7)` 关联，但注释本身不是现场因果证据。本轮没有复活全局 `getTinkerFlags()` Hook，也没有把该网络错误的历史解释写成已证实根因。

## 宿主样本与静态依据

| 项目 | 冻结值 |
|---|---|
| SDK aapt2 包头 | `com.tencent.mm`，`8.0.80`，`3220` |
| 样本字节数／DEX 数 | `286320088` 字节／`18` 个 DEX |
| APK SHA-256 | `024c53bfc192c463d56b66a676d9133f6d5b1cdcd435601d02d4f6632a333152` |
| native 报告 SHA-256 | `d26b8fc106f99c51638976032804dc336d3c3a059c131c9908c3020386ff45b6` |
| native 元数据 SHA-256 | `ee3f34b3fe955b421aa2888c1a1581eb939baa4e4b4ef380106c8080a12baeac` |
| evidence 哈希清单 SHA-256 | `058f687a896ab2d5aed9f62c678ace125aa50eabb59ff99d3789c3ba292c7e3f` |

完整证据在本次工作区独立保存的 [native 报告](../../.toolchain/hotupdate-audit-20261229/native/REPORT.md)、[元数据](../../.toolchain/hotupdate-audit-20261229/native/native-metadata.json) 与 [哈希清单](../../.toolchain/hotupdate-audit-20261229/native/evidence-hashes.json)。这些是本地审计产物，不随源码或 APK 打包；报告第 9 节明确列出静态覆盖与设备未证明边界。

### early：保留外层 Intent 与清理生命周期

精确 DEX descriptor：

```text
Lcom/tencent/tinker/loader/TinkerLoader;->tryLoadPatchFilesInternal(Lcom/tencent/tinker/loader/app/TinkerApplication;Landroid/content/Intent;[Lcom/tencent/tinker/loader/shareutil/Guard;)V
```

实际方法为 **private、实例、void**（访问 flags `0x2`）。目标 Hook 在现有第二个参数 Intent 上调用原生静态 `ShareIntentUtil.setIntentReturnCode(Intent,int)` 写入 `-1`，随后按 void 方法提前返回；不替换 Intent，不把内部 void 当 Boolean，也不令外层 `tryLoad(TinkerApplication):Intent` 返回空值。

该行为复用宿主原生 disabled 分支，外层 `tryLoad` 的时间记录、Guard 释放及宿主原有清理分支继续运行。模块没有新增磁盘删除逻辑；宿主原生分支本来可能执行的清理不被短路。

真实顺序是 `onBaseContextAttached(Context,long,long)` 先 `loadTinker()` / `tryLoad()`，再取得最终 ClassLoader。因此 loader Hook 必须在该原方法的 **before** 安装；等 after、Feature 初始化或普通 DexKit 队列再装，不能补回本次已经错过的加载窗口。

### late：基类检查返回原生禁用码，保留拒绝回调

精确 DEX descriptor：

```text
Lf56/b;->b(Ljava/lang/String;Ljava/lang/String;)I
```

实际方法为 **public、实例、primitive int**（访问 flags `0x1`），Hook 返回该方法原生 disabled 分支的 `-1`。不直接短路外层接收入口 `a(String)` 或结果回调。

已见真实调用链为：

```text
f56.c.a(path)
  -> sn0.v.a(path)
       -> super f56.b.a(path)
            MD5(file)
            -> virtual sn0.v.b(path, md5)
                 -> super f56.b.b(path, md5)  [本轮唯一 late Hook，返回 -1]
                 保留子类报告并返回原 code
            code == 0：bind/start patch service
            code != 0：保留 h56.c.h(file, code) 原生拒绝回调
```

`sn0.n.d(File):int` 虽有 6 个直接 invoke，但还有 3 条直接调用核心 `f56.c.a(String):int` 的旁路，所以它不是总封口；本轮不 Hook 它，也没有保留该候选兜底。基类 `b` 保留外层 MD5、条件 stop、子类报告和拒绝通知，只有原生返回 0 时才继续 bind/start。

不拦截全局 `getTinkerFlags()`、`onGYNetEnd` 等网络 callback、混合 APK 更新／回滚消费者、MD5 helper 或 `LegacyTinkerCore$PatchService` 结果回调。Manifest 中真正的 patch 服务位于 `:patch`；Legacy 结果服务继承默认主进程，其通知和延后清理生命周期保持原生行为。

## 生产接线、补装与动态开关

- 目标门禁读取**当前 Context 包名自己的 PackageManager 信息**，要求包名通过现有微信包准入，且 versionName 和 versionCode 同时为 `8.0.80` / `3220`。分身不借用官方主包版本冒充当前包版本；任意其它改包也不因此自动获得兼容保证。
- ModuleEntry 在主／子进程分流之前注册 Tinker attach Hook。满足既有条款和启用条件时，before 使用该进程早期 loader 安装加载 Hook；after 解析该进程最终 ClassLoader，同步执行两个目标 Hook 的聚合安装。目标分支不创建／查询 DexKit，也不依赖旧描述符缓存。
- 精确解析校验 owner、完整参数、返回类型、访问和 static 属性；未知 ABI 记版本、描述符与失败阶段，返回失败，不猜近似重载或扩大到普通 File 方法。
- 以真实 `Method` 和成功取得的 Unhook 句柄幂等。两点独立尝试、聚合成功；一处失败不会把另一处成功抹掉，也不会把部分成功标成整体完成，后续只补缺失方法。
- 即使启动时关闭，目标版主进程 Feature 仍注册设置监听。开启后用统一 `DexInstallScheduler` 的 `EARLY` ticket 有限补装当前进程／loader，不新建功能私有的无限重试或扫描线程。
- **关闭**取消尚未完成的 ticket，但不拆除已安装 Hook；callback 每次读取当前开关，关闭时不改 args/result，透明直通。
- **再次开启**只影响当前进程／loader 后续调用。已经进入内存的补丁不会卸载；如需阻止既存补丁在下一次启动加载，应保持开启后强停全部微信进程，再冷启动。
- Feature destroy 才注销监听、取消 ticket、推进 epoch 并尝试 unhook；即使物理 unhook 抛错，旧 epoch callback 也失效。callback 失败日志按阶段／描述符限频，保留原始 cause。
- 跨进程 FastKV 的即时可见性尚未实机核验；不保证已经存活的子进程立刻观察到主进程 UI 写入。冷启动前已开启的各实际进程仍分别按自己的 attach／ClassLoader 安装。

生产定位见 [Feature 实现](../app/src/main/java/t/mma/hooks/items/hotupdate/DisableHotUpdateFeature.kt)、[ModuleEntry](../app/src/main/java/t/mma/ModuleEntry.java) 与 [原配置常量](../app/src/main/java/t/mma/hooks/items/hotupdate/DisableHotUpdateSettings.kt)。冻结的 Feature SHA-256 为 `7dd620d3c63afe390d133255c6dea665068ef018533ae2a8e8aeaa2ad6f5796f`，与最终行为报告输入一致。

## 离线回归与反例

从仓库根目录运行，无需 Gradle、下载或执行 APK：

```sh
python3 -B scripts/test_hot_update.py --report-name target-final
```

最终整体 **exit 0，22/22**。其中 21 项是编译未修改生产 Kotlin 后执行的 JVM 案例，1 项是 ModuleEntry 源码接线契约，不宣称完整 Java 编译。细节见 [测试脚本](../scripts/test_hot_update.py)、[fixture 说明](../scripts/fixtures/hot_update/README.md)、本地冻结的 [JUnit](../build/reports/hot-update-tests/target-final/junit.xml) 与 [输入 SHA 清单](../build/reports/hot-update-tests/target-final/inputs.json)。

| 覆盖 | 观察结果 |
|---|---|
| 默认关闭／精确启用／early 契约 | 关闭零 Hook／查询；启用仅目标两点；同一 Intent、`-1`、外层计时和 flags 保持 |
| 动态 on/off/on／部分失败补装 | 关闭恢复原调用；失败返回 false；只重装缺失 Method，无重复 Hook |
| 接收生命周期 | `f56.c → sn0.v → super` 执行链保留 MD5／stop／report／reject，非零不 bind/start |
| 当前包精确门禁／ClassLoader | 错版本、错分身构建拒绝；两个独立 child-first loader 分别安装真实 Method |
| Feature 生命周期 | 启动关闭仍监听；开启调度、关闭／destroy 取消、旧闭包失效、补装耗尽、有界重试和 unhook 异常 |
| 负对照 | 19 项普通 File、网络、混合消费者、MD5、Legacy 结果和错重载保持原生 |
| ABI 异常 | 11 类同名错签名／访问／static／返回类型 Java 宿主及 3 个缺类 loader 被拒绝，无扫描兜底 |
| 旧版路径 | `8.0.78` 旧 late 行为和真实 `DexMethodCache` 的失效／重解析保持 |
| ModuleEntry 接线 | before、after、子进程注册、legacy、目标 DexKit 污染、fall-through 共 6 项定向变异均被拒绝 |

同一 fixture 对基线生产源码的反例命令明确选取 5 项，和默认目标版 22 项不是同一命令：

```sh
python3 -B scripts/test_hot_update.py --source-ref 679cb08 --report-name baseline-final \
  --cases baseline-enabled baseline-disabled baseline-dynamic-off baseline-late-retry early-contract
```

其整体 **exit 1 是预期结果**：enabled／disabled 两项对照通过，dynamic-off、late-retry、early-contract 三项失败，分别复现关闭后仍阻断、失败后误标完成以及 early 实际 0 Hook 而预期 1。结果见本地 [基线 JUnit](../build/reports/hot-update-tests/baseline-final/junit.xml)。旧 late pipeline 的 fixture 是结构化替身，不能当作旧锚点已经命中真实 APK 的证据。

调度器、preferences、Android、Xposed 和 Kava 在本套件中为确定性替身；七次 ticket 的显式推进验证功能方的阶段、返回值、取消契约，而非真实调度时间。服务、MD5、reporter 也是合成控制流，不是从 APK 抽出的运行方法。真实调度器、Kava 和 SDK 回归继续独立执行。

## CI 与发布证据交接

- 新 [热更新回归脚本](../scripts/test_hot_update.py) 只加入既有 [正式 workflow](../.github/workflows/android-single.yml) 的 ABI suite 一次；[统一发布契约](../scripts/test_unified_release.py) 同时约束全 workflow 恰好一次、ABI 组恰好一次。
- 已有回归命令、八组拓扑、正式签名、R8／资源压缩、ARM 双 ABI、CI JVM 预算及 main 单包发布方式保持。统一发布契约本地 exit 0；这次审计不把未运行的全部回归或设备验收写成全绿。
- 上一正式产物基线为 `v6.6.4` / `632`、提交 `679cb08f6e77b031a7a2a6142d3e8666cafaab61`，Actions run `52494571897` / attempt `1`。这只是上一版验收锚点，不代表本修复已经发布。
- 该版 APK SHA-256 为 `49718cd68725d5ed5a649d7f2988ae2e79534175ae50fa5c7bf3407c87088f7a`；映射 gzip SHA-256 为 `562a9f0b5ef2fd290cc8321a4f27efad9b147829fa09412bcce4c967c6623046`；签名证书 SHA-256 为 `436c05bbce582d365551a50c79217866c6b61b6e70956de1d71050c07de3909e`。依据是本地 [前版产物验收](../../.toolchain/hc-quote-release/v6.6.4/parallel-run-52494571897-artifact-verification.json)。
- 新提交后由发布负责人按完整 SHA 跟踪唯一 main push 的 run／attempt，核验新 APK 版本递增、证书连续性、双 ARM ABI、同提交映射 gzip 与 Release／tag／提交一致，再另行记录新产物结果；本记录不预填新版本、哈希或设备结论。

## 设备验收边界

待设备验证的内容包括：现场宿主是否与此样本逐字节一致、ART/Xposed 对 private 和 invoke-super 的真实拦截、各进程 before/after 安装时序、动态开关传播、真实补装时序，以及设备上缓存补丁冷启动是否按预期拒绝加载。本轮没有部署 APK、抓取设备会话或证明 `(1,-7)` 的实际因果。

用户侧含义保持为：开启后阻止目标版已观察路径的补丁加载／应用；网络仍可下载，磁盘文件仍可能存在，已加载补丁需全进程强停后冷启动，已运行的 patch service 不因开关切换而被保证中止。
