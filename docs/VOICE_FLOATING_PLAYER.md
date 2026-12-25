# 语音悬浮播放器（微信 8.0.80 / 3220）

## 入口与操作

- 语音消息播放器原有「接管微信语音播放」行下面新增「语音悬浮窗」，默认关闭，右侧有带背景的矢量齿轮设置按钮。
- 设置沿用现有 `VoiceForwardMiuixDialog.show` 的微信 Activity 内嵌 Miuix 宿主，不启动模块 Activity，不新增系统悬浮窗权限。
- 设置顺序：顶部「悬浮窗播放」开关、2×2 样式预览单选、收起到悬浮窗按钮、底部原有「接管微信语音播放」开关。绿色边框表示已选款式，样式即时保存。
- 四款预览直接使用实际播放器的 `VoiceFloatingPlayerView` 绘制，不是单独截图：
  - **胶囊**：绿色播放键、半透明胶囊已播时间、短进度条、关闭键。
  - **标准**：白色/暗色圆角卡片，绿色播放圆钮，`0:45 / 3:05` 位于进度上方，右上角关闭。
  - **唱片**：图片圆盘、黑色外圈与浅色中心孔、环形进度，右上角关闭键、右侧金属唱臂、右下方已播时间；点击唱臂播放／暂停。播放时图片绕中心顺时针匀速旋转（12 秒一圈），暂停立即保持当前角度，继续播放接着转，不受进度跳转或倍速影响；唱臂平滑落到盘面／收回，连续切换从当前角度平滑反向。仅图片旋转，唱臂、进度、时间及关闭键不跟转。设置预览不旋转唱片；GIF 自身动画在预览及实际浮窗可见时播放，不受语音暂停影响。控件不可见后停止动画刷新，重新可见不补算隐藏期间的时间；静态图片在暂停收臂结束后不持续刷新。
  - **横条**：左右端时间、中间长进度、播放键与关闭键。
- 开启后收起面板，在微信当前页面右侧中部显示播放器。面板右上角改为收起符号；返回键和点遮罩也收起。设置页「返回」回完整面板，「收起到悬浮窗」才进入小窗。
- 点播放/暂停、点进度跳转；四种样式仅点击播放时间胶囊回完整面板，横条左右两个时间胶囊都可返回。空白、唱片及其它区域不触发返回，点小窗 × 停止并释放整个播放会话。
- 四款全部时间均使用半透明深色胶囊配白字，× 使用圆形半透明背景；长时间标签按可用宽度缩放，避免覆盖相邻控件。
- 唱片样式选中后显示「上传图片／更换图片」与「恢复默认」。系统选择静态图片或 GIF，后台限制输入 16MB：静态图解码最长边 512px；GIF 按实际文件头识别并保留全部原始帧字节，不依赖来源扩展名或 MIME。GIF 画布每边不超过 2048px、最多 256 帧，画布像素数乘帧数不超过 `16×1024×1024`；调用原生解码前检查完整块结构、帧范围和压缩码长，避免小文件无界展开。统一居中圆形裁切；失败、取消不改旧图及 revision，不长期保存来源 URI 权限。设置预览与实际浮窗读取同一图片。
- `scripts/test_voice_floating_artwork.py` 覆盖生产图片存储与系统结果处理、真实多帧 GIF 的字节保持及备份、损坏／超限／取消、原生解码前的帧数／累计像素／越界／截断拒绝、重复与跨 Activity 回调、销毁清理；`scripts/test_voice_floating_player.py` 覆盖唱臂落针／收臂／连续反向、图片旋转与精确暂停／连续恢复、独立 GIF 时钟及圆形裁切、绘制变换隔离、隐藏／窗口／detach／切样式停止刷新和恢复不补转、三种缩放热区与四款时间背景。真实 Android/Compose 编译检查包含全部浮窗生产源；统一备份回归另覆盖图片与 revision 往返。离线回归不代替实机视觉及系统选图验收。
- **先长按，再拖动**才能移动；移动超过触摸阈值但未达到长按时只取消点击，不触发播放或跳转。长按拖动抬手也不合成点击。

### 2026-12-25：时间胶囊限定返回区域

- `drawTime()` 记录本帧实际绘制的圆角胶囊边界；触摸按当前 View 的宽高逆变换到同一坐标系，包含胶囊内边距并排除透明圆角，不使用整块浮窗或固定文字范围。
- 按下和抬起均在同一个时间胶囊内才返回。唱片时间优先于背后的进度区域，横条两枚时间独立命中；空白、取消、跨边界和长按拖动均不返回。切样式清空旧时间热区，普通 View 点击不返回；无障碍保留独立「播放时间：返回完整面板」操作。
- 设置提示与无障碍说明同步更新。播放、关闭、进度、唱臂、图片旋转、同一播放会话及页面生命周期沿用原路径。
- `test_voice_floating_player.py` 在四样式 × 0.5/1/2 倍缩放下，将生产触摸分发与真实绘制指令中的圆角时间边界对照，覆盖载入、失败、零时长、长标签、两枚横条时间、唱片进度重叠、取消、跨边界、长按拖动及原控制；另验证普通整 View 点击不返回和独立无障碍返回操作。真实 Android/Compose SDK 定向编译继续覆盖完整生产浮窗与设置页，实机触摸和最终像素仍需设备验收。

## 单会话与页面生命周期

`VoiceFloatingPlaybackSession` 是消息级所有者，不持有 Activity/View。异步音频准备、唯一 `MediaPlayer`、当前音轨、播放意图、进度、倍速与唯一播放文件 lease 全部归它管理。完整面板和浮窗只观察同一份 Snapshot、调用同一组控制方法；显示预览、换款式、收起、返回聊天列表、重新打开同一条语音不会另建播放器。

- 通过精确 `versionName == 8.0.80 && versionCode == 3220` 才启用新的宿主/共享会话。其它版本继续原面板路径及生命周期。
- **默认关闭**：Activity 暂停就暂停播放，恢复不自动继续，关闭面板/Activity 销毁释放；尚未显示首帧时暂停也释放，设置页面后台后释放，避免无界面会话。
- **开启**：只拆除旧 Activity 的 View/Compose 层，解码、播放器和 retain 保持。同一个 `LauncherUI` 内聊天返回列表不依赖 `chatPage`；跨 Activity 在新 resumed Activity 的 decor 重挂，不申请 `SYSTEM_ALERT_WINDOW`。
- 跨 Activity、旋转与小窗口用扣除系统栏、刘海与控件大小后的可移动区间保存归一化位置；所有坐标夹紧。decor 尚未测量时小窗保持不可见，测量完成再定位。
- 新旧完整 Compose 层切换先关闭，再 `postOnAnimation` 创建；presentation token 与 session/owner 身份拦截后台、换语音或销毁后的旧帧。创建面板、设置或挂载 View 失败均清理会话。
- 切音轨先失效旧 generation，再释放旧 player/lease，封面轨默认选中；元数据、导出与转发操作跟随当前唯一选中音轨。播放结束释放 MediaPlayer 与播放 lease，保留准备结果供重播；末尾拖拽后再播放也从头开始。
- 切消息、关闭、账号退休及功能销毁释放会话。未完成解码被取消，晚到 prepared/completion/error 通过 generation + 实例检查隔离。缺文件等终态准备失败允许再次点击同一消息重新准备。

## 文件与账号归属

- 准备目录仍由现有 `VoicePanelPreparation` 管理：只有已关闭、后台准备已退出且全部 retain 都归零才删除，关闭 UI 不提前回收仍在播放/导出/转发的文件。
- 转发从当前音轨先取得 bridge lease，再关闭共享会话，下一帧交给原 forwarder；若 owner 在下一帧前销毁，lifecycle handoff 精确释放一次，旧帧不再发送。
- `VoicePanelForwarder` 新增默认 `{ true }` 的可选账号 guard，仅新 floating 路由显式传入；联系人加载、选择、确认与发送前沿用同一个 guard。既有转发调用和全部原有回归继续保留。
- 账号检查复用 `WeChatAccountApi.selfWxId()` 的已有缓存（不做每秒 DB 查询）。另外订阅已存在的 `databaseChanges`，只处理 `userinfo` 的 `FIELD_WXID=2` 成功写入/删除，同值和其它字段忽略，账号变化退休播放和待转发操作。首次点击时数据库观察 API 未就绪，则后续点击重试订阅，不重复注册页面或配置监听。
- 共享账号 API 通常与进程等寿，不能把一次账号事件后的 API 实例永久拉黑。退休后每次新点击调用 `refreshSelfWxId()`，只读取当前数据库 `userinfo id=2`；结果非空且与观察到的账号一致才恢复准入，不接受旧登录偏好、旧缓存或不匹配结果。退出后的空身份保持退出语义，同一账号重新写入后仍须数据库确认；首次点击前的同账号写入不误判为切号。旧转发回调继续由账号代次隔离。未就绪时给出重试提示，不静默吞掉用户点击。
- 没有新增微信内部类反射、全局 View/Activity Hook 或未经核验的宿主签名。

## 持久化与配置备份

全部新增值写入现有 `Hchat_voice_preview_config`，初始化只读取默认值，不覆盖旧配置。既有自动发现的 Hchat 配置备份会连同该库归档/恢复，无额外迁移库。

| 生产常量 | 类型 / 默认 | 含义 |
| --- | --- | --- |
| `KEY_FLOATING_ENABLE` | Boolean / `false` | 与原 takeover 开关独立 |
| `KEY_FLOATING_STYLE` | String / `standard` | `capsule` / `standard` / `record` / `bar` |
| `KEY_FLOATING_POSITION_X` | Float / `1f` | 可移动区间横向 fraction |
| `KEY_FLOATING_POSITION_Y` | Float / `.5f` | 可移动区间纵向 fraction |
| `KEY_FLOATING_ARTWORK` | String / 空 | 图片更新 revision，用于刷新预览与浮窗 |

唱片图片位于统一受管理资源目录 `Hchat/resources/voice_floating/record.png`，随配置备份导出／恢复。保留原路径以兼容旧备份：静态图保存为 PNG，GIF 在同一路径保留完整 GIF 字节，加载按文件头识别；导入原文件和暂存图片仅位于 cache，不归档。未配置或图片缺失时使用默认黑胶纹理。系统选图暂时覆盖设置页时保留原设置层，悬浮关闭时仍暂停语音且返回不自动播放；其它离开页面、销毁与关闭语义沿用原流程。

原 `voice_panel_takeover_enable` 和历史 `voice_preview_enable` 均不重命名，不强制打开，不拿悬浮开关替代接管开关。

## 已执行验证

以下为离线及定向编译验证记录；没有执行本地 Gradle，不将这些结果表述为微信真机验收。

1. `python -B scripts/test_voice_floating_player.py`：直接编译完整生产 `VoiceFloatingPlaybackSession`、`VoiceFloatingRuntime`、`VoiceFloatingPlayerView`、`VoiceFloatingGeometry` 与 `DatabaseChange`；Android/媒体/UI 外围是显式 JVM doubles，不复制播放状态机。覆盖默认 OFF、跨列表/Activity 同 player/lease、播放/进度、长按与误触、位置/小窗口/首测量、四款真实绘制、双轨、延迟准备/销毁/重试、账号变化、面板/设置/挂载故障与 listener 清理；另外逐字提取生产 `forwardShared()` 验证 owner 下一帧前销毁释放。
2. `python -B scripts/test_voice_panel_runtime.py`：原 8.0.78 入口、发送者、准备与 modern bridge 全部通过；只增加明确的新功能边界 stub，不改变旧路由断言。
3. `python -B scripts/test_voice_panel_forward.py`：原完整联系人/确认/发送/取消/retain 回归通过，新增账号 guard 在加载前、选择期、确认后、原生发送准备期失效时零跨账号发送与精确释放。
4. `python -B scripts/check_voice_panel_ui_sdk.py --offline --toolchain <缓存工具链>`：完整七份目标源码与原设置页、生产 `HchatSwitchColors`、真实 Android SDK36 / Compose / Miuix / Compose compiler 编译通过；Java listener/Subscription SAM 签名同实际源文件核验，未以 Kotlin lambda stub 代替 Java 入口。
5. 原 `test_voice_panel_player.py`、`test_voice_panel_lifecycle.py`、`test_voice_panel_contracts.py` 通过，保留旧默认 OFF player/effect 逐字提取检查。共享布局的 geometry 锚点由集成方随 `PanelContent` 抽取做窄调整；集成方另验证 geometry / warning / encrypted 原回归通过。
6. 集成方的配置备份往返验证包含四样式、独立开关、Float 位置和旧备份缺省 OFF。
7. 本轮在 Linux/JVM 环境重新通过 `test_voice_panel_8080.py`、`test_voice_panel_runtime.py`、`test_voice_panel_forward.py`、`test_voice_panel_lifecycle.py`、`test_voice_panel_contracts.py`、`test_voice_panel_player.py`；完整浮窗测试新增同 API 的账号确认恢复、空值／旧值／不匹配拒绝、退出后重登同账号、初次同值写入和延迟数据库订阅。
8. `test_wechat_account_refresh.py` 编译执行完整生产 Java API，确认正常缓存读取不额外查库、显式刷新更新缓存，空库／异常／无数据库不回退登录偏好。该检查加入正式流水线语音分组，原有回归命令全部保留。
9. GIF 导入与浮窗新增测试、Android SDK36／Compose／Miuix 完整目标源码编译均通过；GIF 文件内容由 ImageIO 生成，Android `Movie` 与界面是显式测试替身，仍需在实际设备检查原生解码和最终播放效果。

### 待验边界

- 当前没有 adb 设备，Android 真机的声焦点、系统来电、不同微信页面 decor/insets、TalkBack 与四款最终像素排版尚待设备验收；JVM 测试不是实机结果。
- 早期 Windows 环境曾因临时 class 文件写入权限中止 `test_voice_panel_8080.py`；本轮 Linux 环境已通过原套件，不再将该历史环境失败记作未完成的 ABI 检查。
- 本功能是微信应用内悬浮，不在其它 App 或系统桌面显示窗口，也不提供前台服务/锁屏媒体通知。
