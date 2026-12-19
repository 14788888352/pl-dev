# 微信 8.0.78 昵称胶囊渲染离线证据

## 输入与复现

- 目标：微信 8.0.78 / versionCode 3180，沿用功能现有精确版本门。
- 本地 APK SHA-256：`41f7dc1f720767fa78fa20dd13ea034b817bbf6ebd23dfd1324c647499c9c1ba`。
- 使用 dexlib2 3.0.9 读取 APK 中各 `classes*.dex`，baksmali 3.0.9 导出下面列出的目标类；未运行 Gradle、未改 APK。
- 完整 Smali 和导出索引仅在本目录的 ignored `smali/` 与 `export-*.tsv` 留存；提交只包含本摘要。持有相同哈希 APK 后可按下面精确 descriptor 独立复核。

## 继承和实际绘制入口

| DEX | 类型 | 实际父类 / 入口 |
| --- | --- | --- |
| classes6 | `Lcom/tencent/mm/view/x2c/X2CTextView;` | `Landroidx/appcompat/widget/AppCompatTextView;`，属于 Android TextView/Layout 路径 |
| classes14 | `Lcom/tencent/mm/ui/widget/MMNeat7extView;` | `Lcom/tencent/neattextview/textview/view/NeatTextView;`；`onDraw(Canvas):void` 调用父类同签名方法 |
| classes14 | `Lcom/tencent/neattextview/textview/view/NeatTextView;` | `Landroid/view/View;`，自定义 `onDraw(Canvas):void` |

Neat 的 `onDraw(Landroid/graphics/Canvas;)V`：

1. 先调用 `View.onDraw`。
2. `e:Z == true` 时保存 Canvas，平移 `getPaddingLeft()/getPaddingTop()`，调用 `getWrappedTextView():TextView` 的 Android `Layout.draw(Canvas)`，随后恢复 Canvas。
3. 正常 Neat 路径读取 `d:Le16/c;`，保存 Canvas，按 **`getPaddingLeft()` 和 `getVerticalOffset()`** 平移。
4. 遍历布局 `Le16/c;->k:LinkedList` 中的字符背景/点击记录，调用 `Ld16/b;->b(Canvas,TextPaint,List):void`，第三个参数来自 `Le16/c;->j:ArrayList` 行记录。
5. 随后按 `Le16/c;->j` 中的行记录绘制正文。

`getHorizontalOffset():float` 在部分 gravity 下会返回居中偏移；该值供命中测试使用，**正常 Neat onDraw 的横向平移直接使用 paddingLeft**，背景需跟随实际绘制而非沿用旧命中测试偏移。

## `m()/g/d/e/f` 精确语义

- `NeatTextView.getLayout():Le16/a;` 返回 `Lcom/tencent/neattextview/textview/view/c;` 代理，接口在 classes2，其余实现在 classes14。
- `view/c.m():List`：`NeatTextView.e == true` 时返回 null；否则委托 `NeatTextView.d:Le16/c;->m():List`。
- `Le16/c;->m():List` 从 `k:LinkedList` 过滤 **运行时类型恰为 `Ld16/c;`** 的记录，缓存到 `E:LinkedList`。
- `Le16/c;` 构建 `k` 时读取 `ClickableSpan` 数组及对应起止数组，并调用 `Ld16/c;-><init>(IILandroid/text/style/ClickableSpan;)V`。
- `Ld16/c;` 继承 `Ld16/b;`，父构造器 `Ld16/b;-><init>(IILandroid/text/style/CharacterStyle;)V` 保存：
  - `e:I`：文本 UTF-16 起点；
  - `f:I`：文本 UTF-16 终点（exclusive）；
  - `g:CharacterStyle`：原始 ClickableSpan；
  - `d:LinkedList`：按行切分的 RectF，初始为 null。
- `Ld16/c;->b(Canvas,TextPaint,List):void` 的第一条业务调用是 `Ld16/b;->a(List):void`。
- `Ld16/b;->a(List):void` 仅在 `d == null` 时初始化矩形；按跨度 `e/f` 和每行 `Le16/d;->f/g:I` 求交，调用 `Le16/d;->d(II):RectF` 生成每行矩形。
- `Le16/d;->d(II):RectF` 用逐 UTF-16 宽度与行起点计算 left/right，使用该行 `t:RectF` 的 top/bottom；`t` 在行构造器已完成初始化。

因此 before-onDraw 背景 Hook 首帧若只读取 `entry.d`，会读到 null；修复使用与原生绘制相同的 `entry.a(nativeLayout.j)` 预初始化，再在原正文之前绘制背景，原生稍后调用该方法因已有缓存而直接复用。

## 生产修复对应关系

- 用无测量影响的 `CharacterStyle` marker 保存背景范围，保留原内容、UTF-16 索引、ProfileSpan 和按 code point 的前景色跨度。
- X2C 依据 `view is TextView` 走 Android `Layout.getSelectionPath`；Neat 正常路径使用上述 visual records；Neat `e` 回退使用 wrapped TextView 的 Layout。
- Neat 仅消费 `g is ProfileSpan` 且 `e/f` 与 marker 相交的记录；按同一 mention 的同一行合并/去重矩形。
- 父类和子类 onDraw 同时安装时通过每线程、每 View 深度计数绘制一次；TextView 公共 onDraw Hook 另做目标类实例过滤。
- Canvas 绘制异常隔离并一次记录原 Throwable，Android Layout 分支通过 finally 恢复 Canvas；关闭设置每次绘制即时跳过并清除记忆状态。

## 自动验证范围

`python scripts/test_mention_highlight_capsule.py`：

1. 真实 Android SDK 36 定向编译完整生产 `MentionHighlightFeature`、设置、scope、binding lookup 与消息模型；项目服务/Xposed 用显式桩，不是复制实现。
2. 同一份完整生产文件使用 JVM Android 图形夹具执行 48 项断言：原生 UTF-16 点击范围、emoji/code point、重复成员、多 mention、Neat 首帧初始化/去重/跨行/偏移、X2C/Android Layout/RTL、透明与关闭、父子 draw 防重、异常与 Canvas 恢复、实际 textHook plain setter 缓存复用与背景色 cacheSpec 失效。

上述是离线 ABI/编译与 JVM 语义验证。未进行微信设备截图验收、实际 Xposed 调度验收或帧率测量；真实宿主字体/主题/气泡边缘裁剪和设置后可见行重绑仍属于设备验收范围。
