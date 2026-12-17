# 去掉转发截图

## 功能与入口

Hchat → 实用 → 增强 → 其他增强功能 → **去掉转发截图**。
同一入口也出现在“新功能”中，搜索“截图”“转发截图”可找到；启用后纳入“已开启功能”。

- 默认关闭；单独使用 `Hchat_hide_screenshot_forward_config / enable`。
- 关闭时完整保留微信原生截图快捷入口路径。
- 开启时仅阻止微信截图后右下角“转发截图”浮层的展示。
- 开关由每次展示回调实时读取，切换后作用于下一次截图；不修改已打开的图片转发面板。
- 不 Hook 截图检测、系统截图保存、MediaStore、消息发送、普通图片转发、全局 View/Window 或聊天输入栏。
- 配置沿用 HchatStorage 自动备份；运行时定位缓存使用独立 runtimePreferences，不进入用户配置归档。

## 原生定位与资源归属

定位依据分别来自微信 **8.0.78 / versionCode 3180** 与 **8.0.80 / versionCode 3220** APK，而不是猜测混淆方法名。
已读本机 APK `hc-voice-native-fix/evidence/wechat8078.apk` 全 17 个 DEX：249,909 类、926,367 方法。

### 8.0.78 展示入口与清理

四个字符串必须同时精确存在于唯一方法：

```text
MicroMsg.ScreenShotShareService
com.tencent.mm/.ScreenShotShareTongue
com.tencent.mm/.ScreenShotShareMask
forward_screenshot_btn
```

该 APK 唯一命中为：

```text
com.tencent.mm.ui.feature.api.screenshot.y0.rj(
    android.app.Activity,
    com.tencent.mm.ui.screenshot.w,
    android.view.View.OnClickListener
): void
```

Smali 内原始 instrumentation 名称为 `showShareTongue`。
布局 `0x7f0e1981 / layout/etj / r/p/etj.xml` 文本直接引用 `0x7f104db0 / string/ofx`，其中文为“转发截图”。
窗口 gravity `0x800055 = BOTTOM | END`，对应用户截图中的右下角快捷入口。
全 APK 仅发现该方法的两处调用，均来自截图服务 `s0.invoke` 的 pending/nonpending 分支。
第二参数是接口，允许 null；运行时不按参数是否非空猜测处理。

调用 `y0.rj` 之前，宿主已创建截图会话、OverlayScope 并包装当前 Activity 的 Window.Callback。
因此只 `result = null` 会遗留原生状态；运行时先在同一 service 实例调用精确的 `y0.kj(Activity)` 清理。
它只在没有当前 BottomSheet 时清理 OverlayScope、恢复 Window.Callback/tag、移除截图 overlay、取消 listener/timer 并解绑 lifecycle；存在已打开的 BottomSheet 时保持面板原状。

清理入口通过两个精确字符串定位：

```text
MicroMsg.ScreenShotShareService
releaseActiveSessionIfNoBottomSheet, keep active BottomSheet
```

仅两方法都唯一且形状正确时才安装 **一个展示 Hook**，清理方法仅被调用而不被 Hook。
展示签名额外核对 owner 包、void、Activity、截图包内接口、OnClickListener、实例非 abstract/non-native；清理签名核对同一 declaringClass、void、单 Activity 参数。
没有类名硬编码回退、没有按中文文字遍历界面、没有全局控件隐藏回退。
宿主版本变化或结果缺失/歧义时保持原生行为。
缓存绑定微信 runtimeKey（版本、APK、热补丁、ClassLoader 身份）和独立 schema，展示与清理两个描述符同时验证。

### 8.0.80 screenshot_share provider

微信 8.0.80 将截图动作拆成 provider；实际转发动作由 `com.tencent.mm.ui.feature.api.screenshot.u0` 提供：

```text
u0.getId(): String       // "screenshot_share"
u0.a(zs5.w): List         // 返回 forward 动作
```

8.0.80 精确 profile 只定位 `u0.a(Lzs5/w;)Ljava/util/List;`，并验证实例/public/非 abstract/non-native、`getId():String` 形状和运行时 ID `screenshot_share`。
开关开启时，before hook 返回微信自身 `qa6.q0.d` 空列表单例；这个分支在原方法的 `beforeRequest()` 和动作/回调构造之前。
开关关闭、provider ID 不符、参数不符、版本不符或定位失败时走微信原生实现。

截图框架逐 provider 收集动作，并通过 `Lat5.i0.a(id, token, list)` 替换该 provider 的现有动作集；清空 `screenshot_share` 不会清除其它 provider 的动作。
框架汇总后只有全局动作列表为空时才调用 `d0.Gj` 清理通用会话、token 与 overlay，并跳过 `ScreenShotActionOverlay` 构造；其它 provider 仍可照常展示自己的动作。
通用截图 session 可能在 provider 汇总前已创建，空列表分支由原生逻辑立即执行清理，因此这里的保证是没有残留 overlay/session 状态，而不是“session 从未创建”。

80 版直接按全限定 owner、方法名和参数类型定位，不用 78 的展示字符串或 cleanup 描述符，也不 Hook `t0.d` 点击、曝光和事件回调。
`screenshot_share` provider 的单方法描述符使用新 schema 缓存；缓存命中仍重新校验完整签名和原生空列表对象。

### 截图存储与消息路径边界

`ContentObserver d5` 查询已插入媒体行并取得 `_data/date_added`，随后通过 `c5` 调用 `j7.E0(path,time,false)`；现代 `r7` 同样观察 MediaStore 图片 URI。
78 的 `y0.E0 → s0.invoke → rj` 位于该通知的展示下游；80 的 `u0.a` 只构造截图转发 action，不负责写入/删除截图文件。
78 `rj/kj/ij` 和 80 provider/collector 路径都未发现截图文件写入、删除、MediaStore pending 取消或普通图片消息转发调用。
本功能不修改其他截图监听器。

## 生命周期与异常

Feature 通过既有 DexInstallScheduler 拥有安装 ticket，并通过 FeatureResourceScope 拥有唯一 Hook 句柄。
安装去重，销毁关闭 ticket、卸载本功能句柄，迟到回调检查资源关闭状态；其它功能句柄保持。
关闭、偏好读取异常、宿主定位失败、调用参数异常、原生 78 cleanup 调用失败均保留原路径；80 版由空 provider 列表触发微信原生全局清理。
不修改共享 Hook 框架、公共微信 API、截图保存路径、资源 ID、签名、版本号或构建工作流。

## 验证方式与边界

```text
python scripts/test_screenshot_forward.py
python scripts/check_screenshot_forward_sdk.py --offline
python scripts/tests/config_backup/archive.py
```

- JVM 行为测试编译原样四个功能文件、真实 FeatureResourceScope 及真实 modern XC_MethodHook.java，Android/宿主/定位器/项目服务使用显式夹具。
- 覆盖 78 展示/cleanup 精确定位，80 `screenshot_share` provider 与原生空列表、其它 provider 动作保留、关闭/误 ID 透传、错误版本、缓存失效、清理失败放行、重复安装/销毁及其它句柄隔离。
- SDK 检查使用真实 Android SDK36、Kotlin2.4.0、DexKit、Compose/Miuix 依赖，四个功能文件全量原样编译，新页面及 SettingsCard/SwitchRow 原样提取编译。
- SDK 编译边界中的项目服务、外围 PageScaffold/BottomActionBar 是明确记录的 ABI stub，不等于整个项目 APK 构建。
- 配置备份测试执行真实 HchatStorage 和 HchatConfigBackup，验证开关 true/false ZIP 往返、旧备份保留本地值、其它库不变及运行时缓存排除。
- 原有文本隐藏艾特、原隐藏艾特、艾特全体、成员/表情与原生跳转条、标题栏相关回归另行执行。

初始实现阶段完成源码、宿主静态证据、JVM 回归和 SDK 定向编译验证；后续提交与正式构建以对应 Git 提交、Actions 和 Release 回执为准，未安装手机 APK、未在微信进程实测。
真机验收应检查：开关开/关各截图；相册中图片仍保存；普通图片长按转发可用；返回与触摸响应正常；连续截图无残留遮罩；其它增强功能正常。
原生定位实证覆盖上述 8.0.78 和 8.0.80 APK；其它微信版本不在 profile 内，完整保留微信原生行为。

本机原始证据与复核工具保存在独立目录 `hc-screenshot-investigation`，未把完整微信 APK/反编译结果加入项目。
