# 聊天绑定按需读取（2026-12-07）

基准：cb84d78de56b6f3c96d27562b7294f046eb68a23，应用5.6.5。

用户26行日志覆盖18.025秒：20次talker/msgSvrId分表成功返回、11个不同消息、9次重复；6次群昵称成功返回、2组不同成员，其中同成员1秒内4次。
日志没有调用栈、查询耗时、帧耗时、图片geometry和异常，支持重复读取事实，无法据此确定截图错位或卡顿的唯一根因。

## 源码证据

WeChatMessageStoreApi.queryMessagesBySvrIdInTalker 575–604行先查messageTable(talker)，未命中遍历messageTables，再查message fallback；每次返回新记录，包含内容和动态状态。
WeChatContactApi.getGroupMemberDisplayName 182–216行直接调用微信内部反射昵称方法，空结果再走chatroom/rcontact。
可达server-ID消费者包括ZdyMediaSource.inspectQuote、AntiRecallFeature.resolveRecalledMessage、EditMessageFeature引用编辑；其中EncryptedMessageBadgeRenderer.requestCheck明确在worker执行inspect，日志本身不能证明这20次均在UI线程。

可证明的UI热点是MentionHighlightRuntime.captureBinding：绑定前从adapter拿到原生消息，messageFromNative仍无条件getMessageById；buildMentionText已从微信ClickableSpan按顺序拿到完整范围，仍预先查询所有成员的联系人、群昵称、群内昵称，然后完全不使用这些候选。

## 修改

1. messageFromNative每次重新读取同一个可信原生对象的type/talker/content/msgSource；type/talker/content有效且实际WeChatMessage.parseAtUserList从source解析到成员列表时直接包装当前值，省掉getMessageById。
2. 缺字段、空字符串、空正文、未知类型保留原DB enrichment；空source即使字段存在，也可能尚未加载持久化atuserlist/lvbuffer，按原逻辑读取。未把空值当成确定无艾特。
3. native范围的过滤、去重、排序、范围数与wire ids对应规则完全保留；原实现进入native分支时按wire顺序选成员。只有这个已有分支接受完整范围时才跳过名字候选查询，fallback按distinct成员加载一次，重复成员的wire顺序仍由原ids保存。
4. 不缓存消息内容、昵称正负结果、账号字符串；没有TTL、跨绑定快照、DB事件订阅或猜测微信字段。编辑/撤回后的native值每次重读，缺失值仍查库，账号值从当前API读取。
5. WeChatMessageStoreApi/WeChatContactApi及原异常HLog.e保持原样，未用关闭日志冒充减少query。

## 行为回归

scripts/test_mention_bind_demand.py延续已有test_mention_binding_lookup.py的夹具，提取实际生产完整messageFromNative及绑定反射方法，编译真实WeChatMessage/Types/ParsedMessage、真实MentionHighlightScope、新生产MentionBindingLookup；DB stub计数。

保留原3000次空source enrichment、继承/Getter/失效反射/metadata上限128/未知字段/图片和私聊跳过/app subtype和嵌套引用等断言；增加3000次完整原生source转换零DB，正文/atuserlist变更即读，空source/空正文恢复查询；实际helper验证native ranges零昵称load、fallback alice/alice/bob只加载2次及下次重新加载。

执行：Linux已有/tmp/pl-kotlin-libs时 `python3 scripts/test_mention_bind_demand.py`。
本机仅Python语法和精确patch回放验证；本机未运行Gradle/JVM编译。远端JVM由lead集成执行并记录实际结果，完整APK编译和设备帧耗时/效果待lead验证。

此优化保证所述分支的查询次数减少，不承诺全量20条server-ID日志消失或具体帧率收益。
