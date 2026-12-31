# 首页头像栏 Pending 回归边界

运行器只插入生产 `OriginalHomeSidePanelToolbar` 的完整 `refresh`、`setActive`、
`syncActive`、`onStatusChanged`、`requestProfileIfActive`、`refreshAccountIdentity`、
`close` 函数正文，以及原样实例字段、attach listener、FrameLayout 声明、
companion 常量和真正位于生产 init 内的 Native listener 注册语句。
状态模型与 `TextStatus` 同样来自生产声明，测试不会另写一份刷新算法。

- JVM 行为：真实 `kotlinx-coroutines-core/test 1.10.2`、`Job`、`SupervisorJob`、
  `StandardTestDispatcher`、`TestCoroutineScheduler`、取消与 `NonCancellable`。
- 明确 ports：Android View/Activity、绑定调度器时间的 `SystemClock`、Compose
  state/render、profile/native/contact IO、Native 主线程终态通知、账号 API、
  owner、图像缓存/网络与日志；通知 port 允许捕获并投递已排队旧 callback，
  直接检验 Toolbar 的 disposed gate，不依赖上游替它消除迟到通知。
- SDK37：同一份生产闭包，排除全部 Android fixtures 与运行断言，使用真实平台
  `android.jar` 编译；保留明确的 Compose/render 与项目服务 ports。
- 完整原版 UI/Compose 编译由 `test_wekit_panel_original.py` 负责；此处不声称
  Robolectric/ART、实际网络、真实 Native 服务或 Android 图像/绘制验收。

27 场景覆盖无需 layout 的 Loading/blank 后就绪、1.5s 节流、single pending、
最多 24 次（`0..34500ms`）且耗尽后静止、显式 layout 重新读取、三种终态、
原 Throwable/30s 日志节流、pause/detach/destroy、取消回卷期间 resume 的 owner、
非协作旧 IO 结果丢弃、账号切换与缓存先行退役、错账号结果拒收和无效 Activity；
额外检验 46s/94s（晚于初始 34.5s 预算）Native 终态通知无需 layout 恢复、
1000 次读取中通知合并一次、终态通知保留节流、pause 清 pending、resume 正常、
close 单次注销与排队事件无作用、close 时不可取消旧 IO 不重启。

```sh
python3 -B scripts/test_home_toolbar_pending.py
python3 -B scripts/test_home_toolbar_pending.py --mutant
python3 -B scripts/test_home_toolbar_pending.py --baseline d2e7d268 --mutant --work-dir /tmp/toolbar-pending-evidence
python3 -B scripts/test_home_toolbar_pending.py --pre-event-source /evidence/pre-event-source.kt --mutant
```

支持现有 `WEKIT_PANEL_TEST_DEPS`、`WEKIT_PANEL_ANDROID_JAR` / `ANDROID_JAR`、
`JAVA` / `JAVA_HOME`、`HCHAT_TEST_TMP`。额外 test artifact 使用本目录
`test-dependency.json` 的官方固定 URL/字节数/SHA256；`HOME_TOOLBAR_TEST_DEPS`
或 `--test-deps` 可指定缓存，缺失时自动准备，不修改原版依赖锁。

基线、接入通知前保留源码与 9 个变异必须先成功编译，再由指定场景以退出码
`42` 和准确 marker 拒绝；
编译错误、意外运行错误、超时和其它退出码均属于回归失败。
