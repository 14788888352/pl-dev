# 负一屏：直接迁入 WeKit 原版界面

## 本次纠偏

此前 HChat 用 Miuix、文字和 Chip 重做了负一屏。该实现只覆盖部分功能，并不是 WeKit 原版 UI。

本次只在 **微信 8.0.80 / versionCode 3220** 接入原版；其它已经适配的版本保留原有入口和实现。

- `original/` 下直接迁入 10 个 WeKit 界面文件及其 7 个 Material 3 控件依赖，保留布局、字号、图标、动画、预览和拖拽正文。
- 首页、编辑页共用原来的列表状态与内容 key；编辑时保留个人资料，不改成每张卡片上方另加标题行。
- 保留原来的 58dp 个人资料头像、40dp 编辑操作按钮、28dp 侧栏右圆角、Material Symbols 图标、Material Expressive 动画及种子调色。
- 日期农历、问候、天气图标和指标、钱包、带引号和右对齐出处的一言、图片、横纵操作卡、所有卡片设置和添加预览均由原版组件绘制。
- 微信首页的头像标题栏也直接使用 `HomeSidePanelToolbarContent`：32dp 头像、昵称和真实文字状态，不再在 3220 分支写死“在线”。

## 来源与保真边界

来源为本地已有的 WeKit `e09e52a` 参考快照。原目录命名空间为 `dev.ujhhgtg.wekit`，迁入位置为 `t.mma.hooks.items.homesidepanel.original`。该快照是解压源码，不将它表述为本次现场完成的 Git 提交校验。

17 个界面与控件的保真检查只排除：

1. `package` / `import` 行的命名空间替换。
2. 个人资料头像 `AsyncImage` 新增的一行 `imageLoader = GlobalImageLoader,`；这行必须精确出现一次。图片卡原有的相同参数仍参与校验。
3. 后续用户明确要求的头像修正：该唯一头像新增 `ContentScale.Crop` / `Alignment.Center`，以 `HomeSidePanelAvatarFrame(size)` 包住原有图像/失败分支；闭合位置必须紧贴该函数结尾。
4. 后续用户明确要求的头像设置：原齿轮设置页仅新增一处滚动修饰与一处 `HomeSidePanelAvatarSettings()` 调用；模式、大小、周期和右移的实现均放在独立适配文件。

其余正文变化，包括数值、字体、颜色、交互、注释与空白，都使检查失败。源文件哈希和归一化哈希仍对照原始测试夹具，未通过重写来源清单放宽校验；资源检查覆盖原版字符串、数组和语言版本。

上游许可原文见 [WEKIT_GPL-3.0.txt](WEKIT_GPL-3.0.txt)。适配层与 UI 原文件分开，避免今后修宿主兼容时继续改造原版布局。

## 3220 设置入口纠偏

精确微信 **8.0.80/3220** 的功能入口位于已有的 **实用 → 美化 → 主页侧滑面板**，开关默认关闭。WeKit 原功能是 `SwitchFeature`，不是带专属配置页的 `ClickableFeature`：列表与全局搜索直接呈现原 `SwitchWidget`，整行切换一次，不再进入 Hchat 自造的“首页入口 / 编辑卡片”三级页。名称、说明使用已迁入的原版三语言资源；外围其它 Hchat 功能仍保持既有 Miuix 设置体系，本次不宣称整体迁入 WeKit 设置应用。

新增 `original/settings/OriginalSwitchFeatureRow.kt` 精确复用原 `SettingsActivity.FeatureRow` 的 `is SwitchFeature` 分支；原控件的几何、触感、无障碍语义和动画继续由原冻结控件提供。列表与搜索将该行从外围 Miuix 卡片、额外点击层、箭头和分隔线中分离，其他连续功能片段保留原顺序和卡片。深链及 `showFeature` 归一到已有“美化”分类并定位该行，打开动作不写任何偏好；只有点击开关写一次现有 `KEY_ENABLE`，不改布局、顶栏头像或隐藏标题配置。其它微信版本继续原入口与旧 Miuix 页。

负一屏内部齿轮仍进入原 `HomeSidePanelPanelSettings`：进入编辑模式、显示顶栏头像、隐藏微信标题；日期、天气、钱包、一言卡片设置继续原页面。进入编辑模式创建草稿，卡片设置修改草稿，返回编辑页不等于保存；顶栏选项仍即时持久化，不将这两种语义混在模块功能入口中。

17 个原界面/控件正文除上述精确头像授权块外，仍按原清单校验；三语言 570 项原资源保持不变，新增头像文案放在独立 XML 中。新增开关分支另用固定来源文件 SHA-256 和分支归一 SHA-256 校验。默认测试无需本地参考目录，可选 `--reference` 会再校验完整原文件并逐字符比较分支。

## HChat 适配层

### 挂载与生命周期

`SidePanelSettingsEditor.mount` 在精确 3220 分支挂载 `OriginalHomeSidePanelSession`；旧版仍使用原 Miuix 会话。抽取的 `HomeSidePanelContentSession` 只统一刷新、前后台、返回、滑动关闭、图片结果与释放接口。

原有 drawer、手势仲裁与宿主页面定位继续保留：84% 宽度、原有距离/速度阈值、原生触摸先行、只发送一次取消、聊天页隔离。原版会话独占状态、协程、图片加载器和网络客户端，暂停保留编辑草稿。3220 关闭时立即暂停工作，保留卡片像素至动画闭合终点再释放，原生页面动作也在真正闭合后执行；反向打开恢复同一 owner，其它版本保留旧释放语义。API 27 的动图使用 GifDecoder，API 28 起使用 AnimatedImageDecoder。

注入的 Compose 使用宿主 Activity 的 View/窗口上下文，字符串通过模块资源表提供，避免用微信的资源表解析模块 ID。透明头像动效锚点只给既有动效提供几何位置，不替换或覆盖原版像素。

### 3220 开关与首屏异常隔离

本轮没有在设备上重现用户所述“负一屏开关不生效”。同一最终冻结 fixture 对正常基线 `2baef5eac86600a0d3addeb40624ef1a125ad6b8` 的完整真实 Runtime 回归已通过（3220 normal 85 项、3180 legacy 10 项），toolbar/current 两个专项则分别修前红；3220 的 `Q7` getter 与 `FrameLayout` 父容器也已核对正确，因此不将它们或初始化时序猜测写作现场根因。

确定修复的是故障注入可复现的异常传播：旧 Feature 在快捷已读、原生数据、生命周期订阅、聊天订阅或 current-activity 可选阶段抛错时，会整体停止侧栏；可选 Compose 顶栏构造失败也会拆掉 Session/Drawer；Runtime bootstrap 的 current-activity API 抛错会打断后续原生 accessor 发现。精确 3220 现按 stage 保留原始 Throwable 并隔离可选失败，必需安装返回 false 或抛错时按 same-owner 身份清理，避免重入关闭新 owner。

可选顶栏失败不再撤销已挂载抽屉，右划仍可使用；顶栏只在真实 layout/resume 事件到来且距失败至少 1500 ms 时补装，不另建轮询。current-activity API 失败记录原异常后继续原有最多 40 次的有界 bootstrap。其它版本保留原安装顺序与异常语义。跨莫奈、全局背景及背景美化的完整边界见 [3220 冷启动修复](UI_COLD_START_3220.md)。

### 状态、钱包与页面动作

复用 HChat 已封装的账号、联系人、配置和原生页面启动能力。文字状态、原生图标和钱包缓存通过本次精确 3220 APK 证据独立适配，入口和所有权由 `HomeSidePanelNative8080` 管理。接口验证失败保留原 UI 的错误/未知态，不以签名、固定“在线”或虚构余额代替。

账号身份在读取和发布前后核对；钱包更新只从当前账号、当前缓存实例重读。旧 owner 的关闭或延迟回调不能清除/更新新 owner 的状态。余额继续服从原版的遮罩与刷新行为。

6.7.0 成品暴露的共用启动阻断另见[原生数据启动修复](HOME_SIDE_PANEL_NATIVE_STARTUP_FIX.md)：Owner 使用的无 `Hchat` 前缀运行库名被真实配置层拒绝，发生在状态与钱包安装之前。本轮只纠正该库名，不放宽存储校验或改写余额、状态数据；新增回归连接真实配置层，不再让假 prefs 边界掩盖构造失败。

点击已有状态时，先调用微信原生当前状态菜单，保留编辑、结束等原生操作；无有效状态或菜单失败时才进入发布页。菜单调用前后核验账号、owner、runtime key、状态 ID 和过期时间，且只允许主线程上的有效 Activity，不持久持有菜单实例或 Activity。首页头像栏使用同一入口。

个人资料页仅在精确 8.0.80/3220 优先启动 `CommonSettingsUI`，携带 `key_config_item=SettingGroup_Main_PersonalInfo`；失败时保留 legacy 回退。其它版本仍走原入口，不因本次单版本补修改变路由。

### 配置、图片与缓存

- 沿用 `HomeSidePanelSettings` / `HchatStorage` 的备份范围与原布局 key，不在读取、打开或恢复页面时写回配置。
- 首次无配置采用 WeKit 原默认卡片；读取旧 HChat 布局时只做内存迁移，显式保存才写原版 JSON。未知版本、损坏内容保持原始值，保存失败保留草稿。
- 保存检查读取基线，拒绝旧会话覆盖其它会话已提交的新布局；图片发布和布局提交失败时回滚本次图片。
- 保存使用不可变草稿快照，图片复制、配置提交与清理在 IO 上完成；保存期间阻止重复输入，关闭会等待事务结束后清理草稿，已持久化的正式图片不会被取消路径回滚。
- 保留 `side_panel/panel_1970` 图片根和旧正式图片，草稿按会话隔离；活动草稿不被其它会话清理，遍历不跟随符号链接。
- 图片导入仍用系统文件选择器。新旧实现分别使用独立请求码，只有当前会话拥有的结果才被消费。
- 天气继续使用原版城市表、小米天气数据结构与图标映射，不将旧 Open-Meteo 的 WMO code 当作原版天气编号。
- 运行缓存为内存对象，不混入配置备份。HChat 保留 OkHttp 4.12，因此只在两个数据请求回调增加空 body / 读取失败向协程回传的兼容处理。

## 验证入口

```sh
python scripts/prepare_wekit_panel_regression_deps.py --output /tmp/hchat-wekit-panel-regression
WEKIT_PANEL_TEST_DEPS=/tmp/hchat-wekit-panel-regression python scripts/test_wekit_panel_original.py
python scripts/test_home_side_panel_1970.py
python scripts/test_home_side_panel_sdk.py
python scripts/test_home_side_panel_hooks.py
python scripts/test_home_side_panel_lifecycle.py
python -B scripts/test_wekit_panel_settings.py
python -B scripts/test_wekit_settings_shell.py
python -B scripts/test_home_side_panel_3220_attach.py
python -B scripts/test_home_side_panel_feature_start.py
python -B scripts/test_home_native_startup_storage.py --mutants
```

原版验证使用独立、带 URL/大小/SHA-256 锁的 66 项依赖，不把旧 Miuix 依赖当作 Material 3 新 API 的替身。Material 3/Coil 的真实 AAR 元数据要求 compileSdk 37，AGP 至少 9.1.0；本次同步 AGP 至 9.1.1 并让原版回归使用 SDK 37.0，其它既有回归继续使用原 SDK 36。验证实际编译原版 UI/模型/状态/宿主桥及 HChat 的 Feature/Runtime/Host/Drawer，再编译运行模型、生命周期、存储图片事务及原生桥接行为用例。正式 APK 仍由主线 GitHub Actions 构建并保留 R8 和 ARM 双 ABI。

原版首次迁入时的离线记录为：17 个原 UI/控件正文与 570 项资源通过参考快照比对，66 个生产源码完成真实 SDK 37.0/K2/Compose 编译；模型 67/67、桥接事务 13/13、原生桥接 56 项检查、真实页面路由 17/17 通过。这些是该轮记录，不作为本轮新增 suite 的最终总数。页面路由测试复用刚编译的完整生产 `HomeSidePanelPageLauncher`，覆盖精确版本、新页面 extra、失败回退、旧版本隔离及既有状态/扫码/二维码/URL 入口。State 新增点击接线由源码审查与 SDK 编译覆盖，未将手写路由替身列为真实行为证据。关闭中点保留像素、闭合后回调、反向恢复同 owner、零进度关闭，以及旧 Miuix 编辑器、宿主、首页标题和相邻性能回归均通过。Windows 未具备创建符号链接的进程权限，该创建子分支明确显示 SKIP；路径穿越检查实际执行，完整 no-follow 分支由 Linux CI 执行。

新增设置回归编译完整适配行、原控件和四个完整 caller 函数闭包，不是整个约 5.7 万行 Hchat 设置页；shell 回归另执行实际初始化/openFeature 和 Part03 分支的生产片段。完整 Runtime/Drawer/Host/手势使用真实 Kava，Android/Xposed/Compose 宿主边界使用 double；Feature 回归使用完整 Feature、真实 Scope/Kava，Runtime 等协作者为明确边界 double。详见 [测试矩阵与证据边界](UI_COLD_START_3220.md#测试矩阵与证据边界)。

源码保真、SDK/Kotlin 编译和 JVM 回归是不同证据；真机截图、手势观感、原生状态与余额实读仍应在精确宿主版本上验收，不能用静态检查冒充现场画面对比。

## 后续头像、状态与钱包修正

用户追加的分组冷启动、头像居中、两种新动效、大小/周期/主页右移，以及钱包实时余额修正，见 [3220 头像与原生刷新专项](AVATAR_WALLET_COLD_START_3220.md)。本节不覆写前面首次迁入时的历史测试计数；新增头像授权块采用上文精确例外，不修改来源清单或原 570 项资源。
