package android.content.pm

class PackageInfo {
    var versionName: String? = "8.0.80"
    var versionCode = 3220
    var longVersionCode = 3220L
}

class PackageManager(private val owner: String) {
    val info = PackageInfo()
    val queries = mutableListOf<String>()
    var missing = false
    fun getPackageInfo(name: String, flags: Int): PackageInfo {
        queries += name
        check(name == owner) { "Queried main/foreign package $name instead of current $owner" }
        check(!missing) { "Current package unavailable" }
        return info
    }
}
