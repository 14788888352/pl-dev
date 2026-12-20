# 艾特昵称胶囊修复与两项增强功能

## 本轮范围

主线 `main` 统一发布一个 APK。宿主版本判断只约束对应功能路径，不按微信版本分包。

## 艾特昵称胶囊

旧实现使用 `ReplacementSpan` 重新测量和绘制文字，微信 Neat 自绘链不保证执行该绘制回调，因此可能只有前景高亮而没有胶囊。
新实现保留原文、逐码点前景色和 `ProfileSpan` 点击范围，仅附加无度量副作用的标记，在原生文字绘制前绘制背景。

- 8.0.78 的 `X2CTextView` 继承 `AppCompatTextView`，使用 Android `Layout` 的逐行选区路径计算背景。
- `MMNeat7extView` 继承 `NeatTextView`，不属于 `TextView`；使用 Neat 原生 visual 记录的 `e/f` 范围、`g` 点击 span 和 `d` 矩形列表。
- 首帧矩形尚未生成时，使用原生 layout 的行列表调用同一记录的初始化方法；偏移与原生 `paddingLeft/getVerticalOffset` 一致。
- 同一昵称的同一行矩形去重并合并，多行各画胶囊；多个昵称各自绘制。
- override/super 嵌套绘制使用线程内深度去重；关闭时停止绘制，复用行按当前文字校验缓存；绘制失败限频记录且不打断宿主绘制。

完整生产 Feature、设置、范围解析和消息模型通过 Android 36 SDK 定向编译，同一生产源码在 recording Canvas JVM 夹具中通过 **63 项断言**。
仅 8.0.78/3180 注册额外绘制；8.0.80/3220、构建号不符、版本未知时仍保留原有高亮和资料点击路径，不缓存胶囊标记。
覆盖原生 UTF-16 点击/颜色范围、Neat 首帧与偏移、X2C、RTL/跨行、多昵称、设置颜色缓存失效、复用、透明与关闭、嵌套绘制和异常隔离。
APK 字段/方法依据见 `scripts/tests/mention_capsule/evidence` 中的证据摘要。

## 加入群聊自动免打扰

入口位于 **实用 → 增强 → 加入群聊自动免打扰**，默认关闭。
每次启用先记录当前账号已有群，不修改旧群的通知设置；之后观察到的新群使用公共原生 RoomSDK 免打扰 API，成功提交后去重。
关闭后不继续处理；重新开启把当时已有群作为新基线，不追溯关闭期间加入的群。

账号始终读取实时 userinfo，基线、订阅和队列使用账号代次隔离；账号未知或切换时停止跨账号处理。
订阅与基线之间补扫，API 暂不可用、失活订阅以及调用失败在后续群变更或主页/聊天页恢复时重试。
运行状态独立保存并排除配置备份，旧归档中的运行状态键也过滤。

8.0.78 APK SHA-256 为 `41f7dc1f720767fa78fa20dd13ea034b817bbf6ebd23dfd1324c647499c9c1ba`。
`classes13.dex` 中 `ChatroomInfoUI.onPreferenceTreeClick` 的调用链为 `uf0/e.bj(String):pe5/f → pe5/f.h(String,int,int):factory/a → factory/a.b():void`，与现有 DexFinder 字符串和签名定位一致。
同时允许精确的 8.0.78/3180 与 8.0.80/3220，保留已验证旧版集合；同名但构建号不符时停用该功能。
生产 Runtime、Settings、Feature、Provider 及真实 PreferenceRuntimeOwner/FeatureResourceScope 完整编译执行，**101 项断言**通过。

## 微信 DPI 修改

入口位于 **实用 → 增强 → 微信 DPI 修改**，默认关闭。
目标密度范围 **120–640 DPI**，界面按 20 DPI 步进；`0` 表示跟随系统，恢复的范围内非步进值也能正确回显。
只修改微信自身 Application/Activity 资源，不写系统显示设置，不修改 `Resources.getSystem()`。
启用时更新当前资源，新 Activity 创建前和页面恢复时应用；重启微信后完整生效。

- 保留字体缩放、物理 `xdpi/ydpi`、方向、语言等原生配置。
- 按原密度折算 `screenWidthDp/screenHeightDp/smallestScreenWidthDp`，关闭时只恢复密度相关字段，不回滚旧方向或语言。
- 安装与销毁幂等，失败安装清理 Hook；关闭解除 Hook 并逐资源恢复，恢复失败保留原始密度供后续启停重试。
- 用户开关和目标值参与配置备份，资源快照仅内存保存。

完整生产文件通过 Android 36 SDK 定向编译，并通过 **6,849 项 JVM 断言**，覆盖全 DPI 范围、密度折算、多资源、生命周期、系统资源隔离、原生配置更新、失败清理与重试。

## 集成验证与边界

正式单频道 Actions 包含三个专项入口、124 项注册审计和生产配置归档往返测试。
归档覆盖 DPI 自定义值、昵称胶囊颜色和自动免打扰开关，并验证新旧免打扰运行状态不被导出或导入。
本地未运行 Gradle；完整 R8、资源压缩、ARM 双 ABI 与正式签名包由 GitHub Actions 构建。
SDK/JVM 与 APK 静态证据不等于微信设备视觉或真实入群验收，本轮未操作微信设备。
