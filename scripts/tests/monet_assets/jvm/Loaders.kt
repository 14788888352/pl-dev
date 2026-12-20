package android.content.res.loader

class ResourcesProvider {
    var closes = 0
    fun close() { closes++ }
}
class ResourcesLoader {
    var active = listOf<ResourcesProvider>()
    fun setProviders(next: List<ResourcesProvider>) { active = next }
    fun clearProviders() { active = emptyList() }
}
