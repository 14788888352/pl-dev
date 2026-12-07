# 悬浮标题及群员统计延迟消失：恢复原生重建后的展示

## 输入及证据

基线 `44e06cbcf9d38d79773d320b31fc725b876ef1e9`，正式5.6.6。用户截图显示聊天仍在、原生标题回现而胶囊及统计缺失，并反馈过一会透明空白。本轮没有同次运行日志或设备父链，不将单一源码缺陷认定为截图唯一根因。

## 确认的生命周期缺口

- Capsule缓存State仍存在，但原生removeAllViews/rebuild移除模块row后，apply只更新旧对象，没有重新挂载；fail也因parent不匹配放弃恢复。
- Surface缓存统计label与旧titleRoot；原生移除后继续更新离屏标签，既不重挂，也没有更新新titleRoot的高度归属。
- Runtime在标题临时detach时reset，清空文本、移除监听并取消统计读取；detached期间完成的结果被丢弃。首次悬浮重挂本身就可触发此链。
- Mount按缓存header是否attached选择；原生替换成新容器、或把同一个旧容器移回ChattingUILayout后，缓存和历史reparented标志不能反映当前实际归属。
- 原生title/菜单短暂缺失会触发全量restore，且旧ViewTreeObserver死亡或迁移时排队的preDraw可能留在tracker中，挡住后续调度。

## 修正

恢复只操作模块已拥有row/label，重挂后按需恢复可见性、alpha和合法高度。原生点击目标在绑定和点击时检查祖先归属；失效目标禁用，等真实目标就绪后重新绑定。胶囊记录三个已知原生根引用，检测宿主alpha/accessibility/background回写，无hidden集合或消息树扫描。

原生title/菜单暂缺时保留已拥有展示。新ActionBar权威替换旧缓存时释放旧模块状态，不将退役原生header插回已重建布局；同header移回原生parent时重新按实际parent执行挂载。调度记录实际observer，死亡/迁移后移除旧回调并重新登记。

新增HeaderPresentationWatch只观察已登记header和所属layout，preDraw仅检查固定引用、直接首尾child及拥有节点状态。损坏合并为一次repair请求，结构/附着/几何变化提供新恢复机会；稳定帧不执行apply、不读取消息子树、不查数据库。关闭/退出/销毁解除watch及旧回调。

Capsule不再与统计标签轮流bringToFront：统计已在最后时保留该顺序，稳定刷新不重复请求布局。统计titleRoot每次按原baseHeight条件修正，替换时归还旧root高度，不使用已被统计扩高的header高度累加。

同群临时detach、同群header迁移保留已取得的合法统计和在途主读；暂时空API/talker不显示旧群数据但保留内部快照。明确切群/退出/禁用/销毁以generation和订阅epoch隔离，成员弹窗读取另有generation，旧回调不弹出到新群。

## 验证

远端JVM回归执行完整生产watch、统计Runtime/LabelHost，以及抽取的真实Mount调度/归属/替换方法、Capsule恢复/绑定/释放方法和Surface状态/应用/恢复/标题归属。测试覆盖removeAllViews、新header和同header重挂、GONE/alpha/LP重置、短暂detach结果保存、切群旧回调、关闭后不复活、稳定10000帧无repair和稳定统计置顶无新增布局请求。

视图/Android框架由替身模拟，Capsule完整apply/create及真实ViewRoot/GPU执行仍以完整APK编译和设备复测确认；保留已有组合回归。全程远端编译，无本机clone/Gradle，没有新增混淆定位。

## 已核验的远端结果

- 修复提交：`f7ee9c3fbb408fbfdb0d51ea199302b7ba769013`；观察器旧回调失效和测试修正后，正式应用提交为 `9d4d3910f6ef139aa06bbbdbb9ccf8895933b385`。
- [组合回归 47814751681](https://github.com/14788888352/pl-dev/actions/runs/47814751681) 全部26个脚本与58项消息协议测试通过，覆盖标题恢复、统计临时detach、同群host迁移、跨群结果隔离、配置及原有图片/性能回归。
- 标题watch测试10000稳定帧没有额外repair，胶囊及统计120次稳定顺序测试无新增排序/布局请求；Runtime同群3000次绑定仅一次统计读取。以上是执行生产方法的JVM替身指标，不等同于设备帧率或长期停留验收。
- [正式构建 47815596532](https://github.com/14788888352/pl-dev/actions/runs/47815596532) 使用同一提交，ARM双ABI Native校验、保留R8的release编译、签名版本检查及发行上传成功。
- [正式发行 v5.6.7](https://github.com/14788888352/pl-dev/releases/tag/v5.6.7) 已通过Latest接口回读；tag与构建均指向正式应用提交。
- APK 包名 `t.mma`，内部版本 `5.6.7 / 504`，APK v2签名验证通过，大小 6632769 字节。
- APK SHA-256：`517f5d89165f7f36f87c8c7fb8c5b2798a3494d91b10ccc6e08150fcd6dd2221`，与GitHub发行资产digest一致；同一发行附有对应R8 mapping。
- [下载正式 APK](https://github.com/14788888352/pl-dev/releases/download/v5.6.7/Hchat-release-signed.apk)。后续提交仅补本文档记录，不改变已发布应用源码。

## 设备复测

安装正式更新并重启微信进程，开启悬浮标题与群员性别好友统计，停留会话并滑动；切换聊天、返回再进入、打开群信息再回来，切键盘/表情面板，后台恢复；确认胶囊和统计持续可见，返回/更多及统计点击仍正常。再关闭两个开关，确认原生标题和高度恢复且旧回调不会重新显示。
