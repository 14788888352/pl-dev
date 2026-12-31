# 微信 8.0.80/3220 折叠页列表避让

用户截图中的标题与首个会话行重叠。原实现只校正标题容器重复计算的状态栏顶部间距，未保证会话列表位于标题下方。

用户提供的 8.0.80/3220 APK（SHA-256 `024c53bfc192c463d56b66a676d9133f6d5b1cdcd435601d02d4f6632a333152`）中，`ConvBoxServiceConversationFmUI.getLayoutId()` 返回 `0x7f0e1cf6`，压缩布局路径为 `r/p/d1c.xml`，包含原生 LinearLayout 和 ListView。`initView()` 直接挂载列表适配器；其显式 topMargin=200 属于空提示文字，不能拿来作为会话列表偏移值。`ActionBarOverlayLayout.onMeasure()` 在 overlay/stable 分支也不保证内容 topMargin 包含整个标题高度。这些是缺少列表避让保护的源码证据，截图本身不证明所有设备都由同一系统 inset 状态触发。

本次保持已有标题修复，新增列表间距归属器，只对精确 8.0.80/3220 生效：

- 继续使用唯一原生活动、容器和普通 ListView 的结构校验，跳过会话行及聊天内容树。
- 等标题原有修复布局稳定、顶部对齐实际状态栏 inset 后，用同一窗口中的实际标题下沿和列表上沿计算缺口。仅调整原有 LayoutParams 的 topMargin，不改列表 padding、尺寸、其它 margin 或滚动位置。
- 每次计算先去掉本轮自有贡献，防止连续帧累加或振荡。原生布局恢复避让后自动缩回。
- 进入聊天、动画期间、目标隐藏/替换、关闭时按对象和值的双重归属校验恢复；其它代码已改写时不覆盖其新值。
- 缺失 inset、未测量、待布局、平移/缩放/滚动/动画等不稳定状态保持原样。未引入截图像素常量或全局 edge-to-edge 设置。

`test_folded_header_list.py` 对完整生产 Geometry/Runtime/Feature/Profile 执行 4160 条断言，原 `test_folded_header_margin.py` 的 3284 条断言继续通过，完整生产代码同时通过真实 Android API 36 编译。新回归已加入正式 contracts 分组。手机端实际进入折叠页、打开聊天、返回、侧滑及旋转还需安装后复验。
