# 我页面条目隐藏（微信 8.0.78 与 8.0.80）

当前入口：美化 → 隐藏条目，原五个我页开关不再依赖背景总开关或背景图片。隐藏开关本身独立保存，不随背景图片删除或背景总开关关闭而重置。默认全部关闭；我页过滤及电脑/输入框右侧语音图标扩展仅对具备证据的 8.0.78/3180 与 8.0.80/3220 profile 开放，其他版本保留配置但不执行。

|显示名称|原生 key|
|---|---|
|收藏|settings_mm_favorite|
|朋友圈|settings_my_album|
|作品|settings_my_finder_album、settings_my_finder_and_biz|
|小店与卡包|settings_mm_cardpackage、settings_mm_cardpackage_new|
|表情|settings_emoji_store|

证据来自用户提供 `/storage/emulated/0/Download/wechat8078_decoded/`：`res/xml/b5.xml` 定义列表；`smali_classes9/com/tencent/mm/ui/MoreTabUI.smali` 的 onActivityCreated 将父类 d 保存到 s，r1 更新朋友圈、n1 更新新旧卡包、作品更新覆盖两种灰度入口。`com/tencent/mm/ui/base/preference/g0.smali` 的 l(String,boolean) 写 g 隐藏集合；q() 将 e/f 中未隐藏项写入可见 h，随后整理相邻空分类并生成行布局标志。

8.0.80/3220 APK（SHA-256 `024c53bfc192c463d56b66a676d9133f6d5b1cdcd435601d02d4f6632a333152`）的 classes9.dex 定向反编译确认：MoreTabUI.onActivityCreated(Bundle) 将父类 g0 保存到 s；g0 的 e/f/g/h 字段仍分别为 LinkedList/HashMap/HashSet/LinkedList，q() 仍从 e/f 构造扣除 g 后的可见 h 并整理空分类，l(String,boolean) 仍修改隐藏集合。两版生命周期中的 12 个原生 key 完全一致，包含作品与卡包的灰度 key。运行时只增加 8.0.80/3220 独立版本分支，并校验 q()、g、s、onActivityCreated 与 l() 的类型；其他背景/入口 Hook 不因此放行。

只登记 MoreTabUI.onActivityCreated 实际持有的 g0 实例。q() 执行期间临时叠加用户选择的七个原生 key，结束后撤销本模块新增的 key；微信原本的 g 集合保持原样。因此微信后续显示/隐藏入口仍按原生逻辑维护，关闭开关不会错误复活账号不支持的灰度入口。列表过滤收起整行，空组沿用微信 q() 的分类整理，不使用匹配中文文字或全局 View 隐藏。其它页面的 g0 不在登记集合内，不执行过滤。

配置变更触发已登记列表重建；销毁时撤销 Hook 并按原生状态重建。适配器登记使用弱引用，临时叠加仅执行期保留，不持久化。异常走 HLog.e 限次报告，含版本和描述符。

五个布尔设置写入现有 `Hchat_background_beauty_config`，统一备份自动收录；无新增受管理资源或持久化运行缓存。既有 method cache 按备份规则排除。`scripts/tests/config_backup/archive.py` 补充五个 true/false 配置导出导入往返与运行缓存排除验证。

`scripts/test_me_entry_visibility.py` 编译生产过滤器与抽取的真实 Hook 方法（平台类型以 JVM stub 提供），覆盖32种开关组合、两组灰度入口、原生隐藏状态保留和关闭恢复。该测试不等于 Android 全量编译或实机验收；安装新包后仍需验证两版五项单独开关/全部开关、空白分组、重新进入我页、原生刷新及账号切换。8.0.80 的适配证据限于我页过滤路径，不代表其他微信内部功能已兼容。


## 新增两项静态依据（2026-11-05）

材料：本机 `wechat8078_decoded`。旧版把 `ChatFooter.q`（bpe）左侧语音/键盘切换键认作目标，已由用户图片纠正；旧 q/M2/m0/getMode 隐藏分支与资源判断全部移除。

正确目标见 `res/layout/t8.xml`：文本编辑 `bkk` 右侧覆盖层 `sub` → `w2o` 内为 `SpeechInputLayout`，id `w2n=0x7f0a64c1`，后面紧邻表情按钮 bqr。`smali_classes16/com/tencent/mm/pluginsdk/ui/SpeechInputLayout.smali` 构造器加载 `0x7f0e1c2a=res/layout/ew_.xml`；该布局 `wey/wes/wet` 使用 `mike_on_heavy`，另有 `wew` 的 `mike_on_filled` 及忙碌/波形状态。`c(int)` 更新状态，`onWindowVisibilityChanged(int)` 是该类具体窗口回调。运行时限定控件类、w2n资源ID及 ChatFooter 祖先，隐藏整个目标控件而非其单一灰度图标，不拦截原生触摸/录音业务、不隐藏父级文本框。共享搜索输入也使用此控件，缺少 ChatFooter 所有权的一律放行。

安装仅在语音开关开启时进行。ChatFooter 初始化/挂载与 SpeechInputLayout 状态/窗口回调恢复后重施覆盖；不 Hook 全局 View.setVisibility，不做持续树扫描、不加布局/滚动监听。

电脑证据为 8.0.78 `smali_classes8/com/tencent/mm/ui/conversation/banner/l0.smali`（OtherOnlineBanner）及 `qb5/b.smali`：布局 `0x7f0e1774`（c8u），n 为状态行、p 为设备图标，父类 f/h 是专用容器。i() 返回原生可见性且内嵌 k(int)，后者更新 n；电脑 tag 为 `0x7f11028b`（display_regular）和 `0x7f110289`（display_lock_regular）。该 Banner 同时服务平板/手表/车机，因此未知或非电脑 tag 不过滤。

`smali_classes11/com/tencent/mm/ui/conversation/MainUI.smali` 的 x 持有 BannerHelper（r），其 h() 调用各 Banner.i() 并整理首页共享容器与分组。8.0.80 的 `MainUI.w:r` 承接同一 helper，配置变更直接调用 `w.h()`；父类改为 `hc5.b`，其 `f:View`、`h:LinearLayout` 仍分别是内容根和 wrapper。80 的 `l0.i/k/h`、n/p 字段仍存在；普通/锁定电脑 tag 迁为 `0x7f110295/0x7f110293`。关闭模块覆盖后通过已记录 helper.h() 重建，不只恢复单行可见性。运行时验证 Profile、字段类型、绑定/刷新签名及 MainUI 实例。

8.0.80 的 `t8` 二进制 XML 中目标是 `SpeechInputLayout id=we0/0x7f0a6372`，嵌入 ChatFooter 的输入区；`0x7f0a5b33` 虽是新版资源名 w2n，却不是该输入框语音控件。新版 ChatFooter 初始化入口从 `Z0(Context,AttributeSet)` 改为 `U0(Context,AttributeSet)`，状态刷新入口从 `c(int)` 改为 `e(int)`，window 回调保留。新版按 we0 ID、目标类和 ChatFooter 祖先三重校验；条件不符时不改变可见状态。

电脑与语音扩展的当前版本门控只放行 8.0.78/3180 和 8.0.80/3220；其它版本文档未核验，不自动套用混淆名或资源 ID。嵌套 i/k、MainUI helper 重建、双版本语音节点与错配版本关闭已有定向 JVM 桩测试，尚无 8.0.80 设备实机结果。
