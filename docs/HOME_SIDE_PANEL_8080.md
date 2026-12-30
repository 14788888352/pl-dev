# 首页侧边栏 8.0.78/8.0.80 ABI profile

首页侧边栏的运行时入口仍然是 `com.tencent.mm.ui.LauncherUI` 的生命周期和 View 树挂载。

安装前按 versionName/versionCode 选择 profile，并校验 MainUI 主会话字段与 ConversationListView adapter 字段。校验或 LauncherUI 定位失败时，Feature 立即销毁 Runtime；不会留下偏好监听、生命周期/聊天页订阅，也不会允许后续 Activity 事件绕过 profile 门控。

## 精确 profile

| 微信 | versionCode | `MainUI` 主会话字段 | 字段类型 | `ConversationListView.n` 类型 |
|---|---:|---|---|---|
| 8.0.78 | 3180 | `x` | `com.tencent.mm.ui.conversation.r` | `com.tencent.mm.ui.conversation.v5` |
| 8.0.80 | 3220 | `w` | `com.tencent.mm.ui.conversation.r` | `com.tencent.mm.ui.conversation.b6` |

8.0.80 的 `MainUI.x` 是另一字段，类型为 `com.tencent.mm.ui.conversation.b6`，不能当作 8.0.78 的主会话 `r` 字段使用。

## APK 证据

证据来自本轮静态抽取的 JADX 输出和对应 DEX：

- 8.0.78 `MainUI`：`C:\Users\Administrator\AppData\Local\Temp\hchat-audit-out\Main78.java`，主会话字段 `x:r`。
- 8.0.80 `MainUI`：`C:\Users\Administrator\AppData\Local\Temp\hchat-audit-out\Main80.java`，主会话字段 `w:r`，同时存在 `x:b6`。
- 8.0.78 `ConversationListView`：`C:\Users\Administrator\AppData\Local\Temp\hchat-audit-out\Conv78.java`，字段 `n:v5`。
- 8.0.80 `ConversationListView`：`C:\Users\Administrator\AppData\Local\Temp\hchat-audit-out\Conv80.java`，字段 `n:b6`。
- 原始 DEX 类分布：两版 `MainUI`、`r`、`ConversationListView` 位于 `classes11.dex`；两版 `LauncherUI` 的定义位置分别是 8.0.78 `classes11.dex` 与 8.0.80 `classes15.dex`。

运行时只使用 profile 做 ABI 校验，侧边栏实际挂载仍走 `LauncherUI` 生命周期和当前页面 View 树。

## 3220 原版界面与原生资料

8.0.80/3220 的负一屏和首页头像栏直接使用 WeKit 原版 Material 3 组件；8.0.78/3180 保留已有实现。迁入边界与回归入口见 [负一屏原版迁入](HOME_SIDE_PANEL_ORIGINAL.md)。

文字状态、原生状态图标、钱包缓存及原生余额刷新使用独立 `HomeSidePanelNative8080` owner，按精确构建号及主进程安装，功能停用时释放。反射完整签名、原始 DEX 分布与钱包枚举名的校验证据见 [3220 原生接口证据](HOME_SIDE_PANEL_NATIVE_8080.json)。原版硬编码的钱包缓存类与 3220 实际类不一致，因此没有直接照搬未核实的混淆类名。
