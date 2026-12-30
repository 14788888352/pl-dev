package t.mma.utils

object HLog {
    val errors = mutableListOf<Throwable>()
    val messages = mutableListOf<String>()

    @JvmStatic
    fun reset() {
        errors.clear()
        messages.clear()
    }

    @JvmStatic
    fun e(message: String, throwable: Throwable) {
        messages += message
        errors += throwable
    }
}
