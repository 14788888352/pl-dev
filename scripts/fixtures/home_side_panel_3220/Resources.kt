package android.content.res
class Resources {
    val displayMetrics = Metrics()
    val configuration = Configuration()
    fun getIdentifier(name: String, type: String, packageName: String) = when(name) { "ih" -> 1; "gp" -> 2; "coz" -> 3; else -> 0 }
}
class Metrics { var density = 1f; var widthPixels = 1000 }
class Configuration { var uiMode = 0 }
