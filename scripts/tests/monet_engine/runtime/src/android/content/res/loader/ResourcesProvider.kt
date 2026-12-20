package android.content.res.loader

class ResourcesProvider {
    companion object {
        @JvmField var failLoad: Boolean = false
        @JvmStatic fun loadFromApk(fd: android.os.ParcelFileDescriptor): ResourcesProvider {
            if (failLoad) throw IllegalStateException("loadFromApk failed")
            return ResourcesProvider()
        }
    }
}
