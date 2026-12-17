# 8.0.80 艾特发送 AppMsg ABI 证据

目标 APK：微信 8.0.80 / versionCode 3220，SHA-256 `024c53bfc192c463d56b66a676d9133f6d5b1cdcd435601d02d4f6632a333152`。

## 完整来源入口

- 完整来源入口为 `com.tencent.mm.pluginsdk.model.app.k0.O(xx0.r, String, String, String, String, byte[], String, String, String, MsgIdTalker, boolean, String, String): Pair`。
- `O` 的 `p12` 是完整 MsgSource；`p8` 是 `sec_msg_node.uuid`，发送完整来源时仍留空。短重载不能携带完整来源。
- 8.0.78/3180 保留对应的 `k0.M(dx0.r, …)` 完整入口。运行时同时核对 versionName、versionCode、方法名、声明类、静态修饰、返回类型及全部 13 个参数类型。
- 不含 MsgSource 的普通 AppMsg 发送继续使用 DexFinder 已选入口，不切换到完整来源重载。

## 替代发送结果

8.0.80 的 W 路由可能返回 `Pair(0, null)`，该结果没有本地消息行 ID。带显式 MsgSource 的替代发送只有在 `Pair.first == 0` 且 `Pair.second` 是正数时才记为成功，并登记本地回退事件；缺少正数 ID 时两者都不发生。8.0.78 保留既有 Pair 判定语义。

正数 ID 只确认本地消息行已建立，不证明服务端接受或收件端展示提醒。

## 定向验证

`scripts/test_appmsg_source_abi.cjs` 编译并执行 `WeChatMessageApi` 的实际参数构造、签名检查和结果判定方法，覆盖 8.0.78/3180、8.0.80/3220、错误版本组合、完整来源参数位置、无来源路径及本地 ID 门槛。该 fixture 不连接微信，也不发送消息。
