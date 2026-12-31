# 头像配置与几何真实生产回归

入口：`python3 -B scripts/test_home_avatar_preferences.py --mutants`。

原样编译完整生产 `HomeAvatarPreferences`、`HomeAvatarHeaderGeometry`、`AvatarEffectOptions`、`HomeSidePanelSettings`、`BackgroundBeautySettings`、`DynamicRecallGradient`、`HchatStorage`、`ConversationGroupingExclusion` 与 `HchatConfigBackup`。
三个旧头像开关/速度回调从 `MiuixSettingsPagePart10.kt` 完整提取正文，精确版本 gate 从真实 `OriginalHomeSidePanelSettings.supports` 提取，连同实际配置类编译执行，并同时在 Android36/37 SDK 编译。

覆盖新默认、缺键继承旧配置、两个旧开关都开启时闪电优先、显式关闭、四种稳定模式、未知模式关闭、有限值/非有限值范围、读取零写回、setter 双写旧 bool/period、旧三个真实回调恢复旧配置权威，以及 3180、错误版本名/构建号/包名零新键修改。
几何使用 8 固定预期和 336 组 density/宽度/按钮/offset=0..96dp 组合断言，追加动态 minimum 的固定像素预期、非有限值/范围归一、四模式/三倍率/六密度的 288 组实际绘制上界与 minimum±1 像素边界。
主页 `fitSize` 另按四模式的 56dp 独立预期，及 1728 组模式/倍率/密度/高度/左右空间组合，验证全部绘制边界、无效密度、默认倍率和小于最低倍率时停效果。

使用真实 ZIP 备份导出/导入/再次导出导入五种模式，核对新键类型及旧库值保留、运行库排除、旧归档缺失新键仍保持继承语义；第二个 JVM 使用磁盘文件重载，核对浮点、整型、模式和零迁移写入。

Android Context/PM/SharedPreferences/Uri 是显式端口，FastKV 是保留类型的 JVM 文件端口；未执行 FastKV native。
`Color` 只是无关的解析端口，本专项未验证绘制。
Windows 下仅对备份实现临时副本的三个 POSIX 路径分隔表达式做与既有 archive 回归相同的替换，具体替换、全部输入哈希及提取回调存入 summary。
SDK 阶段只替换项目存储服务，Android API 使用真实已安装平台，无 Android double。

依赖为已有 JDK21、Kotlin、org.json:json:20240303；配置使用 `JAVA_HOME`/`KOTLIN_LIB_DIR`、`JSON_JAR`、可选 `ANDROID_JAR` 或 `ANDROID_HOME`、`HCHAT_TEST_TMP`。
无网络下载、Gradle、设备和 Compose 渲染。
`--mutants` 要求每个突变先成功编译，再以专属断言加 JVM exit42 拒绝：显式关闭失效、越过右按钮边界、恢复固定 52dp 导致大效果外溢、主页跳过有效倍率收紧、旧动效双写失配、旧速度回调漏清新键。
