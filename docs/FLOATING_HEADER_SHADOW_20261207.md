# 悬浮聊天标题栏无描边阴影与设置

## 适用范围和基线

- 固定基线：`f50de80168cf4e20c0e32b7697786c08496d9a68`。
- 只调整现有悬浮标题栏显示层、现有设置页和回归；原生返回/标题/更多点击目标、资源定位和版本选择保持原样。
- 微信8.0.78三段胶囊分别投影；已确认的其他版本沿用旧整栏呈现，但同样去白色描边、支持同一阴影强度。
- 其他输入栏、底栏、提示卡继续按 `FloatingChatCardVisuals.apply(..., borderless = false)` 默认行为工作；仅旧整栏标题显式选择 `borderless = true`。

## 设置入口和保存语义

既有入口：模块设置 → 实用 → 美化 → 悬浮标题栏。
沿用 `FloatingChatToggleMiuixPage`、`SettingsCard` 和 Miuix `Slider`，功能启用后在既有背景设置下追加：

| 项目 | 值 |
| --- | --- |
| 标签 | 阴影强度 50%（跟随当前整数值） |
| 说明 | 0 关闭阴影，100 最强；默认 50，松手后实时生效 |
| 范围 | 整数0–100；`steps = 99` |
| 初始值 | 50，读取默认值；首次进入页面无强制写入、无配置迁移覆盖 |
| 存储库 | `Hchat_global_config` |
| 键 | `floating_chat_header_shadow_strength` |
| 类型 | Int |
| 保存时机 | 拖动只更新页面内状态；松手由 `onValueChangeFinished` 保存 |
| 生效时机 | 既有 SharedPreferences listener 收到该键后切到主线程，重读归一化强度并刷新可见聊天布局 |

运行端和设置端都通过 `FloatingChatHeaderShadow.normalize` 归一化到0–100；负数、极大整数分别按0、100消费。
保留用户已有标题开关、背景颜色和透明度，阴影强度独立于背景透明度。
备份导入/清空库导致的null键变更也会触发现有运行端listener刷新；释放runtime时原listener注销、待处理配置回调清除。

## 绘制与稳定帧

`FloatingChatHeaderShadow` 只使用 Android硬件 `View.elevation` 和 `ViewOutlineProvider`，没有软件位图模糊、`Paint.setShadowLayer`、离屏大Bitmap或逐帧blur。
每个View只创建一次状态和圆角OutlineProvider；每次应用比较强度、半径、宽高与当前View属性，仅变化时写入。
稳定重复应用保持背景Drawable和outline provider身份，无新增shape/outline provider、无 `requestLayout`；尺寸变化时复用原provider并 `invalidateOutline`。

强度 `s` 的规则：

- `amount = clamp(s, 0, 100) / 100f`。
- `elevation = 8dp × amount`，默认50对应4dp，100对应8dp，0对应0dp。
- `outline.alpha = amount`，0时轮廓影子透明；该值与系统硬件阴影光照共同作用，并非像素亮度线性承诺。
- API28及以上把环境影、点影颜色设为黑色；更早API保留系统阴影颜色API边界，仍消费elevation和outline alpha。
- 三段各自沿用原背景圆角半径，split header本身的整栏elevation为0，避免出现整条矩形影。
- Capsule的颜色按一次应用计算，三个背景复用缓存的surface数组；原 `strokeStyle Pair` 与逐次 `listOf` 移除。
- 原生菜单重建期间已安装的胶囊仍保留，并消费新保存的阴影强度；不会跳回旧整栏。

## 裁剪所有权与恢复

正强度时仅为模块胶囊row/header及必要的真实direct parent打开 `clipChildren/clipToPadding` 外溢；外层原生 `ActionBarOverlayLayout` 不改这些裁剪flags，也不沿祖先链递归开启。
父层快照使用弱引用并以header View为owner；同一父层有多个header使用时，最后一个owner释放才恢复最初flags。
0强度首次使用不建立外溢快照、不写父层clip；正值切到0立即释放该owner的row/header/parent外溢，恢复它独占的原flags。
关闭、detach或销毁沿现有恢复流程还原原生elevation、outline provider、clipToOutline、API28阴影颜色、父层裁剪flags和原有背景/tint。
运行端继续沿用既有有界settle pass和生命周期，不新增onDraw监听或持续重绘任务。

## 配置备份

`HchatStorage.backupPreferenceNames` 自动发现 `Hchat_global_config` 用户库，`HchatConfigBackup` 枚举该库全部用户键并保留Int类型；新键没有加入runtime排除规则，因此无需修改生产白名单。
`scripts/tests/config_backup/archive.py` 追加独立context的生产备份测试：未配置默认50；0/50/100各自导出ZIP、读取清单 `type=int` 并导入后回读相同值；同时保留标题启用值。

## 回归与证据边界

远端验证命令：

```sh
python3 scripts/test_floating_header_shadow.py --kotlin-lib /tmp/pl-kotlin-libs
JSON_JAR=/tmp/backup-json.jar python3 scripts/tests/config_backup/archive.py
```

阴影脚本直接编译完整生产 `FloatingChatHeaderShadow.kt`、`FloatingChatCardVisuals.kt`、`FloatingChatOpacity.kt`，并提取 `ChatHeaderMount` 的原始配置listener及初始化字段编入状态桩，避免另写一份测试用强度逻辑。
覆盖API21/27/28/37、Int边界、0/50/100、变化后provider身份、尺寸变化、1000次稳定调用、原样式还原、0首次无外层clip写入、多owner裁剪归还、其他卡片保留描边、默认值、主线程排队刷新、无关键、null-key、close清理。
该脚本中的Miuix入口/接线assert仅为静态契约，JVM状态桩只证明属性/所有权行为；不等同Compose编译、GPU硬件实际阴影截图、设备帧耗时或实际触摸体验。
本轮子任务未在本机调用Gradle、Kotlin编译器或安装APK；由集成方在远端执行构建/行为回归并记录结果。

设备验收清单：

1. 浅/深主题、不同背景与透明度下确认返回/中段/更多三段无白边；阴影0、50、100的外观变化合理，按钮点击沿用原目标。
2. 功能开关关闭再开、退出聊天、切换单聊/群聊、窗口detach后回归原生样式；菜单重建期间强度修改即时生效且胶囊保持。
3. 长标题、群人数、横竖屏、分屏、字体缩放后圆角/阴影跟随边界。
4. 重挂RelativeLayout的direct parent与聊天/输入区共享，需检查键盘、加号面板、侧滑返回和切页时的溢出边界；strength0时原生父层裁剪保持原状。
5. 背景美化、群统计单独启用与悬浮标题组合时，旧整栏不复活，顶部列表避让/原点击与其它卡片视觉维持。
6. 低端/高刷新率设备对比滑动帧耗时、阴影开/关和进出聊天，记录实际Jank数据后才给出性能结论。
