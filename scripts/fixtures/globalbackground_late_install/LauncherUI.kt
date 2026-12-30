package com.tencent.mm.ui
class LauncherUI : android.app.Activity() {
    override fun onResume() { instance = this; super.onResume() }
    companion object {
        private var instance: LauncherUI? = null
        var candidate: android.app.Activity? = null
        var calls = 0
        fun reset() { instance = null; candidate = null; calls = 0 }
        @JvmStatic fun getInstance(): android.app.Activity? { calls++; return candidate ?: instance }
    }
}
