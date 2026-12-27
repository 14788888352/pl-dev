# 界面高频路径性能整理（2026-12-27）

## 范围与保持项

本轮以正式主线 `4a3b8ff3460dd2963a286b5266d72646929867a8` 为基线，检查设置/名单、共享头像、首页与侧栏、音乐与语音绘制、动态角标和原生背景采集的高频路径。只修改已有入口里的重复计算、解码、布局和绘制分配，不新增功能开关，不迁移用户配置，不更换宿主定位或消息/媒体发送链路。

旧 ListView 与现代 ConversationRecyclerView 的挂载/移除、版本门控、脚本接口、来源顺序、账号校验、页面返回/滚动状态、动画可见性和销毁清理继续保留。没有删除反射可能使用的入口，未改混淆/keep 规则；正式包仍按现有工作流保留签名、R8、资源压缩与 ARM 双 ABI。

## 实施内容

| 路径 | 原重复工作 | 本轮处理及失效条件 |
| --- | --- | --- |
| 收藏选择器 | 每次勾选或预览重做完整搜索、初选置顶、可见 ID 集合 | 记忆化依赖候选列表、筛选、规范化查询及初选；当前勾选仍只改变选中状态，全选仍只作用于当前可见结果；收藏按唯一 localId 提供稳定 lazy key |
| 群/成员选择器 | 每次重组重新搜索/分区，每个群扫描全部已存成员条目 | 初选群 ID 预索引，依赖列表、群路由、查询、初选重算；按 ID 与出现序号生成稳定行 key，保留异常重复成员行而非强行去重 |
| 联系人搜索与功能分组 | 每次输入对同一字段重复 lowercase，排序中重复线性 indexOf | 每个不可变联系人懒建分字段 Locale.US 索引，避免跨字段误命中；功能 ID 使用首索引表，保留原顺序及重复规则 |
| 共享小头像 | 多个可见行并发重复 IO，本地/远程按原尺寸解码 | 32 条固定 Mutex 条带合并同 cache key 的加载，最多两个共享加载 IO；先读 bounds 后按最长边 512px 采样；本地直接 decodeFile，不全量读取编码体；远程单次 HTTP，不新增输入尺寸拒绝 |
| 头像状态 | 行取消后可能继续解码、迟到写入；URL 变化未必重启 Effect | 使用原 UI scope、runInterruptible 与 active 检查；成功才进入原 8MiB/64 项结果缓存；联系人头像 Effect 同时关注 ID/主备 URL；来源解析仍在 Dispatchers.IO 内 |
| 作者头像墙/皇冠 | 每张每帧新建裁剪 Rect；皇冠每帧新建颜色数组、渐变及矩阵 | 每个 View 复用几何对象，原点 SweepGradient 配合旋转/平移矩阵；中心裁剪、颜色、相位与动画生命周期不变 |
| 首页表头 | 每次相同尺寸仍赋 layoutParams，旧列表还每次新建参数 | 宽高与参数类型匹配时跳过；真正改变时继续请求布局，保留 RecyclerView 原参数对象 |
| 侧栏资料/标题 | 每次全局布局重复 getIdentifier；持有同账号有效头像时仍主线程查联系人并重绑相同 Bitmap | 复用已有 Session 资源 ID 缓存但每次查真实 View 树；持有头像先短路，首次联系人查询放到原 profileLoader；比较 ImageView 的真实 drawable，外部清空/替换后可恢复 |
| 首页音乐 Canvas | 33ms 动画中反复 ellipsize/measure、格式化时间和写入相同图标颜色 | 每 View 最多 32 条文字缓存，key 含原文、字号、宽度、字体；时间另用固定四槽数组按非负整秒与 FORMAT Locale 缓存；配置/方向变化和 detach 清理；只在颜色改变时写图标颜色，原播放节奏不变 |
| 语音悬浮窗 | 逐帧格式化时间，重复相同 style/state 仍请求布局/重绘/无障碍更新；duration 经 tracks 建临时列表 | 秒级时间标签缓存；相同 style/state 直接返回；亚秒进度仍正常重绘，播放/秒/样式变化刷新描述；audio 直接按原索引读取，公共 tracks 属性保留 |
| 动态角标默认圆点 | 每动画帧新建 RectF 与 LinearGradient | 持有 RectF，按起止颜色及全部四端点重建渐变；bounds、density、stroke 改变仍失效；pulse/alpha/描边及其它样式保持 |
| 聊天输入气泡 | 每次全局布局/preDraw 新建三个 Rect、两个坐标数组 | 每 Session 复用五个缓冲；每帧仍读取当前可见范围、frame、root/anchor 坐标和系统/IME insets，并完整重设 safe；保留纯几何 Bounds/place 和原文字测量 |

收藏快照来自 API 的 `LinkedHashMap<Long, ...>.values.toList()`；群列表按 ID 去重，而宿主成员列表可能包含重复 ID，因此成员行 key 不以唯一 ID 假设崩溃。联系人 label/aliases 的生产创建点使用独立列表/`distinct()` 快照，未发现创建后原地修改索引字段的调用方。

## 可复核工作量对照

以下是执行生产 Kotlin 或逐字提取的生产方法、对 Android/Compose 协作者插入确定性计数桩得到的结果，**单位是调用/对象计数，不是设备帧耗时**。

| 对照样本 | 旧路径 | 优化后 |
| --- | ---: | ---: |
| 语音控件 300 次相同样式/状态：布局写入 | 300 | 0 |
| 同样 300 次：重绘请求 | 600 | 0 |
| 同样 300 次：无障碍描述写入 | 300 | 0 |
| 240 次相同时间绘制：产生新时间标签对象的帧 | 240 | 0 |
| 同一秒内 9 次进度更新：无障碍描述写入 | 9 | 0，9 次进度仍保留 |
| 首页表头 100 次同尺寸请求：layoutParams 写入 | 100 | 1 |
| 标题宿主 100 次查找：getIdentifier | 300 | 3 |
| 已持有头像 100 次轮询：getContact / 同 Bitmap 重绑 | 100 / 100 | 0 / 0 |
| 音乐相同文字 1000 次绘制：ellipsis / measure | 1000 / 1000 | 1 / 1 |
| 音乐两个时间反复访问 2000 次：格式化字符串对象 | 2000 | 2 |
| 默认圆点 600 帧：绘制期间 RectF / LinearGradient 新建 | 600 / 600 | 0 / 1 |
| 输入气泡 5000 次稳定 preDraw：Rect 新建 | 15000 | 0 |
| 输入气泡 align()：每次定位的 IntArray 分配指令 | 2 | 0，始终复用两组 Session 数组 |

语音的旧版对照直接读取上述正式基线的完整生产 View/Session，与当前完整生产文件在同一 JVM 计数环境执行。其它模块保留旧算法负对照，检测缓存失效/重复扫描回退，而不是只断言源码包含某个字符串。

## 回归入口

```sh
python3 scripts/test_settings_ui_performance.py
python3 scripts/test_ui_image_performance.py
python3 scripts/test_home_ui_performance.py
python3 scripts/test_badge_ui_performance.py
python3 scripts/test_chat_input_bubble_performance.py
python3 scripts/test_voice_floating_player.py
python3 scripts/check_voice_panel_ui_sdk.py --offline
python3 scripts/test_ci_regression_parallel.py
```

- 设置回归执行生产 ContactOption/search、ID 排序、初选分区、收藏类型及页面中的 remember/可见性表达式，覆盖 Unicode、重复 ID、候选/查询/路由/初选变化和错误实现负对照。remember 是明确的键槽测试夹具，不冒充 Compose runtime 测量。
- 图像回归覆盖采样边界、本地/HTTP、主备来源、缓存命中、同源并发、最多两个 IO、取消/迟到结果与原内存缓存；作者 View 的几何和 Shader 复用另有生产片段对照。附加 `--sdk` 模式可用已有真实 Android/Compose 依赖做定向编译。
- 首页回归覆盖旧列表/Recycler 参数类型、宿主标题迟到/替换、后台联系人查询、真实 drawable 清空/替换、账号/来源/recycled/迟到回调、文字缓存容量与全部失效条件，并编译完整音乐 Canvas/背景/手势文件到真实 Android API 36。时间逐值对照原格式，覆盖负值、Int.MAX_VALUE、秒/分钟边界、回跳、四槽淘汰及英语/中文/阿拉伯/波斯/孟加拉数字；FORMAT 独立于 DISPLAY Locale。
- 角标回归覆盖 600 帧分配计数、颜色/四端点/density/stroke 失效、1086 帧旧新绘制参数对照和七种错误缓存负对照。
- 气泡回归编译完整生产 BubbleSession 与 geometry，覆盖 5000 次稳定绘制、1200 组位置/尺寸/文本变化、API 29/30/32/33/36、55 组失效/等待与读取异常门控；新旧定位、padding、pivot、tail、测量和清理行为一致，四种错误实现负对照均拒绝。既有 11122 组随机几何、360 组 Drawable、生命周期和完整 SDK 编译继续通过。
- 原语音全链路回归保留四样式、暂停/恢复/seek、拖动与位置恢复、切页共享会话、账号变化、GIF、自定义图片、播放文件租约与关闭清理；新增相同值和亚秒级变化计数。真实 Android/Compose/Miuix 定向编译与 JVM 行为回归分开记录。

五个新增回归已分别进入原正式工作流的 panel、media、ui1970、abi 分组。既有全部命令与八组并行拓扑保留；原角标清理/撤回回归仅补齐 `KOTLIN_LIB_DIR` 和 `os.pathsep` 的跨平台工具发现，断言保持原样。生产 APK 仍由唯一远端 build job 完整编译，不在本地调用 Gradle。

## 保守保留与后续测量点

1. `ViewBackdrop` 虽每次录制原生 View 成本较高，本轮保持现状：仅凭 `isDirty/version` 缓存可能漏掉原生子 View 动画/失效，产生模糊背景冻结。
2. 会话分组的 `getCount` 全量过滤需绑定宿主 Adapter 的权威数据版本，不能仅按时间缓存，否则未读、置顶和分组切换可能变旧，本轮保留。
3. 侧栏 `accountName -> selfName` 的定时主线程资料查询仍是后续测量点，未扩展资料缓存/异步状态机；联系人头像的重复查询已单独消除。
4. 远程头像为避免新增文件目录依赖或拒绝旧有效资源，编码体仍短暂保存在堆上，`toByteArray()` 存在拷贝；共享路径最多两项 IO，结果缓存有界，但不宣称整个网络编码过程具有严格字节上限。
5. 会话岛相邻形状刷新仍沿用原全范围 payload 合并；按通知位置缩小刷新范围需要覆盖插入、移除、移动及合并期间的位置漂移后再实施。输入气泡只复用定位缓冲，不缓存可能受字体度量变化影响的自然宽度。

本轮没有用户设备的 Perfetto/帧时间记录。离线行为、工作量与 ABI 检查证明已消除这些可确定的重复工作；最终 APK 的真实点击、图像观感、滚动与动画帧时间仍以设备运行结果衡量，不将桌面计数换算成“全项目提升百分比”。

## 发布验收

提交只推送 `main` 一次，跟踪同一完整 SHA 的正式 Actions；全部回归通过后发布唯一签名 APK 和同 SHA gzip 映射。验收核对版本递增、旧版签名连续性、双 ABI、R8/资源压缩任务日志、Release/tag/提交一致及两个资产 SHA-256/gzip 完整性；Telegram 通知保持原默认关闭。
