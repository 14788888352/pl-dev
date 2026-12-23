# 正式发布流水线与耗时验证

## 本次改动的依据

历史正式运行 [50842057015](https://github.com/14788888352/pl-dev/actions/runs/50842057015)
在同一 job 中先串行执行全部回归，再编译 APK，总耗时约 **46 分钟**。
其中 APK 构建约 **15 分钟**，六段前置回归合计约 **29 分钟**；最大一段“引用 AI、语音面板与未读提示”约 **14 分 39 秒**。
因此主要问题是流水线把独立回归与构建串在同一关键路径，而不是 APK 编译单独耗时 46 分钟。

## 新执行图

```text
main push / 手动运行
  ├─ build：准备 NDK → native 双 ABI → 唯一版本分配 → 签名 APK + R8 mapping 候选
  └─ regression-deps：恢复/准备/校验固定依赖缓存
       └─ regression matrix（独立 runner 并行）
            ├─ voice
            ├─ quote-ai
            ├─ contracts
            ├─ ui1970
            ├─ monet
            ├─ panel
            ├─ abi
            └─ media
  build success + 所有 regression success
       └─ release：下载本次运行候选 → 核验 SHA/版本/字节摘要/gzip → 唯一正式发布
```

每个矩阵项仍在自己的 runner 中串行运行其测试，避免把多个 Kotlin 编译器的大堆叠在一个 runner 上。
矩阵使用 `fail-fast: false`，一组失败时其它组仍收集结果；失败、取消或跳过任一必要 job 均阻止发布。
APK 构建不依赖回归 job，只有发布依赖两者。
工作流级 `android-single-release` 并发组、`cancel-in-progress: false` 保留，确保同一仓库的版本分配与发布串行化。

## 保持的正式属性

- 只在 `main` 正式发布；仍只构建一个 `Hchat-release-signed.apk`。
- 保留 R8、资源压缩、正式签名、`arm64-v8a` / `armeabi-v7a` 和双 ABI 检查。
- APK 构建继续使用 `--build-cache --parallel --max-workers=2`，共享 4 GiB JVM 和 1 GiB metaspace；不改本地 2 GiB 默认值，不关闭优化。
- 使用构建原始 `mapping.txt` 的 `gzip -n -9 -c` 输出，原映射不改写；跨 job 只移交压缩映射，不上传 raw mapping。
- 构建候选 artifact 名含 `run_id` 与 `run_attempt`，下载不指定其它 run，从而不复用旧运行产物。
- 候选 manifest 绑定完整源 SHA、规范化版本、版本号以及 APK/压缩 mapping 的 SHA-256；发布 job 校验来源、两文件摘要与 gzip 完整性后才导入已校验元数据。
- 签名、版本、ABI 在构建端核验，发布端对相同字节做摘要核验；签名证书不跨 job 传递。
- `contents: write` 仅授予唯一 release job；回归与构建保持只读仓库权限。
- Telegram 仍只在用户选择手动通知时发送；默认 `notify_telegram: false`。

## 依赖缓存与隔离

回归准备器 `scripts/ci/prepare_regression_deps.py` 复用已固定版本的 Kotlin、JSON、HTTP、FastJSON 与 Monet classpath。
缓存 key 包含准备器和 Monet 依赖清单的内容哈希。
缓存位置使用现有测试约定的 `/tmp/hchat-*` 路径；Actions cache 支持这些显式绝对路径。
不同 job 的 `/tmp` **不共享**，每个矩阵 runner 都恢复相同 key 的缓存，再由准备器按 URL、字节长度、SHA-256 和 ZIP CRC 重新校验。
缓存丢失、条目损坏或 AAR 解包 JAR 丢失时自动修复；有效缓存不重新下载。
依赖准备只负责 classpath，不执行 Gradle、不修改正式 app 依赖。

### 首轮正式运行发现的 JVM 路径问题

首轮并行运行 `51217827445` 的 ABI 分组在旧成员表情测试启动 JVM 时失败：前序测试创建了父目录 `.toolchain/ct-tmp`，成员测试仅凭 `.toolchain` 目录存在就覆盖 CI 已配置的 Java，指向未安装的本地 JDK。该分组之前的相册、菜单及 ABI 用例已经通过，失败分组按门禁阻止正式发布。

成员与现代表情测试统一使用 `scripts/ci/jvm_runtime.py`，按 `JAVA` → 真实 `JAVA_HOME/bin/java[.exe]` → PATH → 真实 bundled JDK 选择，显式配置缺失时立即报错。`test_ci_regression_parallel.py` 覆盖 Windows/Linux、空工具目录及各路径优先级；纠正仅影响测试工具链，不修改生产源码或跳过回归。成员、现代 88 条断言及账号竞态负向对照已复跑通过；最终发布以纠正提交的正式运行验收为准。

### 恢复运行发现的面板请求取消竞态

运行 `51220120667` 的第 1 批次被 GitHub 账单门禁挡在 runner 启动前；账号问题处理后，第 2 批次实际执行，面板组的既有生产运行测试报 `Cancel did not stop transport`。这不是 JVM 路径或等待时间问题：测试已经等待 worker 注册取消回调，而 `Task.cancel()` 先 `Future.cancel(true)`，worker 的 `finally` 可抢先 `Scope.complete()` 清掉回调，随后 `Scope.stop()` 看见已结束就跳过。既有 HTTP `Call.cancel()` 与取消时清理节流状态都依赖此类回调；日志直接证明取消资源回调丢失，不把它夸大为已观察到真实网络泄漏。

请求任务现在在同一 gate 内认领取消/超时，再在停止已注册资源回调后标记停止完成并中断 Future。worker 的完成清理与认领共享 gate；晚到的 Future 交接在停止完成前仅登记，重复取消不能越过正在执行的资源回调。owner 关闭不再另发 `shutdownNow()` 绕过逐任务顺序；自然完成仍只清理注册，不误执行取消回调。

`test_panel_data.py` 在保留五份生产数据源码 Android 36 SDK 编译、真实 OkHttp 取消及全部旧解析/生命周期断言的基础上，反射创建真实生产 Task，注入可控 Future 强制执行真实 `releaseResources()`，确定性覆盖取消、超时、晚 Future、并发重复取消、异常钩子、自然完成和关闭重入。`--cancel-race-negative-control` 只在临时副本恢复旧的先中断/无条件清理顺序，必须在指定的“取消回调丢失”断言失败；生产源码摘要前后一致。`--cancel-race-repetitions` 用于重复执行相同确定性交错，默认 CI 每次运行均保留这组测试，不靠放宽超时或随机重跑变绿。

矩阵 checkout 使用 `fetch-depth: 2`，供 `HEAD^` 命令基线对比读取父提交。
`scripts/ci/parallel_regressions.py` 从矩阵的真实 `command` 段提取命令，验证上一提交的全部回归仍恰好存在一次。
这能捕获拆分过程中漏测或把同一昂贵测试放入多组；新回归可以追加，不会移除旧覆盖。

## 本地验证（不运行 Gradle）

```sh
# 未提交的工作区重构对比当前 HEAD；正式 CI 默认对比 HEAD^。
HCHAT_REGRESSION_BASELINE=HEAD python3 -B scripts/test_ci_regression_parallel.py
python3 -B scripts/test_release_mapping_compression.py --require-bash
python3 -B scripts/test_unified_release.py
git diff --check
```

并行流水线测试覆盖冷/热/损坏缓存、AAR 离线恢复、候选包错 SHA/错摘要/坏 gzip，以及主线/其它分支和成功/失败/取消/跳过的 32 种发布闭锁组合。
映射测试执行 workflow 中真实的 Bash/gzip block，验证往返、确定性、原映射保持以及所有关键失败路径。
既有 `test_unified_release.py` 继续约束 R8、资源压缩、双 ABI、签名预算和唯一发布。

## 正式验证标准

1. 在本轮修复提交唯一一次推送 `main` 后，核对 build 与 regression 的 `started_at` 有重叠，而不是 APK 等待全部回归完成。
2. 记录每个矩阵项的准备/执行时长、构建时长和总耗时；区分 runner 排队、缓存下载和实际编译。
3. 首次依赖缓存可能冷启动；第二次运行确认缓存命中且准备日志主要为 `Reused`，再比较暖缓存关键路径。
4. 所有测试组及 build 成功后才出现唯一 release job；失败/取消/跳过任一必要结果时不得执行 release 创建命令。
5. 最终核验 APK 版本、正式签名、双 ABI、SHA-256、mapping gzip 完整性以及 Release/tag/源提交的一致性。

改图后的耗时目标是由 `max(APK 构建, 最慢回归组)` 主导，而非把两者相加。
实际总时长仍受 GitHub runner 并发配额与排队影响，以本轮正式 Actions 结果为准，不把历史旧版成功产物当成本轮修复证明。
