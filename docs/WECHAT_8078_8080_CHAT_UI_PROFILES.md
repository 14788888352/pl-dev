# 微信 8.0.78/8.0.80 聊天标题与提示入口 profile

## APK 证据

本轮比较的样本：

- 8.0.78/3180，SHA-256 `41f7dc1f720767fa78fa20dd13ea034b817bbf6ebd23dfd1324c647499c9c1ba`。
- 8.0.80/3220，SHA-256 `024c53bfc192c463d56b66a676d9133f6d5b1cdcd435601d02d4f6632a333152`。

两份 `resources.arsc` 都包含以下资源名：

```text
ei odk bki ssr bm2 bm4
actionbar_up_indicator obn obr coy fq cm nwr
actionbar_setting_icon actionbar_icon_dark_more
```

运行时使用 `getIdentifier`，所以 profile 保存资源名而不是把 8.0.78 的数值 ID 复制到 8.0.80。

## 折叠聊天标题

两版都存在 `ConvBoxServiceConversationUI`、`HomeUI`、`ActionBarContainer`、`ActionBarOverlayLayout` 与 `odk:ListView` 相关资源。

8.0.78 的 `HomeUI` 声明 `s(Landroid/app/Activity;Landroid/view/View;)V`，它是折叠标题栏 margin 写入入口，因而启用几何修正。

8.0.80 的 `HomeUI` 将同语义入口改为 `v(Landroid/app/Activity;Landroid/view/View;)V`；其 `v` 的 DEX 指令读取状态栏高度、读取目标屏幕坐标、检查一次性修正状态、写入 `MarginLayoutParams.topMargin` 并调用 `setLayoutParams`。`s(Ljava/lang/Boolean;Ljava/lang/Boolean;)V` 属于不同入口，不能套用。

## 聊天新消息/引用提示

两版都存在 `ChattingUILayout`、`ChattingContent` 和 `bki/ssr/bm2`。

`bm2` 继续作为引用提示节点；`bm4` 是原生顶部历史/新消息节点，由宿主维护。

8.0.78 与 8.0.80 都使用相同资源名，因此 `ChatToolbarNewMessagePosition` 只接管 `bm2`，并对两版启用相同的 footer 坐标约束。

## 悬浮聊天标题胶囊

两版都存在 `ChattingUILayout` 与标题布局中的 `actionbar_up_indicator/obn/obr/coy/fq/cm/nwr` 资源名。

两版 profile 使用相同资源名，由运行时 `getIdentifier` 解析当前 APK 的实际 ID。

8.0.78/8.0.80 均进入三段式胶囊；未知版本不进入胶囊，也不把未知资源名套用到旧版本。

已知但未核验的版本继续使用原有整栏回退策略；版本信息缺失时保持原生布局。

## 版本表

| 功能 | 8.0.78/3180 | 8.0.80/3220 | 原因 |
|---|---:|---:|---|
| 折叠标题 margin 修正 | 启用 | 启用 | 78 使用 `HomeUI.s(Activity,View)`，80 使用 DEX 已核实的 `HomeUI.v(Activity,View)` |
| 聊天引用提示位置 | 启用 | 启用 | `ChattingUILayout` 与 `bki/ssr/bm2` 资源名两版一致 |
| 悬浮标题胶囊 | 启用 | 启用 | 标题/菜单资源名两版一致，运行时动态取 ID |

静态 APK 证据不替代微信设备上的视觉和点击验收。
