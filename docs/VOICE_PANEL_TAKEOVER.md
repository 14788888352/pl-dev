# 语音面板接管

## 2026-12-09 再次实机反馈的根因

前两版依次依赖背景节点监听器、全局 `View.performClick/callOnClick` 加 `clicked === holder.clickArea`，用户两次反馈开启接管仍原生播放。本轮取得并反汇编真实官方微信 **8.0.78/3180**，不再从项目气泡绘制逻辑外推点击行为。

样本：[官方地址](https://dldir1v6.qq.com/weixin/android/weixin8078android3180_0x28004e32_arm64.apk)，280614450 字节，SHA-256 `41f7dc1f720767fa78fa20dd13ea034b817bbf6ebd23dfd1324c647499c9c1ba`。入口清单及 DEX 哈希见 [逆向依据](VOICE_PANEL_NATIVE_8078_EVIDENCE.json)。

实际语音节点为 `mq.d:TextView#brp(0x7f0a10d1)`，标签 `ap extends ps`，监听器 `s0 extends h6`。`h0.clickArea` 查找 `bkg(0x7f0a0f6d)`，接收／发送语音布局没有这个节点；回退 `getMainContainerView()` 只返回 `mq.o:FrameLayout#brq(0x7f0a10d2)`，是实际点击节点的父容器。因此上版的身份相等硬门槛必然排除实际点击。

真实主链：

```text
mq.e -> mq.d.setTag(ap) / setOnClickListener(s0)
h6.onClick -> s0.a(View,chat,e9) -> bq/iq.T
-> bq/iq.g0(View,chat,e9,ps,quote)
-> nq.h -> nq.g -> x0.i -> 原生播放队列
```

另外三个已经核验的分支：

- `bq/iq.g0` 先检查下载状态，未下载消息在进入 `nq.h/g` 前分流，接管必须在该检查之前。
- `nq.q` 在 `nq.g(false)` 后仍跳到 `cond_83` 并继续调用 `x0.i`，单独把门控结果设成 false 仍会原生播放。
- `nq.b(View,mq,chat,e9)` 的继续播放／倍速操作直接调用 `x0.f/t/seek`，完全绕过 `nq.g`。

## 新入口与安装时序

删除全局 View Hook、holder 点击区域解析、背景 ID 和私有监听器依赖。使用同一已核验版本的五个具体可执行静态方法：

| 入口 | Context / 消息参数下标 | 消费结果 |
| --- | --- | --- |
| `bq.g0(View,gk5.d,e9,ps,MsgQuoteItem):boolean` | 1 / 2 | `true` |
| `iq.g0(View,gk5.d,e9,ps,MsgQuoteItem):boolean` | 1 / 2 | `true` |
| `nq.b(View,mq,gk5.d,e9):void` | 2 / 3 | `null`，跳过原方法 |
| `nq.e(int,gk5.d,e9):void` | 1 / 2 | `null`，跳过原方法 |
| `nq.q(int,gk5.d,e9):void` | 1 / 2 | `null`，跳过原方法 |

本轮仅核验上述微信 8.0.78/3180 样本，运行时检查 versionName 和版本号（API28 起读 longVersionCode，API27 读 versionCode），其他版本记录明确诊断，不猜测复用混淆描述符。五个播放入口与下述两个菜单入口均在共享调度队列之前同步安装；类延迟加载或部分 Hook 失败再由既有调度器补装。语音面板退出共享菜单 Dex 定位，不改变其他功能对 `SingleMessageMenuLocator` 的使用。菜单和播放入口均无需 DexKit、无需定位缓存。安装日志分别输出具体描述符，避免把“功能排队”当作“入口已安装”。

每次调用实时读取接管开关，直接使用宿主传入的当前 `e9` 消息；`getMsgId/getType` 均在实际 DEX 中确认保留。Activity 从同次调用的 `gk5.d.g()` 获取，避免当前 Activity API 尚未跟踪导致放行。仅处理有效语音和当前宿主 Activity，释放时卸载所有持有 Hook。普通点播、继续播放及后台播放入口均在下载、队列和播放器副作用之前消费，同一次调用只打开一次面板。

已经在开启开关前启动的原生自动连播队列并非这五个主动业务入口；本轮没有全局屏蔽底层 SceneVoicePlayer，也不修改其它功能持有的播放器实例。

## 开关与面板保持约定

设置位于 **实用 → 增强 → 语音面板接管**，唯一权威项为 `Hchat_voice_preview_config/voice_panel_takeover_enable`，默认 `false`。历史 `voice_preview_enable` 随显式操作兼容写入，不作为第二道门槛。

首次启用只来自设置或带图标的长按“语音接管”；关闭状态显示此快捷按钮，点击持久开启同一设置项并打开当前语音面板，开启后隐藏快捷按钮。面板与设置监听同一偏好，面板 `true → false` 时只保存关闭状态并同步设置，**保留当前面板与播放/暂停/进度/导出/转发能力**；用户主动通过头部 X、返回或遮罩退出后，下次语音点击恢复原生，长按重新出现“语音接管”。当前面板的开关可双向切换，关闭后仍可直接重新开启，所有路径写入同一权威偏好并回读实际值，不再通过 `enabled = takeover` 或仅接受 false 的回调锁死控件。缺文件也打开面板错误状态，不转回原生播放／下载。

保留浅蓝圆角与深色播放器、真实／声明时长、十分秒显示、文件格式／大小／采样率／码率、发送者昵称与消息时间、进度拖动和倍速。播放/暂停键保留 46dp 圆形蓝色半透明背景，内部以 24dp Canvas 绘制三角形/双竖条，播放三角形质心和暂停双条对称中心均与背景中心重合，避免系统/自定义字体字形偏移。进度条恢复在当前播放时间与总时长中间，整体顺序为“圆形播放按钮 → 当前时间 → 进度条 → 总时长”，始终同行。两侧时间采用等宽数字，按总时长预先测量并固定预留宽度；轨道只使用容器扣除固定时间槽及间距后的剩余宽度。播放时间跨分钟或数字位数变化时，仅文字和进度填充更新，轨道起点、长度及纵坐标保持稳定。极窄屏或超大字体下为时间/轨道区域保留最小宽度并支持横向滚动，保持同行与最小可拖动长度。底部三个胶囊按钮为“下载 WAV”“下载 MP3”“转发”，窄屏纵排。主动退出仍保留头部 X、系统返回和遮罩点击。已移除保存到面板及列表实现，历史用户数据继续保留。

解码、导出、关闭资源租约和后台晚 prepared 静音门控保持原实现；导出暂存文件在面板关闭后交系统创建文档选择器，配置旋转迁移 owner，取消／失败／最终销毁清理。

## 2026-12-10 长按菜单实机反馈修复

已用相同官方 APK 核验 `o0.a(kj5.i4,View,ContextMenuInfo):void` 与 `r0.onMMMenuItemSelected(MenuItem,int):void` 两个具体实例方法。整个创建回调返回后再注入，避开微信的删项/重排；选择回调前读取模块绑定，但保留原生方法完成选择及窗口清理，下一帧再打开面板。

消息使用宿主本身的 `ps.c():e9`，不再递归扫描 `ps.a → am5.d.d → hn5.a` 对象图；旧扫描会先进入聊天对象图，存在触发48对象/深度上限的缺口。Activity 在创建时从同次业务对象 `o0.a:gk5.d.g()` 获取并弱绑定到菜单项，点击不再依赖全局 Activity 跟踪是否已经就绪。`ContextMenuInfo` 在正常聊天为 null，入口不读取它；创建菜单 `i4.c(groupId,itemId,order,title,icon)` 直接返回新增 MenuItem，绑定此返回对象。

接管关闭时加入“语音接管”，开启时移除；消息类型/ID、安装重试、重复选择、销毁均有回归。旧通用递归解析与本功能共享 Dex 定位分支已删除，原五个播放 Hook 的描述符、消费行为保持不变。加入限频菜单状态日志以区分入口安装、无消息/Activity 与菜单注入结果。静态 APK 与 JVM 证据覆盖这些结构和时序，现场缺项的唯一触发因素仍待新包手机日志确认。

## 面板直接转发（2026-12-10）

“转发”仅在音频准备完成、当前空闲且有回调时启用。点击后暂停并主动退出面板，下一帧宿主 Activity 仍存活才进入 Hchat 联系人选择器，避免窗口叠加。使用当前音频的 **原始 `sourcePath` 与真实 `realDurationMillis`**，不把临时 WAV/PCM 播放缓存或下载导出文件作为语音来源。

独立 `VoicePanelForwarder` 复用 `SelectedMessageContactRepository` 的好友/群聊数据和 `VoiceForwardMiuixDialog.showContacts`，搜索、标签和分组沿用 Hchat；过滤公众号。联系人查询和发送在后台串行执行，使用 `WeChatApis.media().voices().send(targetId, originalPath, durationMillis)` 发送可播放的语音消息，而非作为文件发送。接管开关和旧语音转发功能开关均不额外限制此显式操作。

只有点击联系人选择器的“发送”才启动发送；取消零发送。兼容选择器 `onConfirmRequest → close/onDismiss → 下一帧 onConfirm` 的真实时序；收件人按加载清单校验、去空和去重，多目标间隔采用共享 `ForwardSendPolicy.MIN_SEND_INTERVAL_MS`。每个转发器仅有一个活动操作，重复点击、迟到确认、切换来源均不串发。失败提示文件/时长/API/联系人具体阶段，不删除原始语音。Activity 或模块销毁时取消尚未开始的操作及剩余收件人，并释放会话、对话框和生命周期监听；已进入单次发送调用的消息按既有 API 完成。

## 验证

- `check_voice_panel_native_apk.py --apk <样本>`：独立 Python DEX 解析器核验 APK 及三个 DEX 的 SHA-256、五个播放静态入口、两个菜单实例回调、菜单 API、Activity 和消息 getter，并交叉检查生产入口清单。
- `test_voice_panel_runtime.py`：编译生产 runtime／音频检查器／真实消息模型、真实 KavaReflector 与 KavaRef、真实 modern XC_MethodHook／ModernXposedRuntime；fake chain 计数 proceed，验证五个播放入口结果类型、真实实例菜单 ABI、null ContextMenuInfo、复杂聊天图中 ps.c 直出消息、全局 Activity 为空仍使用业务绑定、原生清理先于下一帧显示、调度队列未执行时七入口同步安装、当前面板三轮 ON→OFF→ON、单次面板、消息参数、缺文件、打开失败、生命周期释放、昵称及租约。按原生 mq.d/ps 结构复现旧身份门槛失败，并保留 `q(g=false)` 仍播的反例。
- `test_voice_panel_contracts.py`：双向状态同步、精确五播放入口、同步菜单安装、固定时间槽的同行进度条、版本边界及十二个反向变体。
- `test_voice_panel_geometry.py`：执行原文提取的几何绘制，验证三角形质心/双条对称和轨道固定端点；检查当前时间—轨道—总时长的同行顺序、固定时间槽与窄屏最小宽度，验证跨分钟/位数变化时轨道起点和长度固定，并拒绝负变体。绘制记录器是 JVM 夹具，字体测量 API 由真实 SDK 编译覆盖。
- `test_voice_panel_forward.py`：编译完整转发器、共享联系人仓库及真实联系人模型，覆盖原始路径/真实时长/精确目标、取消零发送、确认关闭再回调、重复操作隔离、后台间隔、文件/API/联系人失败与销毁清理；不发送真实消息。
- `test_voice_panel_lifecycle.py`：执行原文提取的播放/偏好/转发代码块，覆盖关闭接管后当前播放/暂停/重播、主动退出、晚 prepared、下一帧转发、销毁与异常；原导出回归保留。
- `check_voice_panel_ui_sdk.py`：真实 Android／Compose／Miuix 定向类型检查及新增可选 `onForward` 回调的旧/新调用探针。
- 正式工作流执行上述运行时／契约／入口清单与已有未读提示、配置备份回归后才编译 APK。

真实 APK 静态链路与 JVM 运行边界均提供证据；本机无连接手机，尚未取得新实现的手机点击日志。此次不在本地执行 Gradle、构建、下载或安装 Hchat APK，正式包由远端工作流生成。
