# 悬浮标题胶囊的原生重建恢复

基准：44e06cbcf9d38d79773d320b31fc725b876ef1e9（5.6.6）。

原生 header 执行 removeAllViews 或替换子节点后，模块的 states[header] 仍存在，保存的 row 却可能已脱离 header。原实现复用 state 而没有重挂 row，native 锚点暂缺的 fail 分支又要求 row.parent === header，因此无法恢复这一状态。此源码路径可以产生透明空白或回到原生标题；用户截图的唯一现场原因仍需同包设备复测确认。

恢复只操作该 Capsule 已拥有的 row：parent 异常时重挂同一实例；visibility、alpha、固定正 baseHeight 按差异修复；已布局为零高度且没有待执行布局时请求一次布局。稳定状态不会反复 addView 或改写 LayoutParams。关闭、restore 和 destroy 后不持有 state，恢复路径不会复活旧 row。白描边与阴影设置保持原配置。

原生 title/menu 暂缺时保留已安装胶囊，fail 同样恢复 row 并隐藏当前 header 的原生直接子节点。统计标签通过 excluded 参数排除；之前误纳入 hidden 的 excluded 标签会立即归还 alpha/accessibility。restore 为所有持有快照的原生节点归还这两项属性，包括已被原生移出的旧节点。

点击代理在触发时检查目标仍处于当前 header 祖先链内且可点击、可用、可见；失效旧目标会在 fail 中清空并禁用对应模块按钮。完整原生锚点重新就绪后，生产 bindTargets 绑定新返回、更多与标题目标。

供挂载控制器统一观察使用的内部方法：

- `fun hasPresentation(header: ViewGroup): Boolean`：未关闭且持有该 header 的 state，包括 row 暂时脱离时。
- `fun needsRecovery(header: ViewGroup): Boolean`：仅检查已拥有 row 的 parent、visibility、alpha、LayoutParams.height、零高度布局状态、三个已知点击目标的祖先链、固定三个原生根节点的 alpha/accessibility 与 header.background；不解析原生树、不添加观察器、不扫描全部 native children。

调用方在 header 原生 title 暂缺时须允许已拥有胶囊进入 apply/fail 恢复，再取 titleAnchor；不应因 row 暂时孤立而立即销毁该 state。观察器由 HeaderRuntime 统一负责，事件只合并调度，稳定帧只读直接引用。

验证脚本 `scripts/test_header_capsule_recovery.py --kotlin-lib /tmp/pl-kotlin-libs` 从生产类提取实际 binding/recovery/fail/restore/destroy 方法，在 JVM Android 状态夹具执行原生替换、GONE/alpha0/height0、稳定120次无新增挂载/LP写入、旧点击失效与新目标重绑、统计排除、restore/destroy 不复活。原生重写 alpha/accessibility/background 时触发恢复；统计标签在末位时，120次成功与fail混合恢复不新增排序或requestLayout。胶囊隐藏原生子节点后，仅当末位既不是row也不是excluded统计标签时才置顶row，避免与统计表面交替置顶。此夹具验证生产状态机；Android SDK/APK 构建、GPU 阴影和设备截图效果由集成验证补充。
