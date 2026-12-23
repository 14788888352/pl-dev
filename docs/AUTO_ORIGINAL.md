# 自动勾选原图：8080新旧相册双入口

## 行为和版本隔离

功能 `auto_original_image`，默认关闭，原配置库 `Hchat_auto_original_image_config`与键 `auto_original_image_enable`不变。

旧版与8080旧相册继续在 `AlbumPreviewUI`/`ImagePreviewUI.onCreate(Bundle)`之前，按 `query_source_type == 3`（原实现默认3）且 `GalleryUI_ToUser`非空，写入原来的 `key_send_raw_image=true` / `send_raw_img=true`。本轮没有改动该判断、字段或其他版本的行为。

只在 **versionName=8.0.80 且 versionCode=3220** 新增聊天picker初值入口；版本名相同但构建号不同也不安装。新入口解析失败记录HLog，仍保留两个旧页面入口。

## 失效根因与确切初始化时机

8080旧 `gallery.ui`页面仍在，但聊天体验优化路径已新增 `com.tencent.mm.plugin.picker.LocalMediaPickerUI` / `preview.LocalMediaPreviewUI`及session状态中心，后者不在自身onCreate里读取上述旧原图Intent键。

已从同一APK核对的真实可达链：

1. classes11 的 `com.tencent.mm.ui.chatting.h4.Y(boolean,int,int,int,int,String,String,Intent)`：false分支调用旧 `q7.g`；true分支从旧Intent取原图值，再**构造** `ChattingLocalMediaPickerFeatureArguments(..., initialSendOriginal, ...)`，将其作为 `local_media_picker_feature_arguments`传给新picker，provider为 `ChattingLocalMediaPickerFeatureProvider`，实际调用activity/callback启动方式。
2. classes5 的provider在 `createFeatures`里先构造reporter `tx3.h1`，再构造聊天reducer `tx3.w2`，并将同一状态源交给原图feature `tx3.v1`和合并feature `tx3.d1`。
3. **`tx3.w2`构造函数第55行读取 `arguments.getInitialSendOriginal()`，第57行用该值创建 `tx3.r2(... sendOriginal ..., originalValidationPhase=IDLE, sendPhase=IDLE ...)`的StateFlow**。reporter也读取同一getter；扫描本机已提取DEX的invoke引用只找到 `tx3.h1.<init>`（code-unit 32）和 `tx3.w2.<init>`（code-unit 48）两个读取位置。原图初值因此在页面渲染前已经脱离旧Intent，单独再Hook旧页面onCreate完全碰不到此路径。
4. 新picker与新预览共享 `wx3.q2` session及聊天feature状态，预览不是重新把旧Intent的原图值复制一遍；初值Hook只在新会话初始化时生效，不在每次绘制、预览切换或选择刷新时强制勾回。

## 实现

新增 `AutoOriginalPicker80Runtime`只Hook初值getter，并精确解析聊天目标getter用于检查：

```text
com.tencent.mm.plugin.picker.scene.chatting.ChattingLocalMediaPickerFeatureArguments
  .getInitialSendOriginal()Z
  .getToUser()Ljava/lang/String;
```

安装前校验签名与返回类型；回调在getter成功返回、开关为true、typed聊天目标非空时把初值结果设为true。关闭时保留宿主原返回值（包括宿主本来就是true的情况），不会将原生选择强制改为false。

这与旧逻辑一样只选择“初始原图”，不操作发送按钮、不修改媒体可选范围、不Hook验证结果，也不改发送计划。用户手动取消后，选择变化不会再读初值getter；用户重新选择原图仍走 `tx3.w2`原生 `OriginalClicked` action、大小/原图校验与发送状态机。

新Hook由独立 `FeatureResourceScope`登记句柄，功能销毁时卸载，旧引用回调也检查closed。开关每次读当前配置，不新增线程、轮询或运行缓存；旧两个页面Hook的安装和进程级持有方式保持原状，未在此次8080修复中顺带重构。

## 证据、测试和边界

本机逆向路径、classes5/10/11的SHA-256、双相册入口和状态字段见同目录 `AUTO_MERGE.md`。关键本机产物为未跟踪的 `.toolchain/gallery-8080/ChattingGallery80.java`（1028–1180行）、`ChattingArguments80.java`（164–177行构造/parcel化）、`dex5/sources/tx3/w2.java`（55–57行初始状态）及provider（47–56行）。第三方反编译源码不提交仓库。

- `python scripts/test_auto_merge_80.py`实际编译并运行原图生产Feature/Runtime/Settings/Provider和合并源码，执行8.0.78的71条加8080的93条行为断言，共164条通过。原图相关覆盖默认关闭、开启、宿主原值true、空目标、手动取消后选择刷新不抢回、重新开启走原生验证、旧Album/Image入口、配置即时读取、新Hook销毁/旧回调关闭、8078只走旧入口、8080错误构建号无新Hook以及新getter缺失后保留旧入口。
- `python scripts/test_auto_merge_sdk.py`对完整9份原图/合并生产源码加SDK36编译通过，当前工作区使用明确的core/dependency source fixture，不是Gradle工程构建。
- 未进行微信进程/设备/真实Xposed验收；真实聊天相册/预览切换、原图校验提示和发送效果仍需8080 APK验收。
- 原图旧页面Hook历史生命周期未在本轮重构；只给本次新增Hook补齐独立卸载与关闭保护，避免扩散到其他版本。
