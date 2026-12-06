# 好友直达：微信表情面板与系统相册

## 需求与修正

用户确认 v5.6.0 已不闪退，但快捷回复的“表情”应展示微信表情栏中的“添加的单个表情”（心形分类），不是微信收藏内容；“相册”应使用系统照片选择器，不是文件管理器。

- 删除好友快捷回复对 `favorites().listRecent/previewPath/sendFavorite` 的依赖。
- 使用独立创建、独立释放的微信原生 `com.tencent.mm.view.SmileyPanelImpl`，不是自行拼图的收藏列表，也不挪走聊天页已有的面板。
- 默认选中原生 `custom` 分组；隐藏普通笑脸、原生发送、商店、搜索、游戏、关闭和展开控件（存在相应公开 setter 时应用），外围弹窗保留“关闭”按钮。
- 面板返回原生 `EmojiInfo`/`IEmojiInfo` 的 `getMd5()`。只保存有效的 32 位 MD5；选择动作不发送消息。用户点击快捷回复“发送”时才调用已有 `WeChatApis.media().sendEmoji(talker, md5)`，不走收藏转发。
- Android API 33+ 用 `MediaStore.ACTION_PICK_IMAGES` 及 `image/*`；旧 API 或系统没有现代 Photo Picker 时，回退 `ACTION_PICK` + `MediaStore.Images.Media.EXTERNAL_CONTENT_URI`。彻底移除 `ACTION_OPEN_DOCUMENT`、`ACTION_GET_CONTENT`、`CATEGORY_OPENABLE` 路径。
- 保留选择取消、重复 Activity 回调去重、Activity 销毁/功能关闭回调失效、同一请求只消费一次等约束。
- 保留 v5.6.0 已验证的先显示后虚化顺序；表情点击栈退出后才关闭和释放面板，避免在原生 item 回调中途销毁其 View。

## 原生接口依据与运行时校验

面板构造 `(Context, boolean)`/`(Context, AttributeSet, boolean)`、`setCallback`、`setDefaultEmojiByDetail("custom")`、`onActivityDestroy`、表情回调及分组语义来自以下公开反编译参考：

- [SmileyPanelImpl](https://github.com/AsokaKrsna/DeChat/blob/1aeb1a953fa5aac86e33a7b53d252eb886ae5b63/c/com/tencent/p014mm/view/SmileyPanelImpl.java)
- [SmileyPanelManager](https://github.com/AsokaKrsna/DeChat/blob/1aeb1a953fa5aac86e33a7b53d252eb886ae5b63/c/com/tencent/p014mm/view/manager/SmileyPanelManager.java)
- [SmileyPanelCallback](https://github.com/AsokaKrsna/DeChat/blob/1aeb1a953fa5aac86e33a7b53d252eb886ae5b63/c/com/tencent/p014mm/pluginsdk/p133ui/chat/C72837v1.java)
- [EmojiPanelClickListener](https://github.com/AsokaKrsna/DeChat/blob/1aeb1a953fa5aac86e33a7b53d252eb886ae5b63/p/p171il/C98711d.java)
- [另一版本 SmileyPanelImpl](https://github.com/tsuzcx/qq_apk/blob/afe46ef5640d0ba6850cdefd3c11badbd725a3f6/com.tencent.mm/classes.jar/com/tencent/mm/view/SmileyPanelImpl.java)

这些参考不作为用户当前 APK 已实测的证明。运行时必须匹配实际类是否为 View、构造签名、setter 形参和 manager 字段暴露的最具体 callback 接口。`setCallback` 的参数在参考中是空父接口，但函数内部强转为有表情回调的子接口，因此不能只代理父接口。现在根据接口继承关系和单参数 `void(IEmojiInfo/EmojiInfo)` 签名选择唯一子接口，不硬编码混淆 callback 类名或其方法名。多候选、入口缺失或异常时记录原始异常、保留回复弹窗，不调用原生聊天的发送回调。运行时结果缓存只属于当前 helper/ClassLoader，不跨进程持久化，也没有新增 DexKit 查询或全局 Hook。

## 验证

- `test_wechat_emoji_panel.py`：编译真实 helper，执行反射 ABI、父/子 callback、独立实例、custom 分组、MD5 校验、Proxy 返回值、关闭/脱离生命周期与异常等 12 项合成宿主测试（含关闭/脱离时解除原生生命周期订阅）。
- `test_friend_direct_photo_picker.py`：编译真实相册 bridge，执行 API27/30/32 图库、API33/34/36 Photo Picker、缺 handler 回退、取消、重复回调、销毁、文件复制等 20 项测试。
- `test_friend_direct_sdk.py`：使用真实 Android JAR 对 7 个生产 Kotlin 文件做类型检查；项目协作对象使用编译夹具。
- 保留 `test_friend_direct_dialog_crash.py --check-wiring`、统计共享挂载/成员读取生命周期回归。

未在用户的微信进程里实例化或发送测试消息；原生面板实际外观、表情类别和当前微信版本的 ABI 匹配仍需安装后确认。按用户要求，提交推送后仅启动一次远端构建并提供链接，不持续跟踪构建或重复触发。
