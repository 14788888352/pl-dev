package android.content.pm

class PackageInfo { var versionName = "8.0.80"; var versionCode = 3220; val longVersionCode get() = versionCode.toLong() }
class PackageManager { val info = PackageInfo(); fun getPackageInfo(name: String, flags: Int) = info }
