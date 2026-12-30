# 原版设置入口回归边界

- `OriginalSwitchFeatureRow` 的 SwitchWidget 调用逐字符比对 WeKit `SettingsActivity.kt` 的 `is SwitchFeature` 分支，只允许移除该分支的缩进。
- 默认按 `sources.json` 冻结的原分支 SHA-256 验证，CI 无需参考源码目录；可选 `--reference` 会额外验证原完整源文件 SHA-256 并逐字符比较提取分支。
- SDK 优先使用 `WEKIT_PANEL_ANDROID_JAR`，其次 `ANDROID_JAR`；原版依赖目录遵守 `WEKIT_PANEL_TEST_DEPS`。
- Miuix 仅离线读取 `MIUIX_JAR` 或 `MONET_TEST_DEPS` 中既有 Monet 准备器产物，并校验锁定 AAR/解包 classes SHA-256；测试自身不下载、不修改原版依赖锁。
- 现有 17 文件冻结校验仍独立运行，不修改原控件正文。
- SDK 编译包含真实原版/适配生产源码，以及完整的 FeatureListCard、FeatureSearchResultCard、FeatureGroupSettingsPage、normalizeOriginalPanelRoute 函数，非相关 Hchat 功能以显式项目边界 fixture 提供。
- 路由执行复用生产 normalizeOriginalPanelRoute 与 segments 正文；仅宿主 Context、注册表与配置存储为可观察 fixture，验证打开零写入、切换单写入、精确版本与连续片段顺序。
- 不把函数闭包编译声称为全部 Hchat 设置页或 APK 真机测试。
