package t.mma.preferences
object HchatStorage {
    val stores = mutableMapOf<String, android.content.SharedPreferences>()
    fun preferences(context: android.content.Context, name: String) = stores.getOrPut(name) { android.content.SharedPreferences() }
    fun storageDir(context: android.content.Context) = java.io.File(System.getProperty("java.io.tmpdir"), "panel-fixture-unused")
}
