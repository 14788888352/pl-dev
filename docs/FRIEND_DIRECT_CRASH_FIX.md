# 好友直达统计胶囊点击闪退修正

## 输入与证据边界

用户报告 `v5.5.9` 点击群员统计胶囊后立即退出。对应发布提交为 `676eddd0f1e7a4ce5a9c7d579fe23c834540a672`。本轮下载了该 Release 的正式 APK，并核对最终 DEX 中的弹窗调用顺序。手机现有导出日志早于这次版本，Android crash buffer 接口未开启，因此没有将旧日志当成本轮崩溃栈。

## 已确认的触发路径

`GroupMemberStatisticsSurface.showBlurredOverlay()` 原来先调用 `AlertDialog.Builder.create()`，再调用非零 `Window.setBackgroundBlurRadius()`，最后才 `show()`。

正式 APK 的 DEX 中，`Lhj/c0;->j` 在代码单元偏移 `0x00a7` 调用封装 `La1/c;->B`，该封装直接调用 `Window.setBackgroundBlurRadius`；`Dialog.show()` 位于后面的 `0x00be`。这不是仅由源码推测的顺序。

[AOSP Android 16 PhoneWindow](https://raw.githubusercontent.com/aosp-mirror/platform_frameworks_base/android-16.0.0_r1/core/java/com/android/internal/policy/PhoneWindow.java) 的 `setBackgroundBlurRadius` 在设备支持跨窗口虚化且半径变化时直接执行 `mDecor.setBackgroundBlurRadius(...)`，没有在这里初始化或判空。`AlertDialog.Builder.create()` 不安装 `DecorView`；首次 `show()` 才创建内容和 decor。因此该顺序会在支持虚化的系统触发空 decor 的 `NullPointerException`。独立 Kotlin/JVM 回归使用这一框架行为复现原发布方法；设备唯一根因仍需本次实际 crash stack 最终确认。

传给 `ScrollView.addView` 的普通 `ViewGroup.LayoutParams` 会由 [FrameLayout](https://raw.githubusercontent.com/aosp-mirror/platform_frameworks_base/master/core/java/android/widget/FrameLayout.java) 转为正确参数，不把上一轮编译问题继续当作这次运行时闪退根因。

## 修复

- 提取 `FriendDirectDialogs`：先检查 Activity 是否结束/销毁、decor 是否附着且有 token；使用明确的平台 Dialog 主题。
- 先 `show()` 安装 decor，再配置宽度与可选虚化。虚化单独捕获系统/OEM 异常；失败仍保留已显示的好友弹窗和暗色遮罩。
- 窗口创建、胶囊点击、成员结果回填、头像结果回填等路径增加局部错误边界，保留阶段和原异常堆栈。不把 UI 错误抛回微信主线程。
- 两种标题栏模式共用同一有界成员读取器；同一次加载期间忽略重复点击，切群、退出或关闭后取消旧任务并阻止过期结果显示。
- 好友名单改用 `ListView`/复用行，视口保持至多八行。不再一次性创建全群控件或为每个好友启动一个线程。
- 头像使用最多两个 worker、24 个排队任务和 2 MiB 内存缓存；按图片尺寸先采样再解码，网络/文件输入上限 4 MiB；复用行使用绑定令牌隔离过期头像。
- 对话框跟踪 owner decor detach，功能销毁时关闭对话框、头像队列和相册 Hook。保留头像、昵称、快捷回复、相册选择及发送功能，不关闭原功能绕过问题。

## 验证

- `scripts/test_friend_direct_dialog_crash.py --check-wiring`：执行正式发布版本旧方法作为负对照，确认旧版空 decor NPE；执行真实新 helper，覆盖 show-before-blur、虚化不支持、API 30、OEM 虚化异常、无效/销毁 Activity、BadToken、回调/日志/关闭失败等 15 项。
- `scripts/test_friend_direct_sdk.py`：用实际 Android API JAR 编译 Surface、Dialogs、AvatarLoader、PickerBridge、StatisticsRuntime、WeChatContact 六个生产文件；仅无关项目协作对象使用编译夹具。
- `scripts/test_floating_member_lifecycle.py`：执行生产成员读取器，覆盖 1000 次重复点击仅一次读取、好友过滤、消费者异常隔离、停止任务后无回填、关闭后零新任务。
- `scripts/test_floating_member_statistics.py`：生产统计算法和 SQL 条件回归。
- `scripts/test_floating_member_layout.py`、`test_group_statistics_independent.py`、`check_floating_header_presentation_static.py`：原胶囊布局、共享安装、设置和展示契约回归。

上述测试不是设备实测。完整 APK/R8 编译与签名、Release 上传由本次 GitHub Actions 构建验证；安装后实际点击、切换聊天、反复开关与系统虚化表现需用户复测。
