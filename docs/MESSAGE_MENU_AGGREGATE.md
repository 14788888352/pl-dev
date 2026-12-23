# 消息长按菜单聚合

## 2026-12-23：8.0.80/3220 设置及资源回退

- 该版本的单开关页改为点击即同步保存，去掉容易遗漏的底部保存操作；失败时保留原 UI 状态并提示重试。原有 `PreferenceRuntimeOwner` 监听同一 preference/key，保存后沿现有所有权机制启停，下次长按按新值显示。其它宿主版本保留原来手动保存交互。
- 原有入口只聚合当前消息已有、可见且未被隐藏的 Hchat 操作或已注册脚本项；没有适用操作时不创建空入口，微信原生菜单项保持原样。
- 8.0.80/3220 优先加载原矢量资源。如果模块 Context/资源加载抛错或返回空值，改用相同 24dp 绿色拼图 PathShape，避免因资源缺失继续创建无图标入口。错误日志每进程至多一次，包含 `version=8.0.80/3220 stage=iconResource` 和原始异常。其它版本保持现有资源路线。
- **同版代码与可执行状态机回归定位到宿主图标 View 状态缓存问题，而不只是颜色。** 8.0.80/3220 `WeImageView.onDraw()` 先执行普通 ImageView 绘制，再按缓存 `i/g/p/n/o` 状态做 `SRC_ATOP` filter 和 Drawable alpha 更新；`setClearColorFilter(true)` 会让下一帧直接 clear Drawable filter 并提前返回。原有绑定在替换 Drawable 后只清一次 filter 且重新设置了 clear 标志，未恢复自定义 host image tint、`WeImageView` alpha/cache、View alpha、visibility 与 Drawable 可见状态；现有夹具的 `tinted:Boolean` 模型不会执行宿主 draw 状态机，所以误认为替换后的 Drawable 能画出来。
- 真实绘制有两条并行路径。消息长按入口在 `com.tencent.mm.ui.chatting.viewitems.m0.h()` 构建 `zu5.s0`，并设置真实 binding `t = p0`；`zu5.s0.p()` 的菜单绘制循环可走 `o0.a(context,item)` 自定义 View 或默认 layout `2131629939`，设置标题和 icon 后调用 `t.a(view,index,item)` 并将 View 放入 popup。`zu5.r0.getView()` 则是 `s0.D` 分支的独立列表 adapter；保留该回收/晚绑定 hook，但它不能代替手工消息菜单绘制的 view 状态复核。
- 8.0.80/3220 现在对聚合 item id `0x48434D47` 的已捕获原生 item View 执行最终重绑，且只操作资源表确认的图标 `WeImageView` id `0x7f0a3896`。重绑先取消 WeImageView 的 clear-on-draw 状态，再关/开原生颜色滤镜以清回透明/脏 alpha cache，恢复 `iconAlpha=1`，按当前行文字/背景计算对比色，解除 ImageView tint、重置图片/View alpha、置为 visible，最后附上新建、已着色、alpha=255、visible 的 Drawable。标题文字、原生点击派发、菜单序号与其它版本不变；普通行、装饰性图标也不触碰。
- Hchat 菜单标题和图标现在由独立 icon-only 租约持有。图标更改按 item id 匹配真实 native MenuItem wrapper，不改任何其它消息菜单项。资源回退仍仅针对 8.0.80/3220，其它宿主版本保留原绘制逻辑。

## 验证

- `scripts/test_message_menu_icon.py`：矢量/生产接线检查与生产设置/图标工厂 JVM 回归，覆盖精确版本门、同步保存/失败、资源成功/抛错/空值、回退尺寸/颜色/限频，以及深绿/浅底、深浅原生文字色、4.5 对比度门槛、动态重绑与 Drawable 隔离；包括 Android 36 定向编译。
- `scripts/test_message_menu_settings_ui.py`：执行完整生产设置页与设置对象，验证8080即时保存、失败/异常保持旧UI与提示、移除底部保存并保留顶部返回，以及其它版本显式保存交互；Compose/Android边界使用窄签名夹具。
- `scripts/test_quote_ai_menu.py`：执行生产聚合 API 的菜单合并、原对象分发、隐藏项、异常回滚、生命周期，并使用 Android 36 SDK 定向编译。
- `scripts/test_message_menu_native_container.py`：执行生产菜单绑定运行时，覆盖 icon-only、网格关闭、8.0.80 消息长按 popup 手工绘制捕获、晚 getView/回收、wrapper、旧 drawable filter 与 alpha=0、view hidden、host clear flag 后的跨帧可见性恢复，以及共享 binding 生命周期。
- `scripts/check_message_menu_grid_sdk.py`：使用 Android 36 SDK 定向编译完整菜单运行时及 8.0.80 主题 tint helper。
- 合成/JVM 及 SDK 定向编译均不代替最终 R8 APK 与微信实际绘制验收。
