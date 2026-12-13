# 设置入口首帧响应与卡顿诊断

## 问题与已取得的证据

6.0.4 用户反馈：首页右上角加号内的 Hchat 入口、微信设置内的 Hchat 入口点击后卡死。两入口都经 `SettingsUI.show(context)` 进入同一 Activity decor 上的 `MiuixSettingsPage`，所以单独修改加号菜单关闭逻辑不能覆盖这两个入口。

基线源码及正式 6.0.4 APK 的 DEX 都确认：首次设置页组成会同步执行 `MainSettingsPage → practicalFeatureGroups → enabledFeatureProviders → UIRegistry.getEnabledProviders`，在主线程逐个执行所有功能的启用检查。恶意艾特反击的启用检查还会构造完整配置快照，读取正文、AI 配置和排除名单，而不是只读一个开关。实际依赖 FastKV 3.0.1 的同步读取及实例冷启动可能等待存储；全量读取还可能加载外置值，因此不应置于所有设置入口共同依赖的首帧路径。

已检查最终 APK 的设置页、Compose Owner、四种 ViewTree Owner 标签、Recomposer 及相关直接调用，未取得明确 R8 ABI/反射断链证据。原生未读条的新增位移只条件修改 translationY，未取得它形成无限布局反馈的证据。

**尚未取得报告设备的 ANR/主线程栈；上述为可确认的阻塞风险和调用链，不是对该设备实际卡死根因的最终证明。**

## 本次变更

- `UIRegistry` 通过短锁复制 Provider 与启用回调的同一注册代际快照，执行回调时完全释放注册表锁，避免配置读取阻塞功能重载。
- `SettingsEnabledLoader` 在 `Dispatchers.IO` 中以单个共享 Mutex 串行执行启用检查。排队可取消，每个同步回调前后检查取消；已经进入的同步存储读不强制中断，返回后丢弃已取消结果。
- 读取完成后复核注册代际，过滤期间已被移除或重新注册的旧对象；取消、退出及重载后的旧结果不能投递到新页面。
- 设置首页、全局搜索、已开启功能分组均用生命周期绑定的异步快照；主线程只组成列表和导航，不再同步枚举启用配置。返回分组也不再先同步刷新，目标页负责后台刷新。
- 尚无快照时展示“正在读取启用状态”/“正在读取已开启功能，可随时返回”，避免把未知状态误报为零项。普通功能分组与搜索元数据在读取期间仍可使用。
- 恶意艾特反击的启用检查仅读取主开关，完整配置读取继续只服务实际运行逻辑。
- 首页切回实用标签、配置导入后刷新快照；详情返回分组产生独立刷新令牌，即使快速返回仍保留在动画中的原页面，也重新读取开关。已开启分组加载期间使用独立占位布局，不把保存的列表滚动状态绑定到短加载列表，避免真实数据到来前被测量归零。
- 共用设置入口在触碰 Miuix 页面单例前启动一次性 1500ms 首轮绘制诊断。计时器独立于主 Looper，超时记录当前阶段和主线程快照到 `HLog.e`；OnDraw 标记 `first_draw_dispatch`，随后投递主线程消息，待当前绘制分发让出消息队列后取消；关闭或脱离窗口也取消，防止常驻监控与日志刷屏。此边界只说明主线程完成当前绘制分发，不证明 GPU 已呈现画面。
- Owner、协议读取和 Compose 初始化都纳入既有清理边界；脱离窗口清理 Composition、Owner、返回 Hook 和首帧监听器。detach 回调仅清理资源，不再次调用父布局的 `removeView`，避免外部移除或窗口销毁时重入父布局遍历。

## 验证

```sh
python scripts/test_settings_enabled_loader.py
python scripts/test_settings_open_trace.py
python scripts/test_enabled_features.py
python scripts/test_mention_retaliation_ui.py
python scripts/test_quote_ai_ui.py
python scripts/check_settings_entry_sdk.py --offline
```

启用加载器测试使用真实 Registry、加载器和 kotlinx.coroutines，66 项断言通过阻塞回调/latch 验证调用线程可继续执行、锁外重载、串行上限、取消、异常隔离及注册代际，并单独验证无协程依赖的旧同步接口编译。首轮绘制诊断有 27 项真实 JVM 断言，验证独立后台触发、一次性栈/阶段、取消及 4000 次开启关闭后的队列释放。聚合测试执行原文导航代码，1000 次即时返回产生独立刷新令牌且零启用回调，并用负变体验证异步 key、刷新令牌与加载期列表状态分离的静态契约。普通 UI、Looper 和存储用独立替身，不能代替 Android 上的真实设置页交互、滚动或 ViewGroup 生命周期测试。真实 SDK 36 / Kotlin 2.4.0 / Compose 编译器检查覆盖新增完整源码、完整设置页宿主对象与 Owner，以及原文提取的完整首页、搜索和功能分组函数体；外围业务组件使用原签名编译桩，具体范围及源码指纹以结果文件为准。正式构建仍编译全部源码并保留 R8 与资源压缩。

修复版本需要在原报告手机上分别点开两个入口，检查首帧、返回、重复开启、搜索和“已开启功能”分组。若仍出现卡死，提取 LSPosed 中 `[Hchat:SettingsOpen]` 的阶段/线程栈以及系统 ANR，才能进一步区分初始化锁等待、系统 Binder、渲染或其他模块交互；不能把离线验证当作真机恢复证明。
