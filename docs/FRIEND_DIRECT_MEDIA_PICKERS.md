# 好友直达：微信表情面板、系统相册与发送前预览

## 交互约定

- 快捷回复继续使用已有好友私聊入口，收件人始终为当前好友的 `contact.wxId`，群聊 ID 只用于读取名单与群昵称。
- 回复标题的显示名由名单解析结果传入，圆形头像沿用 `FriendDirectNames.decorateAvatar`；点击名单头像/名称、@ 操作属于名单逻辑。
- 编辑器之后、表情/相册按钮之前展示待发送媒体预览；未选择媒体时预览为 `GONE`。
- 选择图片显示适配尺寸的完整画面，选择视频显示缩放首个同步帧，选择微信表情显示解码后的静态首帧；均使用 `FIT_CENTER`，不裁切为固定方图。
- 选择表情或相册素材只更新选择与预览，不发送消息；取消相册保留上次选择，点击“发送”才提交。
- 沿用原有单条消息优先级：微信表情 > 相册图片/视频 > 纯文字；文字与媒体同时存在时不会额外补发一条文字消息。
- 发送期间禁用发送、表情、相册与编辑器，避免重复提交；取消仍可关闭回复弹窗，第一层好友列表保持显示。

## 原生微信表情

- 使用独立创建、独立释放的微信原生 `com.tencent.mm.view.SmileyPanelImpl`，默认原生 `custom` 分组，展示“添加的单个表情”，不依赖收藏列表。
- 原生面板仅接受有效的 32 位 MD5；选择后保存 MD5 并调用已有 `WeChatApis.media().emojis().decodeData(md5)` 获取预览字节，不将 MD5 当文件路径。
- 解码 API 复用现有 WXAM/加密表情转换；预览只展示首帧，动图不在回复框播放。
- 点击发送仍走已有 `sendEmoji(contact.wxId, md5)`；面板 item 回调退出后再异步关闭和释放原生面板。
- 原生反射 ABI 的构造、setter、具体 callback 子接口、MD5 校验和生命周期订阅逻辑保持原有实现。

参考反编译资料：

- [SmileyPanelImpl](https://github.com/AsokaKrsna/DeChat/blob/1aeb1a953fa5aac86e33a7b53d252eb886ae5b63/c/com/tencent/p014mm/view/SmileyPanelImpl.java)
- [SmileyPanelManager](https://github.com/AsokaKrsna/DeChat/blob/1aeb1a953fa5aac86e33a7b53d252eb886ae5b63/c/com/tencent/p014mm/view/manager/SmileyPanelManager.java)
- [SmileyPanelCallback](https://github.com/AsokaKrsna/DeChat/blob/1aeb1a953fa5aac86e33a7b53d252eb886ae5b63/c/com/tencent/p014mm/pluginsdk/p133ui/chat/C72837v1.java)
- [EmojiPanelClickListener](https://github.com/AsokaKrsna/DeChat/blob/1aeb1a953fa5aac86e33a7b53d252eb886ae5b63/p/p171il/C98711d.java)

这些是接口依据，不代表用户当前微信 APK 已实测；实际宿主继续运行时核对类、构造与 callback 子接口。

## 系统相册与文件所有权

- `pickImage` 保留旧的 image-only 兼容入口；新增 `pickMedia` 返回包含路径、实际 MIME、图片/视频种类及所有权的 typed 结果。
- API33+ `pickMedia` 使用 `MediaStore.ACTION_PICK_IMAGES` 且不设置 `type`，这是现代 Photo Picker 同时显示图片与视频的契约；`pickImage` 仍设 `image/*`。
- 旧 API 或现代 handler 缺失时使用 `ACTION_PICK`，保留既有 `MediaStore.Images.Media.EXTERNAL_CONTENT_URI`，混合选择附 `*/*` 与 `EXTRA_MIME_TYPES=[image/*,video/*]`。
- OEM 图库对混合 MIME 的支持有差异；混合 handler 缺失时继续回退 `ACTION_PICK` 的图片图库，优先保持图库可达；旧图库是否显示视频由其实现决定。
- 所有分支均不使用 `ACTION_OPEN_DOCUMENT`、`ACTION_GET_CONTENT`、`CATEGORY_OPENABLE` 或文件管理器路径。
- 请求码与 Activity 身份共同匹配结果，原子消费一次，重复 child/base Hook 回调不复制两次；每次请求返回可关闭 token，回复框关闭、重新选择或转选表情会令旧请求失效。
- 素材复制在单后台线程、两项有界等待队列执行；复制时检查关闭、取消、中断、空内容与字节上限。
- MIME 优先使用常见 JPEG/PNG/GIF/WebP/HEIC/AVIF/MP4/MOV 签名，其次 resolver/result MIME 和 URI 扩展；拒绝未知或非图像/视频素材。
- 使用 `File.createTempFile` 保证唯一缓存名，按 MIME 选择后缀，不把视频与 PNG 一律命名为 JPEG。
- 图片上限 32 MiB、视频上限 200 MiB，保留单复制线程与两项等待队列；移除累计 512 MiB/128 文件硬门槛，避免已提交路径累积后永久阻塞相册，实际磁盘写入失败仍回收本次部分输出。
- 新素材隔离到 `hchat_friend_direct_v2/session_<UUID>`；纯 JVM 缓存 helper 强引用会话 FileChannel/FileLock 到进程退出，回复框或 bridge 关闭不释放租约。
- 后台只清理存在稳定锁文件且成功取得独占锁的闲置会话；跨进程锁忙、同 JVM 重叠锁或异常均跳过，已知活会话保持原样，同进程多 bridge 共用该根的活会话。
- 清理只删除会话内平面普通文件及空会话目录，不递归未知子目录、不跟随符号链接，锁标记 inode 保留以避免并发清理产生换锁竞态；旧 `hchat_friend_direct` 和无 lease 标记目录保持原样。
- 失败/中断/未投递结果删除部分或无归属缓存；替换、关闭时 `discard` 删除尚未提交的选择。
- 一旦用户发送，`retainForSend` 将路径移交宿主发送链路；即使 API 返回、回复框关闭或功能关闭，也不立即删除该文件，因为现有视频 API 的 `send` 只把复制任务入队而非等待复制完成。
- 已提交文件在活会话中保留；进程退出后由下次后台物化清理可成功锁定的闲置会话，也受 Android cache/应用清缓存生命周期管理；宿主发送 API 缺少最终完成回调，因此这里不按固定时延或 send 返回值删除输入，也不宣称严格的进程内总缓存上限。

## 预览资源与布局边界

- 所有回复框实例共享最多两个解码线程、四项等待任务；拒绝策略仅显示“预览暂不可用”，不在 UI 线程执行解码，不取消媒体发送选择。
- 实例 ID + 选择 generation 在解码结束和 UI 回填时双重校验；旧结果、关闭/脱离后的结果和被新选择替代的结果立即回收，不串素材。
- 每个预览实例独占其位图，换选/清空/关闭先清除 ImageView drawable 再 recycle；排队任务可移除，已进入原生 codec 的任务即使忽略中断也会在返回时丢弃。
- 图片 API28+ 使用系统 `ImageDecoder` 软件分配及目标尺寸，系统处理 EXIF 方向；较旧系统使用 `BitmapFactory` bounds + 采样，并通过平台 `ExifInterface` 处理方向及镜像，无新增依赖。
- 视频 API27+ 使用 `getScaledFrameAtTime(0, OPTION_CLOSEST_SYNC, ...)`；更早 API 仅对小于等于四百万像素的视频使用未缩放提取，其他情况给出失败状态；retriever 总在 finally 释放。
- 输出尺寸约束在屏宽/1024 像素与屏高 28%/240dp/1024 像素内；预览高度根据宽高比自适应，竖图保持完整显示。
- 标题、收件人、编辑器、预览及表情/相册位于受限 ScrollView，取消/发送固定在滚动区外；外层弹窗受最大屏高比例及宿主传入测量高度约束，横屏/输入法缩小时可压缩滚动区，避免固定标题与两行按钮预算挤出发送行。
- `onDismiss`、宿主 decor detach、显示失败与功能关闭均释放预览、请求 token 与尚未提交选择，保留 v5.6.0 已验证的先显示再虚化顺序。

## GitHub CI 验证入口

- `scripts/test_friend_direct_photo_picker.py`：执行真实生产 bridge，覆盖原有图库/Photo Picker 选择、回退、生命周期与重复回调，并扩展 typed 图片/视频、MIME/扩展名、唯一文件、取消 token、复制中取消、投递前关闭、已提交路径保留、大小限额与兼容入口拒绝视频。
- `scripts/test_friend_direct_media_preview.py`：执行真实生产预览 helper，覆盖 `FIT_CENTER`、宽/竖图、表情 API、API27+ 缩放视频、旧 API 采样与 EXIF、快速替换、清空/关闭/detach、旧实例回填、解码失败、有界队列及 bitmap 所有权。
- `scripts/test_friend_direct_media_cache.py`：编译真实纯 JVM helper，以真实 FileChannel 锁和独立 JVM 进程检查活会话、重叠锁、并发清理、进程退出后回收与旧无 lease 缓存保留；picker fixture 另验证超过旧累计门槛仍可选择且关闭 bridge 保留已提交输入。
- `scripts/test_friend_direct_sdk.py`：用真实 Android JAR 对实际 Kotlin 源码做 API/类型检查，包含预览、名称 helper 与 composer；项目协作对象仅使用编译夹具。
- 保留 `test_wechat_emoji_panel.py`、`test_friend_direct_dialog_crash.py --check-wiring` 以及共享挂载/成员读取生命周期回归。

新增用例的通过数量以对应提交的 GitHub CI 日志为准；本机未 clone、未启动 Gradle/Kotlin 编译、未执行测试，未在用户微信进程中发出测试消息。
