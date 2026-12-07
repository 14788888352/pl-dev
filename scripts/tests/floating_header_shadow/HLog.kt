package t.mma.utils

object HLog { fun e(message: String, error: Throwable) { error.printStackTrace(); throw AssertionError(message, error) } }
