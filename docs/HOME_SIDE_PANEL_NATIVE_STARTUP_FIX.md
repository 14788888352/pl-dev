# 微信 8.0.80/3220 原生状态与钱包共用启动修复

## 实际故障与根因

安装 6.7.0 后，用户截图中的主页、负一屏状态均为“获取失败”，钱包为 `¥ --`。
`¥ --` 是未遮罩且余额为 `null` 的占位；原钱包遮罩为 `******`，本次不将缺失数据解释为默认隐藏。

确定的共用阻断发生在业务 ABI 安装之前：

1. `HomeSidePanelNative8080.Owner` 构造调用 `DexMethodCache.prefs`，传入旧名称 `home_side_panel_native_8080_v1`。
2. 真实 `DexMethodCache.prefs` 进入 `HchatStorage.runtimePreferences`；该入口首先执行 `require(validBackupName(name))`。
3. 库名必须在限定字符、长度范围内，并以 `Hchat` 开头，或者是已有的单一例外 `floating_shortcut_menu`。旧名称不满足条件，立即抛出 `IllegalArgumentException("Invalid runtime store name")`，即使缓存已存在也在查缓存之前拒绝。
4. Owner 构造失败早于 `current = next` 和 `ensureRuntime()`。`install` 的 `finally` 仍置 `installationAttempted = true`，之后没有 Owner 的状态读取返回 Error；钱包安装和 Source 绑定尚未执行，余额保持 `null`。
5. 精确 3220 的可选 `native-data` 阶段捕获该异常并保留侧栏，所以 UI、昵称、天气等仍可正常显示，不能据此认定原生数据入口已经启动。

已从 6.7.0 的正式 APK 与同提交 mapping 独立核对上述构造、库名、校验、异常与可选阶段控制流，非仅依据源码推测，也不是把网络慢或接口晚就绪猜作本次原因。

## 最小修复与保留范围

仅将本功能的运行库名改为 `Hchat_home_side_panel_native_8080_v1`。
旧非法名称在真实配置层从未成功创建，不需要迁移用户设置；新库仍由 `runtimePreferences` 标记为运行数据并排除配置备份。

公共存储命名校验和备份边界保持原样。
状态原生接口、钱包原生枚举与 Long 分值、查询参数、账号/owner/runtime/代次校验、掩码、关闭清理、原 UI 和其它微信版本路径保持原样。
未添加固定“在线”、假余额或无限轮询。

重新检查原微信 APK 的有限取数链，现有状态存储分派、记录包装、话题读取及钱包服务、缓存读写、成功回调通知未发现另一处确定的 ABI 阻断。
钱包 query 返回 `void` 仅代表调用已提交；网络失败、账户未就绪时仍可能没有缓存写入，不将它当作成功完成或保证实时返回。

## 回归与证据边界

旧原生桥接回归用假 prefs 边界，能够检查业务读写和代次，却跳过真实 `HchatStorage` 命名契约，因此旧回归全绿并未覆盖此次构造失败。
新增启动回归编译并执行真实 Native、DexMethodCache、HchatStorage、Wallet 与 Kava 闭包；FastKV 后端、Android 执行、调度和 Xposed 为显式测试边界，FeatureContext、公共 API 与日志为显式宿主编译端口，不替换运行库校验。启动断言不 drain 原生安装调度，不构造另一套微信状态或钱包服务 ABI。

```sh
python -B scripts/test_home_native_startup_storage.py --mutants
```

该入口在当前源码默认运行，不依赖历史 ref；旧 Native 单源快照仅用于显式修前红对照。
CI 的 panel 分组执行上述完整命令，拓扑门禁检查其唯一存在，并拒绝缺失、重复或改成部分模式。

已执行修前红、修后绿对照：二者均先通过真实 SDK37 与 JVM 编译；旧名在实际启动断言退出 42，诊断为 `Invalid runtime store name; current=null; status=Error; scheduled=0; backendOpens=0`。
修后四个独立 JVM 共 79 条断言通过（启动 29、存储 36、两个 marker 重启各 7）；重新换回旧名、绕过运行库注册、放宽名称 gate 三个独立编译负控均被对应行为断言拒绝，而非把编译失败当作红测。
覆盖真实 Owner 发布与 Loading、两个安装任务入队、关闭与重装、真实文件 marker、合法/非法库名及重启后的备份排除；后端只模拟 FastKV 值与 `.kva` 哨兵，不宣称验证 FastKV 二进制 IO 或多进程持久性。

该测试补齐的是模块实际启动契约，结合真实微信 APK 静态取数依据；它不等于 ART 中的网络查询、微信账号现场数据或用户设备真实余额验收。
更新后需重启微信，复验主页与负一屏状态、钱包实际值及切前后台后的刷新。
