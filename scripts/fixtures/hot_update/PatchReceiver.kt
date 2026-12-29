package f56

interface c { fun a(path: String): Int }

// Mirrors the verified control flow, not native Android service implementation:
// a -> virtual b -> zero starts service; nonzero preserves rejection callback.
open class b : c {
    var md5Computations = 0
    var validations = 0
    var binds = 0
    var serviceStarts = 0
    val rejections = mutableListOf<Pair<String, Int>>()
    override fun a(path: String): Int {
        md5Computations++
        val code = b(path, "fixture-md5")
        if (code == 0) { binds++; serviceStarts++ }
        else rejections += path to code
        return code
    }
    open fun b(path: String, md5: String): Int {
        val method = b::class.java.getDeclaredMethod("b", String::class.java, String::class.java)
        return t.mma.hooks.core.HookRegistry.fire(method, this, path, md5) { validations++; 0 } as Int
    }
    fun b(path: String): Int = 7
    fun b(path: String, wrong: Int): Int = 8
}
