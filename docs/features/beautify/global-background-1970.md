# 应用全局背景与禁用聊天背景压暗（WeKit 1970）

入口：**实用 → 美化**。两项功能默认关闭，可分别使用。想让微信原有的聊天壁纸在暗色模式下保持原亮度，只需开启「禁用聊天背景压暗」，再进入聊天触发微信初始化背景，无需导入全局图片。其他界面功能见 [1970 适配总览](../../UI_1970.md)。

## 设置与图片管理

两个[设置页](../../../app/src/main/java/t/mma/ui/miuix/GlobalBackgroundMiuixPage.kt)共用 `Hchat_global_background_config`，仅在微信主进程中启用对应功能。

| 选项 | 偏好键 | 默认值与行为 |
| --- | --- | --- |
| 应用全局背景 → 启用全局背景 | `enable` | 关。功能 ID 为 `global_background`。关闭时移除图片层并恢复状态栏，保留已选图片。 |
| 选择图片 / 清除图片 | `global_bg_uri`、`revision` | 初始无图。选择成功或清除后递增修订号；清除只移除图片和标记，保留透明度、状态栏设置和开关。 |
| 透明度 | `global_bg_opacity` | 10%，范围 1%–80%。数值直接对应图片层的 alpha，数值越大，图片越明显。 |
| 状态栏背景透明 | `global_bg_transparent_status_bar` | 关。开启全局背景后，即使未选图也能单独使用此项。 |
| 禁用聊天背景压暗 | `disable_chat_background_dimming` | 关。功能 ID 与偏好键同名，独立于全局背景开关。 |

[选图器](../../../app/src/main/java/t/mma/hooks/items/globalbackground/GlobalBackgroundPicker.kt)优先使用系统「打开文档」，没有对应处理程序时退回「获取内容」。结果监听只认本次 Activity 和请求码，返回或取消后释放。[图片存储](../../../app/src/main/java/t/mma/hooks/items/globalbackground/GlobalBackgroundSettings.kt)只接收 `content` URI，在私有资源目录 `resources/global_background/` 保存原始字节。偏好 `global_bg_uri` 只接受固定文件标记 `global_background.png`，既不保存外部 URI，也不把 JPEG、WebP 等转码为 PNG。

导入先写同目录临时文件，再验证可解码性。文件须非空且不超过 32 MiB，单边至多 8192 像素，总像素至多 32 × 1024²。按 2 的幂采样，目标为单边不超过 3072 像素、总像素不超过 4 × 1024²；实际位图分配超过 16 MiB 时丢弃。提交前复核取消状态与修订号，再原子替换文件；取消、校验失败及过期请求保留原图。清除同样要匹配修订号。

## 窗口、预览与原生遮罩

- **图片层**：[全局背景运行时](../../../app/src/main/java/t/mma/hooks/items/globalbackground/GlobalBackgroundRuntime.kt)在总开关开启且已配置图片或透明状态栏时运行。每个符合条件的 Activity 在恢复时最多挂一个居中裁切的 `ImageView`，不接收点击或焦点。窗口共享同一修订的解码结果，调节透明度无需重新解码。窗口停止时移除图片、焦点监听并恢复状态栏；关闭功能后，迟到的旧解码结果不能重新挂图。
- **预览**：[排除表](../../../app/src/main/java/t/mma/hooks/items/globalbackground/BackgroundPolicy.kt)按 Activity 完整类名匹配，例如 `BaseScanUI`、`ImageGalleryUI`、`SnsBrowseUI`、`VideoActivity`，仅排除图片层，不排除透明状态栏。普通页面内嵌的 `MultiTouchImageView` 挂到窗口时也隐藏所属 Activity 的图片层，最后一个预览控件脱离后才恢复，其他窗口不受影响。
- **状态栏**：原有「沉浸式背景」启用且任一槽位有图时，全局背景让出状态栏，图片层仍按自己的开关运行。[透明状态栏](../../../app/src/main/java/t/mma/hooks/items/globalbackground/TransparentStatusBar.kt)优先处理系统状态栏背景，另检查顶部短色条，排除导航栏、容器和可交互控件。Android 11 起仅在能读回窗口适配策略时修改该策略，否则使用可撤销的布局标志位。恢复时保留宿主后来设置的颜色和替换过的背景对象。
- **聊天压暗**：[聊天背景初始化订阅](../../../app/src/main/java/t/mma/hooks/items/globalbackground/ChatBackgroundInit.kt)按宿主类加载器共享，沉浸式聊天背景和禁用压暗各自订阅，最后一个订阅关闭才释放入口。[遮罩处理](../../../app/src/main/java/t/mma/hooks/items/globalbackground/DisableChatBackgroundDimmingFeature.kt)等原生初始化成功后，只查看组件声明的非静态 `ImageView` 字段，隐藏背景恰为 `ColorDrawable(0x99000000)` 的视图。原本为 `GONE` 的视图不登记；关闭时仅对仍为 `GONE`、仍持有原背景对象且颜色未变的视图恢复原可见性。

## 宿主复核证据

下表是两份微信 APK 的 **DEX 静态核对**，版本号及资源名用 `aapt2` 交叉核对。每个样本的聊天初始化与预览初始化各命中一个候选。聊天组件包为 `com.tencent.mm.ui.chatting.component`，预览类为 `com.tencent.mm.ui.base.MultiTouchImageView`。

| 微信 / versionCode | 聊天初始化 `()V` | 预览初始化 `()V` | 聊天组件的图片与遮罩 |
| --- | --- | --- | --- |
| 8.0.78 / 3180 | `classes11.dex` → `v2.y0()` | `classes16.dex` → `MultiTouchImageView.t()` | `f` 图片、`g` 遮罩 |
| 8.0.80 / 3220 | `classes8.dex` → `a3.y0()` | `classes15.dex` → `MultiTouchImageView.t()` | `f` 图片、`g` 遮罩 |

[入口定位](../../../app/src/main/java/t/mma/hooks/items/globalbackground/BackgroundEntry.kt)不硬编码表中的混淆名或字段序号。聊天入口用同一方法中的 `MicroMsg.ChattingUI.ChattingBackgroundComponent` 和 `initBackground: info:%s bgId:%s` 两个完整字符串定位，复核组件存在 `ImageView` 实例字段。预览入口限定上述预览类、`final` 方法及调用 `ImageView.setScaleType`，在初始化前登记控件。两者均要求公开、非静态、非抽象、非 native 的无参 `void` 方法。先按当前宿主运行环境读取缓存并复核签名，未命中时再搜索；候选为零或不唯一时跳过该入口，不猜测方法。

## 回归与实机边界

在仓库根目录配置 `JAVA_HOME`（JDK 17+）和 `KOTLIN_LIB_DIR`（Kotlin 编译器及标准库所在目录），执行 `python scripts/test_globalbackground_1970.py`。[专项脚本](../../../scripts/test_globalbackground_1970.py)直接编译生产 Kotlin 类并执行 JVM 断言。本次三组均通过：图片限制、原子替换与过期请求；共享订阅、加载器隔离与遮罩恢复；共享解码、预览隔离、状态栏交接、关闭及重启。

JVM 用替身模拟 Android 窗口、解码器、任务队列和宿主入口。静态命中和 JVM 通过都不代表实机验收完成。以下场景需在 **8.0.78/3180 与 8.0.80/3220 分别实测**，记录 Android 版本、厂商系统和日夜模式：

1. 用系统选择器导入、取消、替换和清除图片，再试损坏或超限图片。确认失败后原图仍在，退出选图页后没有迟到的写入，重启微信后能读回已导入图片。
2. 在首页和聊天切换 1%、10%、80%，检查文字可读、按钮可点、滑动正常。进入扫码、图片查看、视频及页内多图预览，核对图片层隐藏、返回后只恢复一层。
3. 无图单开透明状态栏，再与沉浸式背景交替启停；切换前后台、横竖屏和日夜模式，检查顶部色条、内容边距、状态栏图标对比度及底部导航栏，关闭后核对恢复效果。
4. 暗色模式为聊天设置微信原生壁纸，仅开禁用压暗后重新进入聊天。再同时启用沉浸式聊天背景，分别按两种顺序关闭，核对壁纸本身未被误隐藏、剩余功能继续生效、最后退出时遮罩恢复。

## 来源

适配自 Ujhhgtg/WeKit `e09e52aabbfbf8370c1b149371821c76258c6c5d` 的 [ApplyGlobalBackground.kt](https://github.com/Ujhhgtg/WeKit/blob/e09e52aabbfbf8370c1b149371821c76258c6c5d/app/src/main/java/dev/ujhhgtg/wekit/features/items/beautify/ApplyGlobalBackground.kt) 和 [DisableChatBackgroundDimming.kt](https://github.com/Ujhhgtg/WeKit/blob/e09e52aabbfbf8370c1b149371821c76258c6c5d/app/src/main/java/dev/ujhhgtg/wekit/features/items/beautify/DisableChatBackgroundDimming.kt)，沿用 Hchat 的设置、资源与生命周期管理。参见 [GPL-3.0 许可文本](../../third_party/monet-engine-module-generator-GPL-3.0.txt)。
