# 加密消息小锁识别与显示稳定性（2026-12-08）

## 本次兼容范围

补充用户提供的百分号转义 Base64 密文运输格式。样本原始长度为 1,743,096 字节，SHA-256 为 `7604bbcb59d05976ad2530666f97dbfcaea526d47c5fa2f903ebf34de536491f`；还原 `%2B`/`%3D` 后为规范 Base64，解码长度为 1,267,952 字节，按 16 字节对齐。

该运输格式没有固定的内层协议头，本次只做结构识别，不解密，也不推断具体加密算法或样本生成工具。识别要求整个内容由 Base64 字符和 `%2B`/`%3D` 转义组成，保留原样 `/`，拒绝混用未转义的 `+`/`=`、未知百分号转义、非规范补位及破坏编码格式的尾随数据；解码后至少 256 字节且按 16 字节对齐，并校验前 256 字节的分布。已知图片、视频、ZIP、PDF、GZIP、BeanShell 快照、DEX 和 Java 序列化头排除在这一分支之外。普通 Base64、文件扩展名、文件标题均不会单独触发小锁。

没有协议魔数的高熵内容存在结构歧义：使用完全相同运输格式和字节分布的其它内容也可能命中。此规则用于用户指定的格式兼容，不能作为密码学验证结果。既有 `HCBIN1`/`HCPWD1`、零宽文本、`.hce1_`、媒体封面及语音尾部包络判定保留。

正文文本、已关联当前消息的本地附件，以及引用预览中的对应内容共用识别器。读取仍只使用既有消息/API 取得的路径与持久化记录，不扫描目录、不主动下载、不修改或重新发送消息。转义包络扫描上限为 8 MiB，每次读取最多 4 KiB；VFS 连续块复用同一输入流，并在结束或异常后关闭。

## 小锁稳定性

- 每次完整绑定及局部刷新都会核对账号、消息 ID、服务端 ID、会话、类型、正文、媒体路径和发送方向。同一完整身份沿用当前绑定及已确认的小锁，更新原生对象与 holder；不同或未知消息在宿主绑定前立即清理旧绑定。
- 检查结果拆为“未知 / 普通 / 加密”。路径暂缺、下载未完整、引用记录暂不可用及读取异常为未知，保留本绑定上次有效结果；明确读到普通内容才移除对应锁。正文与引用分别处理异常，避免一方失败同时清空两枚锁。
- detach、dispose 或替换原生对象会递增检查代次并移除尚未执行的旧任务。旧回调先验证代次与当前消息，再修改状态，避免越过 detach/attach 或串入新消息。重新挂载立即恢复已确认显示并重新检查。
- 正文锚点及引用缓存锚点都验证可见性、父子归属和正尺寸。隐藏的首选容器不会抢占可见备用容器。失效的几何会在后续 pre-draw 自动重新定位。
- 观察器同时清理保存的与当前窗口的 ViewTreeObserver，避免窗口迁移留下旧监听。账号或消息内容变化时仍立即隐藏旧标记。

## 回归与验证

协议回归使用真实生产 `ZdyMessageProtocol.java`：

```sh
mkdir -p /tmp/encrypted-badge-tests
javac --release 8 -encoding UTF-8 -d /tmp/encrypted-badge-tests \
  app/src/main/java/t/mma/hooks/items/encryptedbadge/ZdyMessageProtocol.java \
  scripts/EncryptedMessageProtocolTest.java
java -cp /tmp/encrypted-badge-tests EncryptedMessageProtocolTest
# 可选：最后加用户样本的绝对路径，验证原始文件及文本两种入口。
```

生命周期回归编译真实 Renderer、MediaSource、Protocol 和设置常量，只替换 Android/Xposed/微信环境，使用可控制的 Handler 与后台检查时序：

```sh
python3 scripts/test_encrypted_badge_runtime.py
```

覆盖同身份反复绑定、消息复用与旧回调、未知结果保留、确定普通结果清理、detach/attach 代次、隐藏锚点、引用正文隔离和关闭后回调。测试使用合成夹具，不提交用户样本。

本次实际验证：协议夹具连同用户原始文件通过 101 条断言（CI 合成夹具为 99 条）；真实生产 Renderer/MediaSource 的生命周期回归通过 12 组、729 条断言；同一组生产 Kotlin 文件及 Protocol 已通过真实 Android SDK 36 的定向类型检查。`git diff --check` 通过。

这些验证属于生产源码 JVM 行为回归及 Android API 类型校验；真机微信滚动时的外观及全部历史微信版本尚未实测。本次沿用既有 Hook 定位与公共 API，没有新增或替换微信混淆入口。正式 APK 继续通过仓库既有单频道 GitHub Actions 构建，保留签名及 R8。
