package com.tencent.mm.ui

class LauncherUI : android.app.Activity() {
    override fun onResume() { instance = this; super.onResume() }
    companion object {
        private var instance: LauncherUI? = null
        var candidate: android.app.Activity? = null
        var calls = 0
        var failure: Throwable? = null
        fun reset() { instance = null; candidate = null; calls = 0; failure = null }
        @JvmStatic fun getInstance(): android.app.Activity? { calls++; failure?.let { throw it }; return candidate ?: instance }
    }
}
