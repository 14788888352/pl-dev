# 小微媒体下载行为夹具

范围仅微信 8.0.80 / 3220；此夹具不加载 APK、JNI、真实网络服务、用户数据库或真实资源凭据。

固定普通 DEX 的描述证据：

- `classes11`：`l0.a(String,String,String,String,long,k0):void`；静态单例 `l0.b:l0`。
- `classes11`：`k0` 是无方法 marker；`uy.b(AtomicBoolean,String[],CountDownLatch)` 构造。
- `classes11`：`ZIDL_F2KhLrsEK.ZIDL_AX(Object,boolean,byte[])` code_item `0x59a5b0`，先 cast k0，再硬 cast uy.b，写 a/b/c，调用 countDown；因此没有 Proxy/SAM 回调。
- `classes12`：`z6.E(String):InputStream` code `0x4cdc18`；`z6.k(String):long` code `0x4ce364`，均 static。
- `classes15`：`graphics.e.d(String,BitmapFactory.Options):Bitmap` static code `0x245358`。
- `classes13`：`fi5.n0.c(Class):fi5.m` static code `0x5f6c00`。
- `classes17`：`r72.z.Rj(String,String,int):int` instance code `0x51f86c`。

普通 DEX 与 Nice 参考的完整证据另存工作区 `hc-xiaowei-reference-evidence/media-review`。
实际使用生产 KavaReflector、compat 与 KavaRef 1.1.0 进行编译和行为执行，没有替换反射门面；另外使用真实 Android 36 SDK 对生产下载器与反射门面做独立类型检查。
Android BitmapFactory 被 header-only double 替换，覆盖生产代码的字节、尺寸和像素门槛，并不声称验证 Android 图片 decoder 的行为。
SystemClock 使用单调时钟加测试偏移，用于立即执行 120 秒截止测试。
