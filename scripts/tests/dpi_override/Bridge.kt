package t.mma.hooks.core

import org.luckypray.dexkit.query.FindMethod
import java.lang.reflect.Method

object BridgeManager {
    var attempts = 0
    var matches = emptyList<Method>()
    var onScan: (() -> Unit)? = null
    fun <T> withCurrentBridge(action: (BridgeManager) -> T) = action(this)
    fun findMethod(query: FindMethod): List<Match> {
        attempts++
        requireNotNull(query.matcher).also {
            check(it.modifiersMatcher != null && it.paramsMatcher != null && it.returnTypeMatcher != null)
            check(it.classMatcher?.usingStringsMatcher?.size == 2 && it.invokeMethodsMatcher != null)
        }
        onScan?.invoke()
        return matches.map(::Match)
    }

    class Match(private val method: Method) {
        fun getMethodInstance(loader: ClassLoader) = method
    }
}
