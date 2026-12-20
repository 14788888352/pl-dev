package t.mma.utils

object HLog {
    val errors = mutableListOf<String>()
    fun e(message: String, error: Throwable?) { errors.add("$message $error") }
}
