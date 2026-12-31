# 微信 8.0.80/3220：分组冷启动、头像与原生资料刷新

## 范围

本轮基于正式 `d2e7d268096b25cf643f66908e3074eb8e27487e`，目标为精确微信 `8.0.80 / versionCode 3220`。其它版本保留已有挂载与配置路径；公共动效入口保留旧六参数 JVM 方法和 Kotlin 默认参数调用。未执行本地 Gradle，正式签名、R8、资源压缩及 ARM 双 ABI 仍由主线 Actions 负责。

## 已定位并修复的机制

### 分组横栏首次挂载

如果 current-activity API 安装晚于 Launcher 的 `onResume`，它不会重放当前 Activity；旧分组 bootstrap 仅查询此 API，28 次预算结束后仍为空，直到真正前后台切换才恢复。

精确 3220 在该 API 为空时，通过已核实的静态 `LauncherUI.getInstance()` 补获当前首页，只接受存活、已附着且有窗口焦点的 Launcher。保留原 28 次与延时预算，增加任务实例代际校验，禁止关闭或重启后的旧任务操作新 owner；不改共享 current-activity API。

### 头像取中与动效

原唯一头像 `AsyncImage` 使用默认 Fit：竖图完整挤在方框中央，视觉上成为窄条。现在使用居中 Crop，原图像/失败分支保留，外层强制头像方形。58dp 负一屏头像与 32dp 主页头像共用这一修正。

负一屏齿轮页追加独立头像设置：关闭、流光描边、闪电环绕、呼吸光环、双星环绕；大小为 50%–180%，周期为 300–5000ms，主页右移为 0–96dp。周期越小越快。

新 key 位于原负一屏配置库，自动进入既有备份。缺失新模式时继承旧背景美化开关，缺失新周期时继承旧速度；读取不写回。新界面的用户操作同步旧开关/速度，旧界面的用户操作仅在精确 3220 清除相应新覆盖值，两个入口可以互相接管。

负一屏放大外环时为外框预留真实布局空间，头像图像和点击目标仍保持原尺寸。主页只整体移动现有透明标题容器，内部图像与动效锚点同步；右侧空间以原生 `coz` 按钮容器为界，实际高度不足时仅收紧主页有效动效倍率，保留配置值及负一屏完整倍率，不改变微信标题栏高度。过窄时隐藏不可容纳的标题容器，空间恢复后按既有 layout 再显示。

动画使用复用的 Path/Paint/采样数组；负一屏关闭开始、后台、失焦、脱离窗口与列表离屏均停止绘制任务。会话直接 stop gate 先于 Compose owner 暂停，避免等待重组才能停帧；主页不创建第二套 Compose 动效。

### 文字状态的等待与错误

原生 ABI 尚未安装时，旧代码返回 Error，原状态机便提前结算；主页又只在后续 layout 触发下一读，晚就绪可能持续显示旧状态。

原生准备中返回 Loading，继续使用负一屏既有有界补读；主页单 pending job 对 Loading/账号尚未就绪执行最多 24 次、间隔至少 1500ms 的补读，无额外无限 ticker。Ready、NoStatus 和真实终态 Error 仍结算，暂停、换账号和销毁保留原代际/取消边界。

原生安装的有限重试可长于这段首次等待，因此原生 ready 或最终失败还会通过 `addStatusListener` 在主线程通知当前界面补读一次。通知核验当前 owner、运行代际及注册 token；正在读取时合并为一次 pending，暂停不启动任务，关闭注销订阅且已排队旧回调不得复活界面。

### 钱包余额

旧 Source 在 native binding 尚未安装时直接丢弃卡片刷新；安装完成只读缓存，不主动查询。卡片先打开且微信无余额缓存时，可持续显示 `¥ --`。另一个独立缺口是钱包查询依赖全局服务 getter 的异步准备，钱包自身并未验证这一依赖。

现在只记录当前有效卡片的一次刷新需求，在原生绑定可用后重放；无卡片需求时不触发查询。钱包独立验证并缓存精确 `fi5.n0.c(Class):fi5.m` 入口，复用原生 `mn3.q.a(null, true, false, 0)` 查询及 `j1.j` 余额写回监听，不虚构余额、不用自建接口替代微信。

Source 的需求代际与余额代际分开：暂停/关闭取消待执行需求，切号/插件生命周期使旧余额读取失效；读取在锁外进行，发布在同一绑定与同一代际下提交。取消、恢复及旧主线程任务未完成的交错都不得吞掉新需求。原遮罩与卡片操作不变。

## 保真与证据边界

- 原 17 个 UI/控件的来源清单不变，仅精确剥离用户要求的唯一头像 Crop/Center、头像 frame 调用及齿轮页两行桥接后，对原归一哈希校验；删除这些桥接的负控必须失败。
- 原三语言 570 项资源不变，新头像文案放在每个语言的独立 XML，未改写原资源哈希。
- 分组测试执行完整生产 Runtime/Feature/Hooks/Options、真实 CurrentActivityApi 与 Kava；Android/Xposed/Compose 为明确平台 ports。基线实际编译成功后，以专属行为退出码 42 证实 late-install 缺口。
- 动效测试以 recording Canvas 观察逐条绘制命令，完成 600 组旧实现差分和四模式 1440 帧对象复用检查；这与真实 Android SDK 编译、NATIVE 像素渲染是不同证据。
- 头像 Crop 使用同一窄竖红绿蓝图作修前/修后 NATIVE 像素采样，原点击仍只触发一次。列表离屏测试实际滚动 LazyColumn 并核验 effect 停止与 callback 释放。
- NATIVE 直接停止检查在 Compose owner 已进入 CREATED、尚未重组时验证关闭即停，同帧重开可恢复，close 后不再复活，销毁清空注册。Robolectric 焦点丢失输入未实际派发至 AndroidComposeView，该子项明确记录未覆盖；独立效果 behavior 的 focus gate 检查与此分开，不冒称真窗口失焦验证通过。
- 主页布局测试执行真实 Runtime，覆盖不同密度、标题高度、按钮宽度、模式、倍率和偏移；配置测试执行真实 Storage/Backup 与独立 JVM 重启重载，不以手写配置模型代替。
- 主页补读测试使用真实 coroutines-core/test、虚拟时钟和完整生产函数闭包；真实 Native、账号和窗口行为仍分别由对应 ports 明示。
- SDK/K2/Compose、JVM 行为、NATIVE 渲染和正式 APK DEX 接线检查，均不等同于在用户设备上完成微信余额实读或手势观感验收。

## 持续回归入口

```sh
python3 -B scripts/test_group_bar_cold_start.py
python3 -B scripts/test_group_bar_cold_start.py --mutant missing-native
python3 -B scripts/test_group_bar_cold_start.py --mutant wrong-gate
python3 -B scripts/test_group_bar_cold_start.py --mutant unfocused-native
python3 -B scripts/test_group_bar_cold_start.py --mutant stale-probe
python3 -B scripts/test_home_avatar_effect_modes.py --mutants
python3 -B scripts/test_home_avatar_preferences.py --mutants
python3 -B scripts/test_home_side_panel_3220_attach.py
python3 -B scripts/test_home_toolbar_pending.py --mutant
python3 -B scripts/test_home_status_3220.py
python3 -B scripts/test_home_status_3220.py --mutant pending-error
python3 -B scripts/test_home_status_3220.py --mutant drop-wallet-refresh
python3 -B scripts/test_home_status_3220.py --mutant wallet-epoch
```

以上命令加入原八 suite 流水线及逐条命令守卫。旧设置资源隔离、Feature 可选失败隔离、Drawer 手势与关闭像素保留、旧版本、原配置事务及性能回归继续执行，不以新增专项替换既有检查。
