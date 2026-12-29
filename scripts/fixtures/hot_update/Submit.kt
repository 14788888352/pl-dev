package sn0
class n {
    companion object {
        var nativeRequests = 0
        @JvmStatic fun d(file: java.io.File): Int { nativeRequests++; return 0 }
        @JvmStatic fun d(path: String): Int = 12
        @JvmStatic fun d(file: java.io.File, unrelated: Boolean): Int = 13
    }
}
