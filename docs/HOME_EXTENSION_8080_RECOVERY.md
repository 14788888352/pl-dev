# 首页扩展 8.0.80 / 3220 挂载恢复

## 结论与证据边界

已确认的入口缺口是：首页扩展仅识别 `ConversationListView`，而微信
`8.0.80 / versionCode 3220` 的 `MainUI.u0(Bundle)` 会按宿主条件选择旧
`ConversationListView` 或 `com.tencent.mm.ui.conversation.recycler.ConversationRecyclerView`。
选择现代列表时，旧列表被从父容器移除，原有 `setAdapter`、附着回调及首次扫描都无法给现代列表挂载首页扩展。
原有 `LauncherUI.onResume()` 也只刷新已存在的 Session，首次扫描早于列表创建时缺少恢复入口。

这解释了现代列表路径或错过首次挂载时为何没有首页扩展，但现有证据不足以把问题唯一归因于从 6.3.9 升级至 6.4.0。
首页扩展源码在 2026-12-16 的 `ea1eff7` 后未变，639→640 的首页扩展及相关混淆规则也没有对应变更。
没有故障手机的运行日志、灰度开关快照或本次修复的实机验收记录。

## 核验样本

| 样本 | 标识 |
| --- | --- |
| 微信 APK | `8.0.80 / 3220`，286320088 字节 |
| 微信 APK SHA-256 | `024c53bfc192c463d56b66a676d9133f6d5b1cdcd435601d02d4f6632a333152` |
| Hchat 成品 | `6.4.0 / 606`，提交 `e672c6733c64fcc2a90f755a97e6ceee4a69c91a` |
| Hchat APK SHA-256 | `f9027bac429a3c110bc04426829571471b240234025fedcc48e6adf9fc7edb3c` |
| 成品 mapping | 同一提交的 `Hchat-release-mapping-e672c6733c64fcc2a90f755a97e6ceee4a69c91a.txt.gz` |
| 成品编译器 | R8 9.0.32，mapping 格式 2.2 |

已有成品核验记录确认该 640 APK 的版本、签名、提交及结构；APK、mapping、宿主文件和反汇编输出仅作本地核验材料，不进入源码。

### R8 成品检查

640 的 `HomeExtensionFeature` 被横向合并进 `QuoteAiFeature -> ej.g0`；639 的 mapping 同样记录该合并。
640 DEX 仍保留 `home_extension` 分派值、`Hchat_home_extension_config`、原生列表及 Launcher 的反射字符串。
`HomeExtensionRuntime -> kh.d0` 及 Session 根视图 `kh.v` 都存在，根视图仍继承 Android `LinearLayout`，附着和分离方法描述符仍存在。
`install$4$1 -> kh.a0` 仍继承 `XC_MethodHook`，`afterHookedMethod(MethodHookParam):void` 描述符仍存在。
这些检查不支持“Feature 类被合并就是回归根因”的判断，因此本次没有增加 R8 keep 规则，也没有修改 Feature 注册或公共 API。

### 实际宿主接口

现代列表的头部委托 `ip5.n0.removeHeaderView(View):void` 在该 APK 中仅完成参数检查和空对象检查，然后返回，实际不移除 header。
不能将该方法当作可用的成对清理入口。
`ConversationRecyclerView.addHeaderView(View)` 调用 native adapter 时使用 `View.hashCode()` 作为整数类型 ID。

这里的 boolean 表示是否采用单项通知，并非是否通知。
真实 `qw5.n0.Z(View,int,boolean)` 中，`true` 分支调用 `f2.notifyItemInserted(int)`，`false` 分支调用 `f2.notifyDataSetChanged()`；
真实 `qw5.n0.t0(long,boolean)` 中，成功移除后的 `true` 分支调用 `notifyItemRemoved(int)`，`false` 分支调用 `notifyDataSetChanged()`。
`ConversationRecyclerView.addHeaderView(View)` 的宿主调用经 `qw5.n0.a0` 默认参数桥接到 `Z`，传入的通知选项同为 `false`。
本次直接调用 `Z(..., false)` / `t0(..., false)` 因此已经触发原生全量刷新，支持 onResume 后的延迟插入，无需额外重复调用 adapter 通知。

本次使用并核验以下准确描述符，全部通过宿主 ClassLoader 解析，不链接模块自身 AndroidX 类型：

| 用途 | 描述符 |
| --- | --- |
| adapter 就绪 | `ConversationRecyclerView.setAdapter(androidx.recyclerview.widget.f2):void` |
| 列表附着 | `ConversationRecyclerView.onAttachedToWindow():void` |
| 列表分离 | `ConversationRecyclerView.onDetachedFromWindow():void` |
| 添加 native header | `qw5.n0.Z(android.view.View,int,boolean):qw5.w` |
| native token 标识 | `qw5.c.getItemId():long`，`qw5.w` 实现该接口 |
| 移除 native header | `qw5.n0.t0(long,boolean):void` |
| 首页恢复 | `com.tencent.mm.ui.conversation.MainUI.onResume():void` |

## 改动

- 新增 `HomeExtension8080Host`，只在 `versionName == 8.0.80 && versionCode == 3220` 时解析和安装现代列表入口。
  版本信息读取失败会记录一次阶段错误并继续旧列表路径；其它版本继续既有入口和配置行为。
- 现代列表在 `setAdapter`、附着、`MainUI.onResume`、`LauncherUI.onResume` 及首次可见视图扫描时恢复挂载。
  Launcher 回调使用实际收到的 Activity 补扫，所有新增恢复均先检查运行时存活状态。
  挂载由主线程消息延后到宿主初始化之后执行；无有效 adapter 时等待后续入口，不改宿主灰度开关。
- Session 以 Android `View` 为 key；旧列表仍使用 `addHeaderView(root, null, false)`，仍安装原有会话行复用隔离。
  每个源视图的待挂载任务去重，每个相同 adapter 的 Session 重复恢复只触发渲染。
- 现代列表保存添加返回的 native token 的真实 `getItemId()`，与当时的 adapter 绑定。
  adapter 更换、设为空、稳定分离、功能关闭时，先释放 Session，再用该 token 的真实 ID 成对移除 header。
  同一帧分离又附着不会拆卸 Session，重复 close 不重复移除。
- 保留现代列表现有的 `LayoutParams` 对象与具体类型，仅更新宽高，避免渲染时强行替换为旧 `AbsListView.LayoutParams`。
  旧列表继续使用原有 `AbsListView.LayoutParams`。
- Session 释放具有独立关闭门控和幂等性；已排队的渲染、可见性观察及过期联系人结果在关闭后失效，防止旧 Session 复活监听。
- 新反射调用统一经 `KavaReflector.invokeOrThrow`；阶段日志展开 `InvocationTargetException` 的原始异常，每个阶段每个运行时只记录一次。
  全局关闭仍保留订阅、偏好监听、Hook、媒体、线程池及缓存的逐项容错释放。

## 回归与复核

三项回归入口：

```text
python -B scripts/test_home_extension_8080_regression.py
python -B scripts/test_home_extension_shutdown.py
python -B scripts/tests/home-extension-recycle/run.py
```

专项回归直接编译生产 `HomeExtension8080Host`，并逐字提取生产挂载、恢复、解绑、Session 释放和渲染队列门控执行 JVM 行为断言。
模拟边界为 Android/Xposed/宿主类；检查精确版本门控、adapter 延迟就绪、重复恢复去重、native token 标识、adapter 替换/清空、稳定分离/重新附着、旧列表入口、原始异常只记录一次、销毁门控、布局参数保留及释放后队列失效。
关闭回归继续注入释放失败验证后续资源仍释放，并新增现代 header 的释放检查。
回收回归继续验证模块 header 及子视图不会进入宿主会话行复用、宿主行保持原行为、嵌套 adapter 解包和 Hook 去重。

专项回归可额外读取真实文件进行静态核验：

```text
python -B scripts/test_home_extension_8080_regression.py --wechat-apk <微信8.0.80.apk> --release-apk <Hchat-release-signed.apk> --mapping <同提交mapping.txt.gz>
```

宿主核验固定上述 APK SHA-256，检查七项方法 ABI 及无效委托移除的指令指纹。
成品核验读取提供的 mapping 与实际 DEX，检查运行时、Android 根视图、Xposed 回调描述符；当前本地样本是修复前的 640 成品，只用于确认旧成品的 R8 边界，不能当作本次修改已通过正式 R8 构建的证明。

本次不运行本地 Gradle；正式提交、签名构建及新成品核验由主代理统一完成。
本机 adb 无设备，尚未覆盖手机上的实际灰度路径、滑动/测量表现、后台恢复和媒体播放；这些需对新成品做实机确认。

## 本地执行结果

- `test_home_extension_8080_regression.py` 通过，包含生产 Kotlin/JVM 行为、真实微信 APK SHA/七项 ABI/无效移除委托指纹，以及修复前 640 APK 的 R8/Android/Xposed 边界核验。
- `test_home_extension_shutdown.py` 通过，包含主线程调度、幂等关闭和各项释放失败隔离，以及现代 header 的成对清理。
- `scripts/tests/home-extension-recycle/run.py` 首次代理执行时缺少 `JSON_JAR`，随后主代理补齐依赖复跑整个入口通过，包括生产回收隔离、透明度断言及所附面板编辑器/SDK 套件。
- 主代理在 Windows 最终复跑三项首页入口均通过；测试显式使用 UTF-8，临时 Kotlin 输出使用 classes 目录并按平台拼接 classpath，生产代码不作测试平台替换。
- 未运行本地 Gradle、Android 模拟器或手机测试；本次修复后的 R8 构建及新 APK 核验交由主代理统一完成。
