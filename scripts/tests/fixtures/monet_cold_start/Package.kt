package android.content.pm
class PackageInfo {
    val versionName get() = PackageManager.version
    val longVersionCode get() = PackageManager.code
}
class PackageManager {
    companion object { var version = "8.0.80"; var code = 3220L }
    fun getPackageInfo(name: String, flags: Int) = PackageInfo()
}
