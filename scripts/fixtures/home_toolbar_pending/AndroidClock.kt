// Shares the real kotlinx.coroutines-test scheduler's clock, never sleeps.
package android.os
import t.mma.hooks.items.homesidepanel.original.RuntimeProbe
object SystemClock { fun elapsedRealtime(): Long = RuntimeProbe.now() }
