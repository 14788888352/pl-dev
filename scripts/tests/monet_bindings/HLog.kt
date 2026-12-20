package t.mma.utils

// The desktop cache tests have neither a WeChat process nor an Xposed logger.
object HLog {
    var errors = 0
    fun e(message: String, cause: Throwable) {
        errors++
        println("$message: ${cause.javaClass.simpleName}")
    }
}
