# 6.6.8 总设置入口打不开：模块包可见性回归

## 调查基线与已确认缺陷

用户覆盖安装 6.6.8 后报告整个 Hchat 设置进不去。截图显示微信原生设置和 Hchat 行仍存在；当前没有用户现场异常栈，也没有 ADB 连接。调查基线为正式提交 `98b6655e8d1980964e4317242032b68dbd9fbb0a`，不是临时本地包。

6.6.8 为修复开关无障碍语义读取微信资源表的问题，在总设置、负一屏 Session、Toolbar 的 ComposeView 构造前创建模块资源包装。包装器构造期 eager 调用 `homeSidePanelModuleContext(host)`；它按包名调用 `createPackageContext("t.mma", CONTEXT_IGNORE_SECURITY)`。Android 的 flags=2 只影响代码安全检查，ActivityThread 仍查询模块包信息。

两组独立 Robolectric 4.16.1 / 真实 Android15 SDK35 instrumented / NATIVE 图形对照均使用用户微信 8.0.80/3220 的二进制资源，得到：

1. PM 不登记 `t.mma` 时，按包名查询得到 `NameNotFoundException`。
2. 同一 Activity 的裸 ComposeView 构造及测量通过。
3. 6.6.8 生产 helper 在 `SettingsComposeResourceContext.<init> → moduleSnapshot → homeSidePanelModuleContext → ContextImpl.createPackageContext` 抛 `NameNotFoundException`，尚未构造 ComposeView。
4. PM 可见时原包装器的主题、服务和 ComposeView 构造对照通过。

这证明一个能够挡住总入口的具体回归条件；没有据此把模块隐藏认定为用户设备的唯一原因。前轮真实组件对照使用 `PM.installPackage(t.mma)`，没有覆盖不可见条件；前轮最终 DEX 接线正确与该缺陷同时成立。

## 修复边界

- API102 的 `onPackageReady` 在正式 ModuleEntry 启动前，保存框架自身 `getModuleApplicationInfo()`。`param.getApplicationInfo()` 属于宿主，继续仅用于原启动参数。信息初始化失败独立记录，继续原入口初始化。
- `ModuleResourceContext` 校验模块包名和 APK 路径，保存与传出均复制 split 路径等可变数组，不全局保留宿主 Context。
- 原 `createPackageContext` 成功时保持既有路径。只有它抛 `NameNotFoundException` 且精确命中 `com.tencent.mm / 8.0.80 / 3220` 时，才启用可信元数据恢复；旧版本、错误构建号及其它异常保留原传播语义。
- 恢复通过项目 KavaReflector 精确调用 Android `Context.createApplicationContext(ApplicationInfo, int)`，flags 为 `CONTEXT_IGNORE_SECURITY`，未请求加载模块代码；随后调用原生 `createConfigurationContext(Configuration(host.resources.configuration))`。
- 原生上下文的包名及既有面板标题资源 owner 均须为 `t.mma`。恢复失败保留最初的 `NameNotFoundException`，将原始恢复异常加入 suppressed；局部解开 Java 反射包装以保留实际 Throwable。
- 现有 SettingsComposeResourceContext 仍以宿主 Activity 为 base，只委托模块 Resources/Assets/Theme；业务 `LocalContext === Activity`，窗口、服务、存储、ClassLoader 与宿主包名保持既有所有权。Session/Toolbar 共用原工厂。
- 未改冻结 17 个 UI/控件正文、SwitchFeature 分支、570 项三语言资源或全局背景启动逻辑。

## 配置隔离的实际反例

被淘汰的候选方案曾把 `getResourcesForApplication(info).assets` 传给新的 Resources，并复制 Configuration/DisplayMetrics。真实运行证实它仍共享底层 AssetManager：第二代改为英文后，第一代原中文实际字符串也变成英文，尽管两个 Configuration 对象各自保持旧值。因此“新 Resources 对象”不等于资源配置隔离。

最终方案交给 Android 原生模块配置 Context 创建资源代。真实 Kava 调用对照已验证：模块 PM 仍不可见，中英文两代使用不同 AssetManager，创建第二代后旧中文、源模块英文及宿主配置均保持稳定，主题 Resources 属于对应代。

## 打开失败反馈

`owner.install(page)` / `owner.attach()` 移入首次创建 try，固定阶段依次为 `Owner`、`资源`、`ComposeView`，实际挂载与 `createComposition()` 的失败阶段为 `Composition`。失败先执行原有关闭逻辑，再记录完整原始异常，并显示包含固定阶段和异常类型的简短提示；清理或 Toast 自身失败分别记录，不覆盖最初错误。它不替代资源修复，也不修改正常页面路由、协议或返回语义。

## 独立回归入口与证据边界

| 验证 | 覆盖范围 |
| --- | --- |
| `test_module_resources_context.py` | 完整生产可信 helper、KavaReflector、原资源工厂完整函数、真实 supports 完整函数及 API102 Java 回调；显式 Android/PM/Xposed 行为边界；真实 SDK 定向编译不含 Android 平台桩。 |
| `test_module_resources_context.py --mutant` | 实编退化为按包名加载；只接受指定不可见场景的专属 marker 和退出码 42，编译/初始化失败不算通过。 |
| `test_settings_compose_context.py` | 三处接线、宿主业务 LocalContext、配置缓存和失败不发布半代，以及旧版原 Activity 实例；保持原严格 owner42 负控。 |
| `test_settings_open_failure.py` | 实际失败反馈/清理函数与初始化顺序合同；平台及协作者为明确边界，不能当完整微信进程。 |
| 原版与相邻回归 | 17 文件和 570 资源保真、70 个生产源 SDK37 闭包、模型/bridge/native/route、设置路由、挂载与 Feature 生命周期。 |
| 独立真实 Android/NATIVE 探针 | 真实微信和正式模块二进制资源、修前 eager NameNotFound、原生可信信息恢复、配置多代及模块主题所有权；API102 真 wrapper 的可信信息来源。 |

## 实际完整入口壳运行

独立 SDK35 / Robolectric NATIVE 探针逐字提取生产 `MiuixSettingsPage` object（443 行，含 private show 的 369 行），完整提取 Part22 Owner（61 行），并编入真实 `SettingsUI`、EmbeddedComposeRuntime/Installer、资源 helper、Kava 和原版设置组件。模块只通过正式 6.6.8 APK 的 archive metadata 提供资源，始终不向 PM 安装模块包。

- `SettingsUI.show → owner.attach → ComposeView/setContent → decor.addView → createComposition` 实际挂载、原生绘制通过；Owner 为 RESUMED，View 已附着，资源 owner 为模块而业务 LocalContext 为宿主。
- 业务主列表端口内的真实 Compose State 从 0 改为 1 后，SideEffect 观察值从 0 更新到 1，composition 次数从 1 增至 2，真实 Recomposer 前后均回到 Idle。
- 通过实际 BACK 分发关闭后，PAGE_TAG 消失、Owner 进入 DESTROYED、composition 已释放；模块 PM 查询仍为 NameNotFound。
- 元数据未初始化的失败对照实际执行原失败路径，保留原 NameNotFound 与 suppressed metadata 异常，显示资源阶段提示，并确认没有残留全屏页面。

独立单方法 JVM 另验证真实 Owner/Runtime、MiuixTheme/LazyColumn 和完整原版 Row（focus=true）：资源不可见条件下原生绘制、Off → ACTION_CLICK → On 通过，偏好恰好写入一次，Recomposer 回到 Idle。此前先跑裸宿主 Compose 负对照再跑该行时出现 PendingWork；分离 JVM 后正反各一个有效测试均通过，具体静态时钟污染机制未进一步认定，不把它当生产 Runtime 缺陷。

该探针的巨型业务列表、详情、协议和外部菜单使用显式项目端口；完整入口控制流和 Owner 正文保持原样。以上验证不是整个约 5.7 万行设置业务 UI 或用户设备 ART/Xposed 运行。

测试和探针不用本地 Gradle；正式 APK 继续由唯一 main 工作流执行 R8、资源压缩、双 ARM ABI 与签名发布。组件运行、完整入口壳、正式包静态指令核验与用户设备验收分别记证，不能相互代替；最新实际执行结果随正式产物核验说明交付。
