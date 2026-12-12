# 分支作者：集中名单、心形头像墙与追加通道

## 设置入口与交互

设置关于区域的“分支作者”整行显示“点击查看详情”并支持点击，使用独立透明 Dialog 窗口承载**居中半屏近方形卡片**。原设置页保留可见并加 55% 暗遮罩，卡片为黑底、整周圆角细框、顶部“合影留念”和底部玫瑰色描边“点击头像查看昵称 · 双指缩放”。默认没有全屏展示，也没有新增全屏入口。
尺寸由同文件纯函数 `BranchAuthorsDialogSizePolicy.fit(availableWidthDp, availableHeightDp)` 决定：输入为 safeDrawing 扣除系统安全边距后的可用区域；竖屏宽度为 `min(420dp, availableWidth - 2×18dp)`，高度为 `min(width×1.05, availableHeight×0.55)`；极窄区域侧边距降为可用宽 10%；短横屏再将宽度收窄到 `height/1.05`，整张卡片均在安全区域内。无效尺寸返回零大小而不产生负数或溢出。
心形**仅作为头像圆心排布的几何约束**；Canvas 不绘制大心形填色、心形轮廓或内部第二层边框，无成员或加载失败时也不绘制心形。两人成员仍保留较大的双上瓣头像，增加成员继续沿用既有自适应布局。
双指在 1～4 倍间缩放，拖动平移，双击或点击底部提示复位；每次进入随机布置，查看资料卡和缩放时沿用当前 seed，头像位置保持稳定。
点击圆头像显示同色系作者资料卡，包含金色皇冠、转动渐变头像环、星光和完整昵称；资料卡头像随当前卡片尺寸缩小，内容短时自然收紧并居中，长昵称及短横屏内容使用有界 ScrollView 滚动，避免固定 500dp 容器产生顶部对齐留白。
关闭资料卡返回当前墙缩放位置；返回键、左上返回和卡片外点击均先关闭当前资料卡／成员列表，再退出整个作者弹窗。右上“成员”按钮提供按昵称选择路径，便于大量成员、小头像及无障碍使用。
图片读取在 IO 线程通过 `runInterruptible` 可取消执行，退出释放页面引用；资源读取失败显示可点击的“点击重试”，经 `View.onRetry` 增加 Dialog 的加载 attempt 后重新调用原 `BranchAuthorCatalog.load(application)`，加载中停用重复重试，成功／加载中移除旧错误点击回调。
皇冠动画仅在已附着、可见、窗口有焦点且系统动画开启时运行，离开或隐藏及时停止。
界面仅访问模块打包资产；Catalog 优先使用模块类加载器读取作者资源，包上下文资产读取作为回退，具体实现由 `BranchAuthorCatalog` 集中负责。原有微信消息、选人记忆、艾特提示、背景、悬浮标题栏和共享 API 均保持原逻辑。

## 数据与资源

名单的唯一来源是 `app/src/main/assets/branch_authors/members.json`，UTF-8 JSON，当前结构：

```json
{
  "schemaVersion": 1,
  "members": [
    {"id": "langlang", "nickname": "浪浪", "avatar": "langlang.webp"},
    {"id": "wu-shi-tian-kong", "nickname": "雾是天空想流泪", "avatar": "wu-shi-tian-kong.webp"}
  ]
}
```

- `id` 是成员稳定身份，唯一、区分于数组下标；使用 1～64 个小写 ASCII 字母、数字或连字符，首字符为字母或数字。
- `nickname` 是展示昵称，保留 Unicode 和有意输入的空格；1～80 个字符，至少包含可见内容，排除控制字符。
- `avatar` 是资源目录内的安全 WebP **文件名**，例如 `langlang.webp`，不是绝对路径、URL 或 `avatars/` 子路径。
- 头像与清单一起打包到 APK；头像缺失时，UI 应保留成员与昵称并显示占位，不能直接丢掉名单条目。
- 新增成员只追加清单，不把昵称/头像对应关系再复制到 Kotlin、Compose 或另一份维护表。
- 集中清单与运行时 `BranchAuthorCatalog` 的人数上限统一为 **499 人**；CLI 可把 498 人追加为 499 人，已满 499 人时以非零退出并保持原资产字节；已有超过 499 人的失效清单也停止追加。
- 初始两张图片按用户指定的第二/三图对应“浪浪”和“雾是天空想流泪”，均为 512×512 WebP；第三张长截图先选中间插画区、去除白边与聊天气泡，再中心裁方，运行时统一取中圆形显示；此处的 CLI 是后续追加使用的统一处理通道。

## 纯 Kotlin 几何契约

`app/src/main/java/t/mma/ui/miuix/BranchAuthorLayout.kt` 只依赖 Kotlin/JDK，package 为 `t.mma.ui.miuix`，无 Android、Compose、资源访问、时钟或外部状态：

```kotlin
internal object BranchAuthorLayout {
    data class AvatarSlot(
        val memberIndex: Int,
        val x: Float,
        val y: Float,
        val radius: Float
    )
    data class HeartPoint(val x: Float, val y: Float)

    fun arrange(count: Int, width: Float, height: Float, seed: Long): List<AvatarSlot>
    fun outlinePoints(width: Float, height: Float): List<HeartPoint>
    fun contains(
        x: Float, y: Float, width: Float, height: Float, radius: Float = 0f
    ): Boolean
}
```

坐标和半径单位均为 **px**，原点为画布左上角。返回列表的每项 `memberIndex` 索引原始集中名单，`0 until count` 中每个索引恰好出现一次；列表顺序本身不是成员身份。头像圆心使用 `x/y`，直径 `radius * 2`，左上角 `x - radius`、`y - radius`。

### 形状、填充与边界

1. 心形采用经典参数方程：
   `x = 16 sin³(t)`，`y = -(13 cos(t) - 5 cos(2t) - 2 cos(3t) - cos(4t))`。
2. 在一个周期采样 240 点形成轮廓；等比例缩放居中，整体保留约 3.5% 的画布边距。心形保持比例，超宽/超高画布使用居中的最大可用心形，而不是拉伸变形。
3. `outlinePoints` 保留为几何回归和边界验证接口，返回与装填相同的多边形 px 点集；若验证工具连线需**自行 close**。当前 UI 不调用它绘制心形背景或轮廓。
4. `contains(..., radius)` 使用点在多边形内判定及点到**线段**的最短距离，校验整个圆，而不仅是圆心或包围盒，也覆盖上方凹口和底端。
5. 单成员以最大内切圆为基准加入极小有界种子扰动；双成员专项求左右上瓣的较大对称内切圆，并加入有界的种子扰动，避免两人被通用密集算法缩成两个小点。
6. 三人及以上使用种子决定相位的六角装填，二分寻找可放足全员的较大半径；只保留真实成功的半径快照。候选有余量时使用最远点采样（FPS）覆盖全心形，绝不按左上扫描顺序截断。
7. 装填中心留有几何间隙和轮廓余量，再施加小幅有界随机抖动；最后以同一随机源 Fisher–Yates 洗牌成员索引。抖动上限小于预留量，因此头像圆不会交叠或穿过轮廓。
8. 同 `count/width/height/seed` 返回完全稳定的结果；改变种子重排位置/成员。传入 Java 随机源前混合全部 64 位种子，避免 Long 极值与 0/-1 因 48 位截断直接同序。等比例改变画布尺寸只等比例缩放坐标，不重新随机身份。

### 数量与退化画布

- `count <= 0` 返回空列表；回归覆盖 `0..499` 所有数量。
- `width/height <= 0`、NaN、正负 Infinity：保留 count 个一一映射槽位，半径为 0，坐标为有限的可用轴中心或 0。
- 正常正尺寸返回正半径；极小但可表示的画布仍使用相同归一化几何。
- 对 Float 次正规数或极端长宽比，若像素精度已不足以区分圆心，会退化为 count 个有限零半径槽位，避免 NaN/Infinity 或可见圆交叠。测量完成前 UI 可暂不绘制零半径槽位，不能用这一退化结果丢弃成员。

### UI 稳定性接入

- 页面进入时生成并保存一个 seed；使用 `remember(count, widthPx, heightPx, seed)` 或等价布局缓存。
- `seed` 不含当前时间、帧时间、角度、缩放倍率或 recomposition 次数。
- 头像与命中区域使用同一个 viewport；整体缩放/平移只修改父层变换，不将角度/缩放反馈给 `arrange`。当前墙只画头像圆及头像细边，整卡边框与标题／底部提示固定在卡片坐标中。
- 若昵称显示在头像圆外，昵称文本的测量与防遮挡由 UI 层负责，几何半径只描述头像圆；别把昵称文字额外叠加后声称几何引擎承诺了文字不交叠。

## 一句话追加成员

用户可直接说：

> 分支作者添加成员（头像）（昵称）

这是**开发维护指令**，由有仓库操作工具的代理将用户提供的头像落到本地，再实际运行下面的脚本、检查差异、执行回归并按项目获准的构建通道出包；它不是 APK 中的自然语言运行期入口，更不是模型在运行期凭一句话自动修改已安装 APK。只有脚本运行成功且修改实际进入构建产物后，新成员才会出现在更新后的应用中。

```sh
python scripts/add_branch_author.py \
  --avatar "/本地/成员头像.png" \
  --nickname "新成员昵称" \
  --id "new-member"
```

Windows PowerShell 可写成一行：

```powershell
python scripts/add_branch_author.py --avatar "C:\图片\新成员.jpg" --nickname "新成员昵称" --id "new-member"
```

脚本要求 Python 3.10+ 与 Pillow（`python -m pip install Pillow`）。`--id` 可省略：昵称含 ASCII 字母/数字时使用清洗后的 slug，纯中文等昵称使用 `author-<昵称 SHA-256 前12位>`。同昵称默认 ID 稳定，重复执行会因已有 ID 返回非零并保持原数据；确实同名的不同成员应显式给不同稳定 ID。ID 含路径分隔符、点号、大小写混用或系统保留文件名时返回非零。

默认目标为当前脚本所属仓库的 `app/src/main/assets/branch_authors/`，与 shell 当前目录无关。测试/迁移可指定 `--assets-dir <目录>`；该目录须已存在并含有效 schemaVersion 1 的 `members.json`，脚本不会在任意新目录悄悄初始化空名单。

### 图像处理及写入顺序

1. 校验源文件、非空且不超过 20 MiB，完整解码校验，像素不超过 2400 万；动画只取首帧。
2. 应用 EXIF 方向后中心裁为正方形，下采样到最长 512px，绝不放大小图；使用 Pillow LANCZOS。
3. 编码为 WebP，去除 EXIF/ICC/XMP 等来源元数据；输出最多 128 KiB，必要时降低质量并继续下采样，保留有效透明通道。
4. 获取资源目录的独占 `.members.lock`；校验清单版本、字段、人数上限、重复键、已有 ID/头像唯一性和安全文件名；拒绝 NaN/Infinity 等非标准 JSON 数值，以及已被旧成员引用的目标头像名（包括旧图恰好缺失的情况）。持锁后检查人数，阻止并发追加越过 499 人，保留所有原成员、原顺序与已有附加字段。
5. 在相同文件系统内写临时头像与新 JSON，flush/fsync；发布完整头像（独占链接，绝不覆盖旧图），然后以 `os.replace` 原子替换清单。**清单替换是提交点**，读者始终看到完整旧 JSON 或完整新 JSON，新增引用对应的完整头像已先到位。
6. 常规失败会删除临时文件及未提交头像并释放锁，返回非零；并发脚本由锁串行化，检测到外部清单变化也会停止覆盖。
7. 硬断电/进程被强杀发生在两个文件发布之间时，可能留下一个未被引用的完整头像和锁；文件系统不支持跨两个文件的原子事务。确认没有追加进程后，维护者可核对清单再清理孤立头像/锁。脚本不会擅自删除锁或覆盖同名资产。

脚本**只写名单和新增头像**；默认不执行 Git commit、push、Gradle、远程操作或构建。标准输出返回实际新增成员 JSON，退出 0 才表示追加已完成。头像失败、重复 ID、失效清单或非法路径不产生成功结果。

## 回归与构建

纯 Kotlin 几何回归（直接编译生产文件并调用真实方法，无 Gradle）：

```sh
python scripts/test_branch_author_layout.py
# 可选：把证据写到仓库外
python scripts/test_branch_author_layout.py --report ../branch-author-layout-results.json
```

脚本复用项目既有离线编译工具发现逻辑，支持 `JAVA/JAVA_HOME`、`KOTLIN_LIB_DIR` 和祖先目录 `.toolchain`；仅使用已有 JDK/Kotlin，不下载依赖。源码直接作为编译输入，测试不是 Python 重写算法、不是提取部分方法，也不依赖 Android 桩。

覆盖：所有数量 `-1..499`；2/3/10/100/499 成员；7 组屏幕尺寸（含宽屏、长屏和微型尺寸）；6 个种子（含 Long 极值）；正负无效尺寸、NaN/Infinity、Float 极值/次正规数；完整索引映射、确定性、换种子、缩放不洗牌；两两圆距离；独立多边形边界采样；双人大上瓣与全心形覆盖。

完整页面真实 SDK 编译与独立资产/CLI 契约回归由配套脚本执行：

```sh
python scripts/check_branch_authors_sdk.py --offline
python scripts/test_branch_author_contract.py
python scripts/test_branch_authors_ui.py
python scripts/test_branch_author_dialog.py
python scripts/test_branch_author_resource_loading.py --apk /本地/正式签名.apk --json-jar /本地/android-json.jar
```

v5.9.8 实机反馈修复增加两项专项：

- 弹窗回归原样执行 `BranchAuthorsDialogSizePolicy`、关闭层与重试回调，覆盖 25,000 个窗口尺寸、极值及 112,518 条断言；两个临时负控分别恢复全屏、跳过资料层关闭，均需编译通过后在指定行为断言失败。
- 资源回归逐字节编译完整 `BranchAuthorCatalog`，使用真实本地 APK ZIP／目录 `URLClassLoader` 与 Android libcore `org.json` 的 JVM 移植实现；覆盖 25 场景、91 条断言，包括宿主包查询隐藏模块、单参入口使用定义模块 loader、模块 Context 兜底、同源锁定、严格 JSON 类型、缺图占位和中断关流；禁用类加载器优先的临时负控需触发隐藏包断言失败。
- 资源脚本仅使用已有依赖，支持 `ANDROID_JSON_JAR`／`JSON_JAR`／`--json-jar`、`BRANCH_AUTHORS_APK`／`--apk`，报告留在仓库外。
- 上述隐藏包场景由显式 Context 边界模拟，URLClassLoader 与 ZIP 读取是真实执行；位图边界记录真实输入的 SHA256，但 Android WebP 解码、当前设备包可见性与原生窗口调度仍属于实机边界。

追加成员后代理必须实际执行可用回归并记录结果，再遵守项目构建权限与频道同步规则，由主代理运行获准的构建通道。上面的 JVM/SDK 检查不是 APK、真机手势或视觉验收；头像/昵称显示、点击命中、父容器缩放平移、深浅主题仍需成品验收。禁止仅修改清单就声称更新已安装应用或完成构建。
