package android.content.pm
class PackageInfo { var versionName: String? = "8.0.80"; var versionCode = 3220 }
class PackageManager {
    fun getPackageInfo(name: String, flags: Int) = info
    companion object { var info = PackageInfo() }
}
