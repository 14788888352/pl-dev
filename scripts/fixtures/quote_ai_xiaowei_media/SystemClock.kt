package android.os

object SystemClock {
    @Volatile var offset = 0L
    @JvmStatic fun elapsedRealtime(): Long = System.nanoTime() / 1_000_000L + offset
}
