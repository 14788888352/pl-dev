# 莫奈引擎（1970 资源表运行期）

入口：Hchat 设置 → 实用 → 美化 → 莫奈引擎。

本次以用户给出的 `base.apk(6).1` 为依据整体替换莫奈实现，而非在旧控件着色上追加规则。原独立 RRO 生成器、文件导出、签名打包、双引擎互斥和旧控件颜色 Hook 已移除。

## 参考包与来源

| 项目 | 核验结果 |
| --- | --- |
| APK SHA-256 | `2F9855D813F50342496E1C35E6F3942FF021A1FF467DA27DA00DB3AF5EEC0BA2` |
| 包名 / 版本 | `dev.ujhhgtg.wekit` / `git+e09e52aa` / `1970` |
| 对应源码 | [Ujhhgtg/WeKit e09e52aabbfbf8370c1b149371821c76258c6c5d](https://github.com/Ujhhgtg/WeKit/tree/e09e52aabbfbf8370c1b149371821c76258c6c5d) |
| DEX 证据 | `ResourcesProvider.loadFromApk`、`ResourcesLoader.setProviders`、`runtime-` 资源包、`MonetResolverThread`、`checkbox_selected` 与 LauncherUI 延后分析链 |

不采用后续 `bdc7f180` 的独立 RRO 生成方案，也不采用仓库较新 HEAD 的精简控件着色。资源图、233 条语义规则、结构匹配、渲染和二进制资源写入以 1970 归档为准。Hchat 只适配偏好库、设置容器、共享 DexKit 串行门和资源生命周期。遵循 GPL-3.0，许可证保存在 `docs/third_party/monet-engine-module-generator-GPL-3.0.txt`。

## 使用与配色

- 需要 Android 11 或更高版本，在微信主进程内运行；不再生成供 Root 管理器安装的独立 ZIP。
- “启用莫奈引擎”默认关闭。首次开启先分析当前微信资源，成功生成并装载资源表后才保存开启状态。
- 主题模式仅控制 Hchat 设置页；微信按自己的日夜资源限定符选择同一张表中的日间或夜间颜色。
- Android 14 及以上动态壁纸模式直接写入框架颜色资源引用，壁纸变化可由系统更新；Android 12–13 用系统浅色强调色作为种子生成两套配色；关闭动态取色或低于 Android 12 时用自定义种子。
- 九种调色板中，色调点、中性、鲜艳、表现力支持 2025，其余实际使用 2021。切换到不支持的样式不会抹掉已选规格，切回后恢复原规格。
- 气泡：现代圆角气泡、经典微信气泡、Pro 圆角气泡；默认现代圆角。
- “输入栏、引用与支付键盘圆角”默认开启。没有额外增加原包实际代码中不存在的旧文档选项。
- 岛式会话列表、会话分组和悬浮快捷菜单读取已经装载成功的日夜表颜色；独立自定义设置继续优先，禁用时回到各组件原有配色。

配色及气泡调整会防抖 250ms 后重建资源表，不重新扫描 DEX。微信已经创建的页面可能仍持有旧样式，完成提示保留“重启微信以使已打开页面生效”。

## 资源绑定与生命周期

启用时固定微信实际装载的 base、split 及 Tinker 资源顺序。指纹包含宿主运行键、APK 路径/长度/修改时间、解析版本和规则；模块自身与第三方 loader 不参与宿主指纹。缓存命中时同步首屏换表；已启用但微信版本或热更导致缓存失效时，等待 resumed `LauncherUI` 的 decor post 再显示分析。

解析工作在后台执行，DexKit 仅通过管理器 `withCurrentBridge` 及公共串行门查询，返回脱离 native 的值对象。运行时资源保留微信的 package/type/entry ID、名称、限定符及 specFlags；提供日夜颜色、drawable、品牌色 alpha 和复选框 selector，不改写宿主 APK。

主线程持有并替换 `ResourcesProvider`，注册已有/新建 ResourcesImpl 与 Activity 资源，清除相关缓存。失败恢复原 provider；关闭取消任务、移除自身 loader/Hook/回调和自绘配色，旧代结果不能再发布。已交付 loader 的 provider 保持强引用，替换后由 GC 回收，不主动关闭仍可能被读取的 ApkAssets。

快速切色后改回当前主题也会使途中旧任务失效，避免迟到主题覆盖最终偏好。Android 拒绝装载的自有运行表会失效，下次开启按当前绑定重建；资源注入或 OEM 反射失败不作为缓存损坏处理。

资源绑定和最多四张近期运行表保存在微信缓存子目录 `Hchat_monet_runtime_1970`；“重新分析微信资源”会重新匹配并失效旧运行表。偏好使用新库 `Hchat_monet_engine_config`，旧 `Hchat_monet_engine` 和 `Hchat_monet_module_generator` 不读取、不回退，也不参与备份导入/导出，不删除用户本地旧文件。

## 已有验证与边界

| 微信样本 | 绑定角色 | 必需角色未解 | 可选未解 | 品牌色 / 复选框 |
| --- | ---: | ---: | ---: | ---: |
| 8.0.78 / 3180 | 229/233 | 0 | 4 | 17 / 2 |
| 8.0.80 / 3220 | 225/233 | 2 | 6 | 17 / 2 |

8.0.80 两个未解角色为 `theme.color.system-surface-container-light--system-surface-container-dark.slot-05` 和 `theme.color.system-surface-light--system-surface-dark.slot-07`，按 1970 原版 `resolveAvailable` 跳过，不伪造绑定。聊天输入、菜单弹窗、高容器色及 Compose slot-27 在两份样本均命中。

- 12 组合成场景及两份真实绑定各 12 组合：三种气泡 × 圆角开关 × 系统引用/字面颜色，36/36 个运行时资源包与 1970 原版整包逐字节一致。
- 真实绑定生成包回读 2,128 个二进制 XML；检查日夜 ID、类型、名称、限定符、specFlags、品牌着色和勾选状态。
- MaterialKolor 保留当前兼容版本 5.0.0；与参考 5.0.1 对照 180 组方案 × 33 角色，5,940 个 ARGB 一致。
- 离线缓存、资源注入器 JVM 行为和 Android SDK 36 定向编译脚本位于 `scripts/tests/monet_*`，统一入口 `python3 scripts/test_monet_engine.py`；参考源码逐字节对照可额外传 `--reference /path/to/1970/checkout`。
- 运行期测试执行真实 `MonetRuntime` 与协程状态机：首次开启及装载失败恢复、只在 resumed LauncherUI 延后分析、关闭/清空偏好/取消/实例替换，以及 A→B→A 途中任务失效；Android 和资源边界使用确定性 JVM 桩，另保留 13 项源码生命周期契约检查，两者分开计数。
- 正式流水线先由 `scripts/prepare_monet_regression_deps.py --output <依赖目录>` 准备固定 Android/JVM 依赖，再执行统一回归；不依赖开发机的参考源码、Gradle 缓存或已编译 ABI，不使用本地 Gradle 构建。

这些是 APK/DEX、JVM 和 SDK 证据，不等于微信进程及 OEM 隐藏 API 真机验收。没有 8.0.49、8.0.58、8.0.66、8.0.68、8.0.72、8.0.74、8.0.76、8.0.77 的同类样本结果。真机需检查首次开启/取消、切换壁纸及微信日夜、三种气泡、圆角、Tinker 后重解析、关闭重开和已打开页面恢复。
