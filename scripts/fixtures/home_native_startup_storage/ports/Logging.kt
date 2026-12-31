package t.mma.utils

object HLog {
    val errors = mutableListOf<String>()
    fun e(message: String, error: Throwable? = null) { errors += message + " " + error?.stackTraceToString() }
    fun w(message: String) {}
}
