package t.mma.utils

object HLog {
    val errors = mutableListOf<Throwable>()
    val messages = mutableListOf<String>()
    fun i(message: String) { messages += message; println(message) }
    fun e(message: String, error: Throwable) { errors += error; System.err.println("$message: $error") }
}
