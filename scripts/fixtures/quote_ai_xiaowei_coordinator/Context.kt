package android.content

import java.io.File

object HostVersion { var name: String? = "8.0.80"; var code = 3220L }
class PackageInfo {
    val versionName = HostVersion.name
    val longVersionCode = HostVersion.code
    val versionCode = HostVersion.code.toInt()
}
class PackageManager { fun getPackageInfo(name: String, flags: Int) = PackageInfo() }
open class Context(
    val cacheDir: File,
    val classLoader: ClassLoader = Context::class.java.classLoader,
    val packageName: String = "com.tencent.mm"
) { val packageManager = PackageManager() }
