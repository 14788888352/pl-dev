# 配置自动备份与资源恢复

已实现，验证范围如下，实机验收待进行。

## 配置发现
原 HchatConfigBackup 在 MiuixSettingsPagePart02.kt 中手工列出约 60 个配置库，导入导出共同受该名单限制。现独立为 ui/miuix/HchatConfigBackup.kt，删除旧名单。

HchatStorage.backupPreferenceNames 组合当前包已打开的缓存实例及 Hchat 根目录的 .kva/.kvb/.kvc 文件名，自动发现本次尚未打开的配置库。用户设置名称应使用 Hchat 前缀和字母、数字、下划线、连字符（最长 200 字符），通过 HchatStorage.preferences 或 ConfigStore 保存。新增符合约定的功能无需修改备份名单。空配置库也保留在清单中。

运行数据使用 HchatStorage.runtimePreferences，分类标记持久化于 .runtime_stores；DexMethodCache 已统一接入。兼容现有命名，默认排除 _cache、_seen 后缀、_method_cache 和 _runtime_log。不要用这些名称保存用户设置。未来采用普通 preferences 且不遵循运行数据约定的运行库仍可能被收录，开发者必须正确分类。

加入群聊自动免打扰只备份 `Hchat_group_auto_mute_config` 的 `enable`。账号代次、同步快照和去重记录仅在内存中维护。启动时清理配置库和旧 `Hchat_group_auto_mute_runtime` 中的 `account`、`baseline_groups`、`processed_groups`、`baseline_ready`、`legacy_state_migrated_v1`；归档导入和导出也通过 `GroupAutoMuteSettings.isRuntimeStateKey` 过滤这五个键。

微信 DPI 的开关和输入值保存在 `Hchat_dpi_override_config`，定位缓存不参与备份。艾特高亮的昵称胶囊颜色（含透明度）随 `Hchat_mention_highlight_config` 备份。

`Hchat_chat_input_menu_config` 保存输入栏总开关、卡片、语音和默认关闭的 `tiantian_music` 子项，以及气泡外观的 `bubble_transparency`（0–100，默认 10）、`bubble_background`、`bubble_capsule`、`bubble_foreground`。三个颜色保存规范 `#RRGGBB`，空值随日夜回退；旧配置缺少外观键时使用默认值，缺少卡片/语音子项时继承原总开关，天天动听缺失时保持关闭。外观和开关一起自动归档并执行导出／导入往返验证。

天天动听现加载用户 ZIP 中的原音乐工厂完整面板，原面板设置统一映射到独立 `Hchat_tiantian_music_config`，通过 `HchatStorage.preferences` 自动发现并归档，不再仅备份菜单开关。原 payload 中 9 处旧接口 Key 字面值均改为读取 `tiantian_legacy_api_key_music`，默认空字符串；启用音乐子项后可在输入栏设置页填写自己的“原插件音乐接口 Key”，保存／重置沿用本页草稿流程。该 Key 作为用户配置随归档恢复，不在内置源码附带原值。原面板通过配置保存的字符串／开关／数值也遵循同一库规则；本轮仅实现原音源调用链接入，没有在线验收服务响应。

自定义语音包、封面等受管理资源通过 `HchatStorage.resourceDirectory(context, "tiantian_music")` 落在 `resources/tiantian_music`：语音默认目录为 `resources/tiantian_music/音频`，自定义封面目录为 `resources/tiantian_music/声音管理自定义`，随统一资源归档恢复，不再借用群管目录。运行时解包脚本、下载／解码／试听／编码文件在 `cache/hchat_tiantian_music`，不参与归档。用户另外授权的外部 SAF 目录仅保存授权／路径设置，不扫描归档其中音频；备份配置不能赋予新设备系统目录授权，恢复后需重新授权。

`Hchat_message_menu_aggregate_config` 保存消息菜单合并开关和 8.0.80/3220 双列胶囊外观的 `panel_color`、`module_capsule_color`、`plugin_capsule_color`、`foreground_color`；颜色规范为 `#RRGGBB` 或 `#AARRGGBB`，空值表示跟随莫奈/日夜主题。四组颜色和开关一起自动归档并执行导出／导入往返验证，旧版本不读取这些外观键。莫奈 1970 运行期使用新库 `Hchat_monet_engine_config`，保存主题模式、取色方式、种子、调色板、颜色规格、开启状态、三种气泡及圆角选项；旧 `Hchat_monet_engine`、`Hchat_monet_module_generator` 在导出和所有版本导入时均排除，不作为新引擎回退。微信资源绑定与运行表在缓存目录，不随配置备份。

会话分析 AI 设置原先绕过统一存储，现切换到 HchatStorage，并在创建该配置库时一次性迁移旧 SharedPreferences 缺失键。导出也会检查这份旧库，不要求用户先打开 AI 设置页；已有 FastKV 值优先。迁移标记不参与备份。

## 格式与资源
新导出为 ZIP（application/zip），包含 config.json 和 resources/ 下的资源，清单版本为 2；旧 HchatConfigBackup 版本 1 JSON 可导入，旧版应用不支持新版 ZIP。

支持已有资源目录：background_beauty、side_panel、home_profile、custom_friend_avatars、custom_bottom_bar_icons、message_bubbles、FloatingShortcut/icons；天天动听受管理语音包和封面统一放入 resources/tiantian_music。以后新增资源统一通过 HchatStorage.resourceDirectory(context, feature) 保存在 resources/<feature>/ 中，即自动收录。临时 .tmp/.import/.part 文件不导出。

1970 负一屏沿用 `Hchat_home_side_panel` 用户配置库，布局随设置归档；图片资源位于 `side_panel/panel_1970/<小写规范UUID>`，无文件扩展名也作为普通受管理资源备份和恢复。天气、一言和请求状态只保存在负一屏实例内存，不写入用户配置或资源目录，不参与归档。归档专项覆盖布局字符串、无扩展名图片往返，以及缓存和 `.part` 的排除。

不会扫描任意外部目录、脚本源码、下载媒体、日志或崩溃记录。仅保存路径的外部文件不等于已备份。归档带原模块根路径，恢复时对直接以原根路径开头的字符串及字符串集合做新根路径替换；任意 JSON 字符串内部或第三方外部路径不自动改写。背景图片、头像和模块图标按受管理目录恢复。

备份会包含用户保存的 AI API Key 等设置，文件为明文 ZIP，分享前注意其中的个人配置。

## 恢复与失败处理
导入读取清单中的实际配置库，不要求预先注册目标功能。先验证全部类型、配置名、清单/资源集合、重复 ZIP 项、版本、大小和资源路径，再修改目标。拒绝路径穿越和符号链接，清单最多 32MB，总解压体积最多 512MB、归档最多 10000 项。导出先完整构建本地归档，再写到用户选择的文件。

导入覆盖清单中包含的配置库；清单未包含的本地库和资源不清除。所有受影响的配置保存内存快照，资源保存临时磁盘快照，发生可捕获的写入异常时回滚；回滚失败明确提示并记录 HLog.e，不报成功。暂存目录最终清理。此为进程内失败恢复，不是断电或强杀进程后的持久事务，也不对运行中功能并发修改设置提供跨进程隔离；导入后应重启微信。资源复制可在执行期间短暂被其它线程看到。

ConfigImportExportBridge 延续单次消费 Activity 结果的机制，使用单后台工作线程处理文件，忙碌时拒绝重复操作；成功提示分别显示配置库、键值及资源数，不以键值数为零判断失败。Activity 已销毁时不再操作其 UI。

## 验证
- scripts/tests/config_backup/archive.py：编译执行生产 HchatStorage 和归档实现，覆盖全新无名单配置、未打开的磁盘配置、运行库排除、旧 AI 配置迁移、六种值类型、资源恢复与根路径重定位、仅资源备份、旧 JSON、无效类型、运行库导入拒绝、commit 失败后的配置与资源回滚、路径穿越和链接拒绝。
- scripts/tests/config_backup/run.py：生产结果桥接 JVM 回归，五层 Activity 回调只执行一次，覆盖取消、错误 owner/code、重复回调、选择器回退、处理失败、重复启动和页面刷新失败；已适配后台处理和结果统计。
- scripts/test_chat_input_menu.py：执行生产输入栏设置页，验证天天动听启用后才显示空默认 Key、独立配置库保存、草稿取消／返回、重置后保存和无关键保留；同套入口回归执行 Session prepare/show、SAF 取消恢复和失效关闭，不代替归档引擎或 Android 文件授权的实机验收。
- Android SDK 36 + 实际 FastKV 3.0.1 AAR 定向编译：完整存储、归档、结果桥接和会话分析配置类通过；Xposed 和部分宿主依赖使用桩。测试 JSON 实现来源为 https://repo.maven.apache.org/maven2/org/json/json/20240303/json-20240303.jar ，测试通过 JSON_JAR 指定路径。
- 未运行 Gradle、未构建 APK、未操作微信；Android 文件提供器、FastKV native 实际读写及实机重启恢复仍待验收。
