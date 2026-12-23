# 小微纯 codec 回归

运行 `python -B scripts/test_quote_ai_xiaowei_wire.py`。
脚本使用项目已有独立 Kotlin 编译工具，编译生产 `XiaoweiWire.kt` 与公共契约，再执行本目录的 JVM 夹具；全程没有 Gradle、Android、宿主类、JNI 或真实服务请求。

Python 独立生成普通 protobuf 二进制向量，并逐字节核对 Kotlin 发出的完整文字/图片请求。
字段基线来自 Nice 1.0.139 普通 DEX 的 `QuoteXiaoweiSession.request/pictureRequest/readStart/receipt` 和 `vf1.e/J`；图片 scene 为22，文字初始输入为tag8，文字输入类型为tag13=1。
与参考实现有意区别是文字也附加独立随机 marker，供结果 Store 以提交前水位和发出卡片绑定，不把 report.query 当成数据库 dialogueId。

覆盖：

- 中英文、换行、补充平面 emoji 的字节保真，以及原文8192／问题2048与单独 marker128 的字符额度。
- start4096、receipt262144、card65536 的精确边界、超限、合法未知字段跳过。
- 非法字段号／wire、截断、varint64 溢出、长度溢出、错误已知字段wire、单值字段重复与损坏UTF-8。
- 卡片双ID、type30片段和多wrap全量拼接，type1资源描述、默认fileType2和歧义图片拒绝。
- 匹配type30的空字符串／纯空白全文保持为明确快照；无文字body或只有图片时文字仍为null，避免重新带回上次正文。
- 协议结构是固定深度，不递归进入未知 length-delimited 数据；已知结构深度另有限制，伪造递归wrap按错误wire拒绝。
- 流式标准文件MD5、文件起止大小／时间复核、空文件／目录／中断处理；元数据变化使用可控File夹具，不依赖线程竞态。
- 固定随机种子的4096次短输入安全探测；解析损坏仅允许显式IOException，数组越界等非预期异常使回归失败。

夹具只证明确定的编解码与边界行为；report中未闭合的字段语义不由codec推断。
