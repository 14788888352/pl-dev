package t.mma.dexkit

import android.app.Application

object DexMethodCache {
    fun runtimeKey(app: Application, loader: ClassLoader): String = "test-dex-key"
}
