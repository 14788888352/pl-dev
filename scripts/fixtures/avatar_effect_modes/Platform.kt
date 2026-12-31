package android.os

object SystemClock {
    var now = 0L
    @JvmStatic fun uptimeMillis(): Long = now
}
