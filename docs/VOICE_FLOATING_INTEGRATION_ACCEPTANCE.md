# 640 后续修复整合验收记录

## 变更范围

本轮以 6.4.0 / versionCode 606 / `e672c6733c64fcc2a90f755a97e6ceee4a69c91a` 的 Hchat 签名包与同提交 R8 mapping 为旧成品基线；新增行为只针对微信 8.0.80 / 3220，不扩大其它版本的入口。

- 引用问小微共同失败是专属 observer 生命周期认领在 `c3(d3)` 构造期依赖可能为空的 callback receiver；现在按 marker 参数和线程局部构造栈匹配真实 `readyForLifeCycle` 对象。文字、图片业务协议未作推测性扩大，保留 Hchat 审阅和人工发送门槛。
- 首页扩展补齐宿主可达的 ConversationRecyclerView 路径，并保留原 ListView 入口。640 旧签名包仍含 home feature、root 和 hook callback，R8 合并不是已证实的故障原因；准确证据、宿主 header token ABI 及边界见 `HOME_EXTENSION_8080_RECOVERY.md`。
- 语音播放器增加默认 OFF 的应用内悬浮播放、四样式和位置配置，使用同一消息级 player/session。开关关闭仍按原 Activity 生命周期暂停与释放；设置、状态与归一化位置进入现有配置备份，详见 `VOICE_FLOATING_PLAYER.md`。

## 验收证据

以下检查使用本地 JVM/Android SDK 双边界 fixture，不运行 Gradle，也不连接 Android 设备。新小微、悬浮播放器的专项和原调用方既有回归均需在提交前通过；正式流水线仍会在干净 Linux runner 重新执行全组：

- 小微：`test_quote_ai_xiaowei_session.py`、`test_xiaowei_backend_recovery.py`、媒体/Runtime/Handoff/SDK 旧套件，涵盖 null receiver、嵌套/并发 foreign observer、database trace/卡片身份、取消及清理门。
- 首页：`test_home_extension_8080_regression.py`、`test_home_extension_shutdown.py`、`tests/home-extension-recycle/run.py`，包括真实宿主 APK 静态 ABI 与 R8 旧成品边界。
- 语音：`test_voice_floating_player.py`、`test_voice_panel_runtime.py`、`test_voice_panel_forward.py`、`test_voice_panel_player.py`、`test_voice_panel_lifecycle.py`、`test_voice_panel_contracts.py`、`test_voice_panel_geometry.py`、`test_voice_panel_warning.py`、`test_voice_panel_encrypted.py`、`check_voice_panel_ui_sdk.py`。覆盖四款实际 View 绘制、拖动误触、跨 Activity 单 player/lease、延迟准备、音轨切换、失败重试、账号 guard、旧转发行为、播放末尾重播及默认 OFF 清理。完整七份生产源码通过真实 Android 36、Compose、Miuix 与 Java database-listener SAM 编译。
- 配置备份：`tests/config_backup/archive.py` 直接编译生产 voice preferences；8 组旧开关组合、四种样式、X/Y Float 坐标完成导出/恢复 round-trip；旧备份缺少新 key 时默认浮窗 OFF 和标准款，解码当前 wav 不进入备份。
- 工作流守卫：`test_ci_regression_parallel.py`、`test_unified_release.py` 检查新 suite 仍在既有并行分组且发布/R8/双 ABI 命令保持。

Windows 当前隔离环境在既有 `test_voice_panel_8080.py` 临时写入 `Activity.class` 时返回 Permission denied；该本地路径未修改 ACL，交由正式 CI 的干净 runner 按原测试执行。配置备份脚本在本轮已有完整通过记录，后续相同源文件复跑亦遇到 Windows 临时目录 `Context.class` 写入权限错误，不以这次环境失败替代功能通过证据，CI 必须再次成功。桌面没有 adb 设备，因此不宣称真机 UI 像素、系统音频中断、真实微信小微生成或新首页分支现场通过。

## 正式交付门槛

集成源码以一个中文 commit 只推送 `main` 一次。仅在同一 SHA 对应的 `android-single.yml` 八个回归分组、正式签名 R8 构建、发布及 mapping 全部通过后，才可标记完成并交付。APK 应保留 `arm64-v8a`、`armeabi-v7a`，mapping 名必须含该 commit 的完整 SHA。发布后核验版本、证书连续性、APK SHA-256、mapping gzip、tag/Release/SHA 与 DEX 中新旧 View/Xposed callback ABI。
