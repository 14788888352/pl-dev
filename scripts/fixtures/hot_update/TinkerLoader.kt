package com.tencent.tinker.loader

import android.content.Intent
import com.tencent.tinker.loader.app.TinkerApplication
import com.tencent.tinker.loader.shareutil.Guard

class TinkerLoader {
    var internalCalls = 0
    var outerCalls = 0
    private fun tryLoadPatchFilesInternal(app: TinkerApplication, intent: Intent, guards: Array<Guard>) {
        internalCalls++
        intent.putExtra("fixture_patch_loaded", 1)
    }
    // Same name but wrong ABI; these are negative controls, not APK claims.
    private fun tryLoadPatchFilesInternal(app: TinkerApplication, intent: Intent) {}
    private fun tryLoadPatchFilesInternal(app: TinkerApplication, intent: Intent, guards: Guard): Boolean = true
    fun fixtureOuterTryLoad(app: TinkerApplication, intent: Intent): Intent {
        outerCalls++
        val guards = arrayOf(Guard())
        val method = javaClass.declaredMethods.single { it.name == "tryLoadPatchFilesInternal" && it.parameterCount == 3 && it.parameterTypes[2].isArray }
        t.mma.hooks.core.HookRegistry.fire(method, this, app, intent, guards) {
            tryLoadPatchFilesInternal(app, intent, guards)
            null
        }
        intent.putExtra("fixture_outer_cost", 42)
        return intent
    }
}
