# 图片重测与折叠会话返回布局修正

> 后续状态：用户安装 5.6.4 后确认两项现象仍存在。以下为前轮历史实现与验证记录，图片临时 pin/underlay 已于后续修正中退役；当前实现及限制见 [本轮说明](UI_FOLLOWUP_565.md) 与 [原生折叠窗口说明](NATIVE_FOLDED_WINDOW_FOLLOWUP.md)。

## 输入与基线

本次用户提供两张截图：聊天中的长截图偶发缩成较小预览；“折叠的聊天”原生标题栏下沉，后方可见会话内容。代码基线为 `9f3b1657ea91deb6aaf4d8047db674a0d6704616`，私有仓库实际仅有 `main` 分支。没有本次微信运行日志、真实 View 树或新的宿主 APK；下述源码缺陷和模型回归不能证明两个截图的唯一根因，也不能替代设备视觉验收。

## 源码确认与改动

### 图片消息的额外测量

`ChatInputMessageUnderlay.resizeContent` 为使消息绘制到透明输入区后方，在原生布局之后重新精确测量和布局整个 `ChattingContent`。该过程会再次测量消息后代；原生媒体使用 `WRAP_CONTENT` 时，额外测量可能依据当时缩略图的固有尺寸选择较小宽高。

新增 `ImageMeasureGuard`，只在这段同步的模块重测事务中，临时保留当前已布局图片的 `WRAP_CONTENT` 尺寸。适用条件包含：消息行有绑定 tag、图片与行没有待处理布局、图片已有非零并一致的 measured/bounds、内容宽度没有改变。固定尺寸、`MATCH_PARENT`、未绑定行和窗口宽度变化保持原生行为。

临时尺寸在 `finally` 逐轴撤销；换 Drawable、换行 tag、换 LayoutParams、异常退出均不会留下永久像素覆盖。原生写入不同的尺寸值会保留。没有跨消息缓存、没有全局 ImageView Hook、没有使用截图像素或统一放大长图。

这针对的是可证实的模块额外测量边界；截图中缺少“同一条消息缩小前后”的宿主测量证据，图片现象的设备闭环仍需安装后复测。

### 标题栏位置与窗口状态

`reparentHeader` 将聊天标题移到 `ChattingUILayout` 的直接父 `RelativeLayout`，旧代码却从 decor 取状态栏高度并直接作为该父容器的 topMargin。父容器已经消费 inset 或位于非零屏幕位置时会重复偏移。

改为由根窗口屏幕原点、当前 inset、顶部间距计算目标，再扣除实际父容器屏幕位置和 padding，补偿其 scrollY，得到父坐标系的 margin。根 inset 对象存在且顶部值为零时尊重零值，仅在根对象缺失时回退聊天布局。

窗口 overlay 按聊天布局实例登记所有者。退出对应聊天时立即释放，不再等待悬浮标题总开关关闭；同一窗口还有其他聊天所有者时保留覆盖模式，其他窗口不受影响。部分 setter 失败立即尝试回滚，恢复失败保留原始快照以便之后释放/关闭重试。

此标题挂载作用域限定真实聊天结构，不直接重排“折叠的聊天”列表原生标题。窗口状态恢复与下面的背景几何恢复针对返回折叠会话页可能残留的共享布局状态；截图对应的实际实例关系仍待设备验证。

### 背景与原生几何归属

旧 `SurfaceSnapshot` 保存第一次接管时的 padding/minimumWidth/minimumHeight，并在后续换背景及退出时重复回放。原生 inset、父容器重挂或媒体布局后来更新后，旧快照会覆盖当前几何；原来仅为少数列表添加豁免，其他祖先仍受影响。

改用 `replaceSurfaceBackground`：每次仅保存这次同步 Drawable 替换前的当前几何，并在 setter 完成或抛错后恢复该组值。长期快照只拥有背景、tint、前景，不再拥有 padding 或最小尺寸。关闭背景、返回会话页和背景保护回写都走相同入口。

## 回归与构建

远端验证工作流执行生产 Kotlin 方法/控制器，不在本机运行 Gradle：

- `test_chat_background_padding_owner.py`：实时 inset、四向 padding、最小尺寸、重复修复、关闭、setter 抛错。
- `test_floating_header_parent_margin.py`：非零窗口原点、父 padding/scroll、零/缺失 inset、重派发和重复计算。
- `test_floating_header_overlay_ownership.py`：多个聊天所有者、多个窗口、原始 true/false 模式、部分启用失败与恢复重试。
- `test_chat_input_underlay.py`：保留既有底部锚点、footer、面板、窗口缩放及稳定一万次刷新回归。
- `test_chat_input_image_measure_guard.py`：真实 underlay 的额外重测触发可缩小媒体夹具，验证尺寸和父行一致；换图、原生重测、旋转、LP 替换、单轴原生改写和异常清理。
- 原有顶部 inset、列表避让、分组栏相对坐标与加密消息协议回归。

工作流随后执行开启 R8 的签名 release 构建、`apksigner verify`、版本元数据读取和 SHA-256 输出，只上传 Actions Artifact。此次验证提交使用 `[skip ci]`，避免推送自动发布流程及其第三方通知；通过手动 dispatch 执行验证。

## 已核验的远端结果（2026-12-07）

- 修复提交：`57b710d8bb3dfd688d17430c7d0ec109e1ab7fbb`。
- APK 构建提交：`8f03fbc2c0f7a38ab17f4db988eec69448362720`，其相对修复提交只调整了工作流完整历史读取和差异检查。
- [构建运行 47762888611](https://github.com/14788888352/pl-dev/actions/runs/47762888611)：布局回归、58 项协议/原格式/普通消息反例、开启 R8 的 release 编译、签名/版本核验、产物上传全部成功。
- APK 包名 `t.mma`，`versionName=5.6.4-ui-fix`，`versionCode=500`，APK Signature Scheme v2 验证通过。
- APK SHA-256：`0e944757fff80d29e0a91401f64b8cc453c96ae7088c7f1767cc377d45d567bb`。
- [下载 Actions 产物 16035488666](https://github.com/14788888352/pl-dev/actions/runs/47762888611/artifacts/16035488666)，压缩包大小 6,522,019 字节，含 APK 与 SHA-256 文件，过期时间 `2026-12-21T06:33:41Z`。
- 后续仅修改回归脚本、工作流和此验证记录，保持应用源码与已通过构建一致；使用 `regression_only` 补跑当前生产源码回归，不重复生成同一应用源码的 APK。

## 设备复测

安装本次签名修复包并重启微信进程后：

1. 同一条图片首绑、加载完成、滑出再滑回、从图库返回，分别观察方图、横图、长截图；同时检查点击查看原图和相邻消息是否重叠。
2. 折叠列表首次进入 → 打开其中聊天 → 返回 → 再进入，覆盖侧滑取消、后台恢复与悬浮标题开关。
3. 切换键盘/表情面板、多行输入和横竖屏，检查输入区、列表滚动位置与标题没有累计偏移。

如果仍出现异常，下一步需要同次运行日志及对应消息/标题的实际父链、绑定身份、LP/measure/bounds、inset；不得用固定缩略图尺寸或固定负 translation 掩盖未定位的宿主变化。
