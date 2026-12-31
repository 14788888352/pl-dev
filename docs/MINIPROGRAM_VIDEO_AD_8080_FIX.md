# 微信 8.0.80/3220 小程序视频广告源适配

目标为用户提供的 8.0.80、versionCode 3220 APK，SHA-256：
`024c53bfc192c463d56b66a676d9133f6d5b1cdcd435601d02d4f6632a333152`。

## 核实的调用链

旧实现只处理 `AppBrandJsBridgeBinding.subscribeHandler(String,String,int,String):void`。该签名仍存在，但 `classes7.dex` 的 `xk3.e.subscribeHandler` 经 `xk3.d`、`AppBrandCommonBindingJni.subscribeHandler` 调用自身 `nativeSubscribeHandler`，没有调用旧桥接父方法。只 Hook 父方法会遗漏此分支。`wk3.c` 则仍经 runnable 调用旧父方法，说明入口需要覆盖不同分发路径。

同一 APK 的 `assets/wxa_library_legacy/WAServiceMainContext.js` 中，视频组件将 `scene`（默认 `default`）传入 `insertVideoPlayer`。原生 `com.tencent.mm.plugin.appbrand.jsapi.video.jsapi.a.N(t,int,View,JSONObject):void` 负责初始化 `AppBrandVideoView`；`pk1.p.d` 指向该 View，View 的 `C:pk1.p` 是当前回调。`pk1.p.a(t5,JSONObject):void` 在将原始 JSON 分发到 JS 之前序列化事件；`pk1.n` 是 `onVideoTimeUpdate`。这些是本次使用的完整描述符，未据名称或 URL 猜测广告。

## 处理边界

仅精确版本和构建号启用新适配。初始化开始先清掉旧归属，成功结束后只为 `scene=ad` 且非直播的真实 View 记录弱引用归属。回调还必须是该 View 当前的 `C`，事件必须为 `pk1.n`，进度和时长必须是合法有限数且时长为正。

确认后沿用既有进度跳过协议：`position=max(60,真实duration)`、`duration=1`。保留事件对象、cookie/嵌套 data、其余字段及原生分发；长于 60 秒的广告不会被固定的 60 秒位置截断。普通视频、未知场景、直播、替换后的旧回调均不写入。销毁、关闭和加载器替换释放归属及句柄；三个精确 Hook 任一安装失败即回滚，绝不在 3220 回退成全视频 JS 事件改写。其它版本原路径保持不变。

本次未更改基础库兼容、全局小程序开屏广告、定位及通用 JS Bridge。独立 MagicBrush 视频源、视频号奖励页面等不经过此原生视频回调的广告，不作为本次自动化验证的覆盖成果。

## 验证

`scripts/test_miniprogram_video_ads_8080.py` 编译并执行完整生产 feature/owner 与新适配器，使用真实 org.json，检查广告/普通视频/直播隔离、相同 player ID 不串源、嵌套元数据、1000 次进度更新、长视频、原生初始化失败、旧回调迟到、原子失败回滚、启停和进程加载器替换；另对新适配器做真实 Android API 36 编译。原有 `test_miniprogram_video_ads_owner.py` 继续验证旧版行为及 100 轮生命周期。

两项已接入正式签名流水线的 ABI 分组。自动化不是手机实播结果；安装新包并重启微信后，仍需用原故障小程序验证跳过，并检查普通视频、直播和关闭开关后的播放。
