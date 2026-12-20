package t.mma.utils

object HLog { fun e(message: String, error: Throwable) = println("LOG $message: ${error.message}") }
