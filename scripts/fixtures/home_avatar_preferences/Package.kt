package android.content.pm
class PackageInfo(val versionName: String, val versionCode: Int)
class PackageManager(versionName: String, versionCode: Int) {
    private val info = PackageInfo(versionName, versionCode)
    fun getPackageInfo(packageName: String, flags: Int) = info
}
