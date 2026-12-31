# 头像动效设置：弹窗焦点与交互回归

## 问题与确认范围

用户在微信 8.0.80/3220 的负一屏齿轮页反馈：点击“动效样式”后界面卡住。
本次确认了一个可以解释该表现、并能在有界执行模型中复现的焦点与重组暂停闭环；没有用户设备的 ANR 线程栈，不能把静态调用链或模型结果写成设备上的线程死锁实证。

当前固定版本的 Material3 `DropdownMenu` 默认使用可聚焦的 `MenuDefaults.DefaultMenuProperties`。
实际依赖字节码中，该默认值构造 `PopupProperties` 时首个布尔参数为 `true`，默认掩码为 30，即没有把首参默认成 `false`。
它不同于直接调用 `PopupProperties()` 时的原始默认值。

注入侧栏已有的生产规则如下：

```text
Launcher.onWindowFocusChanged(false)
  → HomeSidePanelRuntime.Session.pauseEffect()
  → drawer.setActive(false)
  → HomeSidePanelHost.setActive(false)
  → OriginalHomeSidePanelSession.setActive(false)
  → EmbeddedComposeOwner.setActive(false)
  → Lifecycle.State.CREATED
```

嵌入的 Compose runtime 使用该生命周期驱动窗口重组器。
可聚焦的菜单窗口接管焦点时，会暂停其自己的宿主重组；后续关闭或选择回调虽然修改了 `expanded`，实际移除弹窗仍需重组推进，从而形成“弹窗夺焦点 → 宿主暂停 → 弹窗更新停滞”的闭环。

## 最小修复

仅在头像动效样式菜单显式传入：

```kotlin
properties = PopupProperties(focusable = false)
```

这五个选项只需触摸选择，没有文本输入框。
保留原按钮、选项列表、样式、配置键、数值边界、备份来源和旧配置互操作。
没有修改全局窗口焦点规则、真实后台暂停、owner 生命周期、动效停帧或其它弹窗。

选择模式时先关闭菜单，再触发真实配置持久化：

```kotlin
onClick = {
    expanded = false
    HomeAvatarPreferences.setMode(context, mode)
}
```

原配置使用同步通知，先关闭可以避免在配置监听和宿主刷新开始时仍保留展开状态。
三个滑块继续只更新拖动中的本地状态，在 `onValueChangeFinished` 才持久化，没有改成拖动时频繁写盘。

非聚焦菜单不拥有自己的原生 Back 输入窗口。
Back 继续经过已有侧栏设置路由返回主页，路由移除设置组合时清理菜单和两个配置监听；本次没有新增 Back 分发器或改写现有导航。

## 新增可执行回归

默认命令读取当前 checkout，不依赖旧 revision、旧快照或本机历史 ref：

```sh
python3 -B scripts/test_home_avatar_settings_interaction.py --mutants
```

需要保留证据时指定新的输出目录：

```sh
python3 -B scripts/test_home_avatar_settings_interaction.py --mutants \
  --work-dir /tmp/avatar-settings-interaction
```

旧单文件红对照只有显式传入时才执行，不查询 Git：

```sh
python3 -B scripts/test_home_avatar_settings_interaction.py --mutants \
  --baseline-ui /path/to/before-HomeSidePanelAvatarUi.kt \
  --work-dir /tmp/avatar-settings-before-after
```

### 实际编译和运行的部分

- 从当前生产源完整提取 `HomeSidePanelAvatarSettings`，包括 `remember`、`DisposableEffect`、菜单、五个选项和三个滑块的真实回调体；不是只调用 `setMode` 冒充菜单点击。
- 编译完整生产 `HomeAvatarPreferences`、`HomeSidePanelSettings`、`AvatarEffectOptions`、`HchatStorage` 和分组互斥逻辑。
- 从生产文件逐字提取窗口焦点回调、pause/resume、drawer/host/session/owner 的 `setActive` 和设置 Back 路由声明，编译后执行同一调用链。
- 配置底层是明确的 FastKV JVM 端口，保留同步变更通知；真实 HchatStorage 的库名校验和对象复用仍参与执行。
- 捕获实际菜单按钮与选项回调，驱动展开、外部关闭、十五次五模式选择、九十次滑块拖动、完成写入、配置外部变更、Back 路由清理、重复开关和关闭后重开。
- 独立使用真实 Android SDK37、K2/Compose 编译器和项目固定 Compose 依赖编译完整设置主体，验证真实 `DropdownMenu` / `PopupProperties` 签名。

### 已执行结果

当前正向执行 **115 条业务断言**，五模式各选择三轮、九十次滑块变更、十二轮菜单开关通过。
显式旧源对照以业务断言退出 **42**；其焦点移交记录为 owner `CREATED`、宿主焦点 `false`、弹窗仍可见，关闭请求未获得重组帧。
六个真实编译故障负控均被对应业务断言拒绝：

| 故障负控 | 对应业务断言 |
| --- | --- |
| 把弹窗改回 `focusable=true` | 焦点移交后菜单无法继续推进 |
| 丢失外部关闭回调 | 弹窗关闭无法推进 |
| 先写配置再关闭菜单 | 同步配置通知先后顺序错误 |
| 全部选项写成同一个模式 ID | 所选模式与真实持久化值不同 |
| 滑块每次拖动即写配置 | 拖动中出现持久化写入 |
| 缺少配置监听注销 | 设置卸载后残留监听 |

修前红和负控红都必须是已编译并运行后的专属 `INTERACTION_ASSERT42`，编译错误、超时或脚本异常不计为成功拒绝。

## 明确边界

UI 控件、remember/DisposableEffect、窗口焦点移交和帧调度是显式 JVM 端口；115 条不是设备上的 Compose 像素或原生输入事件数。
焦点负控确实经过提取的生产暂停链并产生 `CREATED` 后停止更新，但没有宣称执行了 Android 原生 PopupWindow 焦点输入或微信真机点击。
真实 SDK/Compose 编译验证 API 和生成代码可编译性，不等于 ART、真机余额或原生 Back 输入验收。
安装本次正式更新后仍需在设备上打开样式、选择、点空白处关闭、按返回键再重开，复验焦点与观感。
