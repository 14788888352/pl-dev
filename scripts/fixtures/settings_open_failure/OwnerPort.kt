package t.mma.ui.miuix

class EmbeddedComposeOwner {
    var destroyCalls = 0
    var throwOnDestroy = false

    fun destroy() {
        destroyCalls++
        if (throwOnDestroy) throw IllegalStateException("fixture owner destroy failure")
    }
}

class SettingsBackHandlerRegistry {
    var throwOnClear = false

    fun clear() {
        if (throwOnClear) throw IllegalStateException("fixture cleanup failure")
    }
}

class SettingsPageHostTag {
    var close: (() -> Unit)? = null
    var collapseAgent: (() -> Unit)? = null
}
