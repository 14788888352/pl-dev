# 消息长按菜单聚合

## 2026-12-23：8.0.80/3220 设置及资源回退

- 该版本的单开关页改为点击即同步保存，去掉容易遗漏的底部保存操作；失败时保留原 UI 状态并提示重试。原有 `PreferenceRuntimeOwner` 监听同一 preference/key，保存后沿现有所有权机制启停，下次长按按新值显示。其它宿主版本保留原来手动保存交互。
- 原有入口只聚合当前消息已有、可见且未被隐藏的 Hchat 操作或已注册脚本项；没有适用操作时不创建空入口，微信原生菜单项保持原样。
- 8.0.80/3220 优先加载原矢量资源。如果模块 Context/资源加载抛错或返回空值，改用相同 24dp 绿色拼图 PathShape，避免因资源缺失继续创建无图标入口。错误日志每进程至多一次，包含 `version=8.0.80/3220 stage=iconResource` 和原始异常。其它版本保持现有资源路线。
- 此处修复的是源码中明确存在的“切换后未保存”与“资源失败后 icon=null”路径；尚未取得用户设备日志来认定它们就是现场全部根因。生产图标绑定仍复用独立 icon-only 租约、8.0.80 wrapper item-id 回退与 WeImageView tint 清理。

## 验证

- `scripts/test_message_menu_icon.py`：矢量/生产接线检查与生产设置/图标工厂 JVM 回归，覆盖精确版本门、同步保存/失败、资源成功/抛错/空值及回退尺寸/颜色/限频。
- `scripts/test_message_menu_settings_ui.py`：执行完整生产设置页与设置对象，验证8080即时保存、失败/异常保持旧UI与提示、移除底部保存并保留顶部返回，以及其它版本显式保存交互；Compose/Android边界使用窄签名夹具。
- `scripts/test_quote_ai_menu.py`：执行生产聚合 API 的菜单合并、原对象分发、隐藏项、异常回滚、生命周期，并使用 Android 36 SDK 定向编译。
- `scripts/test_message_menu_native_container.py`：执行生产菜单绑定运行时，覆盖 icon-only、网格关闭、8.0.80 延迟 getView、wrapper 与滤镜清理。
- 合成/JVM 及 SDK 定向编译均不代替最终 R8 APK 与微信实际绘制验收。
