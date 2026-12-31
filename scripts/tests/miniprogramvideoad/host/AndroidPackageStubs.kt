package android.content.pm
class PackageInfo { var versionName: String? = "8.0.78"; var versionCode = 3180 }
class PackageManager {
    val info = PackageInfo()
    fun getPackageInfo(name: String, flags: Int) = info
}
