# 语音转文字

默认关闭，独立开关位于语音分组及新功能聚合，复用同一Provider、配置与设置页，纳入已开启统计。配置Hchat_voice_to_text_config/enable使用HchatStorage，自动进入统一配置备份，无模块自管音频/识别文件。运行去重、候选队列和反射成员仅驻内存，不进入备份。

## 8.0.78逆向证据

用户目录/storage/emulated/0/Download/wechat8078_decoded/：

- smali_classes12/com/tencent/mm/ui/chatting/viewitems/bq.smali：O()返回false；n(h0,gk5.d,am5.d,String)是收到语音行绑定，am5.d.d→hn5.a.b取得当前原生e9对象。iq的O()为true，发送语音不安装此Hook。
- smali_classes11/com/tencent/mm/ui/chatting/viewitems/h0.smali：convertView是当前绑定行；am5/d及smali_classes8/hn5/a确认包装字段；im/c8的getMsgId及z0（field_isSend）确认身份和方向。
- smali_classes12/com/tencent/mm/ui/chatting/viewitems/nq.smali：o(e9)判断下载完成，c(int,gk5.d,e9,ak5.l2,boolean,int)走原生转换；普通请求调用vo.b(e9,true,position,0,scene)。ExtVoiceTransformTextClickEvent用于报告，并非识别请求，不直接发布该事件。
- smali_classes12/com/tencent/mm/ui/chatting/component/vo.smali：b(e9,ZIII)复用原生缓存、转换队列和异步识别，y0(msgId)判断排队；缓存结果通过VoiceTransTextCompletedEvent和原生刷新显示。Z1标志已展示转换时再次调用会取消展示，故自动入口必须跳过。gk5.d.c→manager.c.a(ak5.l2)取得当前聊天组件。

实现使用上述精确描述符并限制versionName=8.0.78，不运行DexKit扫描。反射成员在安装时统一验证并缓存，未确认版本不猜测适配。只核查了用户提供版本，没有其它版本兼容结论。

## 8.0.80/3220逆向证据

用户提供的 `wx8080-analysis.apk` DEX 与反汇编结果确认：

- `com.tencent.mm.ui.chatting.viewitems.gq.n(h0,wk5.d,qm5.d,String):void` 是收到语音行绑定入口，`gq.O():boolean` 固定返回 `false`；发送语音类 `nq.O():boolean` 返回 `true`，本功能只 Hook `gq.n`。
- `qm5.d.d:xn5.a`，再由 `xn5.a.b:com.tencent.mm.storage.f9` 取得当前消息；`com.tencent.mm.storage.f9` 继承 `xx0.q3 -> lm.d8 -> gg5.f0`。
- `lm.d8.getMsgId():long` 与 `lm.d8.getType():int` 是消息身份/类型入口，`lm.d8.field_isSend:int` 是出站标志；8.0.80 的 `f9.z0():String` 不是出站标志，因此 profile 不调用 `z0()` 判断方向。
- `wk5.d.c` 是聊天组件管理器，按 `qk5.n2.class` 取得 `com.tencent.mm.ui.chatting.component.gp`；`gp.y0(long):boolean` 判断转换是否已在队列，`gp.w0(f9,boolean,int,int,int):void` 是原生提交入口。
- `sq.a(f9,wk5.d):boolean` 检查转写结果是否已显示，`sq.p(f9):boolean` 检查语音是否下载完成；这两个入口与 `gp` 的 `y0/w0` 一起出现在 8.0.80 原生长按转文字链路中。

实现只接受精确的 `versionName=8.0.80` 与 `versionCode=3220`，不把 8.0.78 的 `e9/im.c8/vo/ak5.l2` 描述符带入 8.0.80。

## 双版本实现行为

- 8.0.78 使用 `bq.n(h0,gk5.d,am5.d,String)`，从 `am5.d.d -> hn5.a.b -> e9` 提取消息，使用 `im.c8.getMsgId/z0`、`nq.o(e9)`、`e9.Z1()`、`vo.y0` 与 `vo.b(e9,true,0,0,0)`。
- 8.0.80 使用 `gq.n(h0,wk5.d,qm5.d,String)`，从 `qm5.d.d -> xn5.a.b -> f9` 提取消息，使用 `lm.d8.getMsgId`、`field_isSend`、`sq.p(f9)`、`sq.a(f9,wk5.d)`、`gp.y0` 与 `gp.w0(f9,true,0,0,0)`。
- 两个 profile 均在绑定结束后进入同一主线程候选队列，延迟350ms检查行附着、显示、焦点、消息ID和网络，每500ms最多提交一条；出站、已显示转写、未下载、已在队列或无效行均跳过。
- 8.0.80 不主动下载语音，不创建识别网络接口，下载与识别仍交给微信原生组件；Hook 只覆盖收到语音的正常聊天行绑定，不扫描历史消息，不覆盖引用预览或其它灰度入口。
- 版本、类、字段、方法、返回类型、静态/实例属性均在安装时验证，未核验版本直接跳过；关闭功能会清理候选队列、行绑定和去重状态，已经提交给微信的原生任务不强制取消。

## 触发与成本

开关默认关闭时仅配置监听，不安装语音行Hook。开启后原生接收语音行绑定结束时记录候选，延迟350ms校验当前行附着、显示、焦点、消息ID及网络；已转换、已在原生队列、未下载、出站均跳过。采用原生组件b(message,true,0,0,0)，调用发生在主线程以遵守原生聊天组件线程语义，识别和下载交给微信原生异步系统，不在绑定内直接识别。手工转换保留原行为。

候选最多16条，每500ms最多提交一条；最近512个提交身份去重，绑定复用只检查当前行，不扫描消息列表。没有全局滚动监听、持续轮询或自建识别网络接口；无候选时无任务。弱引用行，关闭会清理未执行任务，已经提交给微信的任务不强制取消。原生缓存和历史转换结果仍由微信维护。

边界：首次开启后等语音行正常绑定触发，不主动刷新整页；未下载、离屏、失焦、断网候选跳过并允许后续绑定再检查，没有主动补下载或联网恢复轮询。已提交失败本进程最近512项内不自动重试，仍可手动转文字。进入聊天时绑定的历史收到语音也可触发，不扫描全量历史。初版只覆盖上述收到语音行入口，不保证其它灰度/引用预览路径。原生转换可能需要联网，并沿用微信服务的语言与识别能力。

## 验证

`python scripts/test_voice_to_text.py` 已通过 profile 合约、双版本包装抽取、生产源码 SDK 编译、队列生命周期和运行时销毁回归，输出四项 `PASS`；Windows runner 使用 `KOTLIN_LIB_DIR`、工作区 `.toolchain/folded-kotlin`、`JAVA`/工作区 JDK 与 `ANDROID_SDK_ROOT`/`ANDROID_HOME`，临时 classes 输出在工作区并自动清理。scripts/tests/config_backup/archive.py通过真实HchatStorage及HchatConfigBackup验证开关true/false往返和运行缓存排除。git diff --check通过。没有运行Gradle、没有构建APK、没有实际发语音或提交识别请求；原生文字呈现、识别成功率、实际布局及流畅度仍需新包实机验证，不能用桩测试代替实机验收。

这些检查验证源码 profile、局部运行时行为和 SDK 编译，不代表微信进程实测。
