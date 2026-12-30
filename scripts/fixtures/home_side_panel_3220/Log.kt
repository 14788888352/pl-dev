package t.mma.utils
object HLog {
    val errors = mutableListOf<Throwable>(); val messages = mutableListOf<String>()
    fun e(message: String, error: Throwable) { messages += message; errors += error }
    fun w(message: String) { messages += message }
    fun i(message: String) { messages += message }
}
