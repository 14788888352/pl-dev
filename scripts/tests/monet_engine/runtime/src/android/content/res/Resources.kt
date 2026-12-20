package android.content.res

class Configuration

class Resources {
    val displayMetrics: DisplayMetrics = DisplayMetrics()
    fun getIdentifier(name: String, type: String, packageName: String): Int = 0
    fun getColor(id: Int, theme: Any?): Int = id
    class DisplayMetrics { var density: Float = 1f }
    companion object { @JvmStatic fun getSystem(): Resources = Resources() }
}

class ResourcesProvider {
    companion object {
        @JvmField var failLoad: Boolean = false
        @JvmStatic fun loadFromApk(fd: android.os.ParcelFileDescriptor): ResourcesProvider {
            if (failLoad) throw IllegalStateException("loadFromApk failed")
            return ResourcesProvider()
        }
    }
}
