package com.tencent.tinker.loader.shareutil
object ShareIntentUtil {
    val intents = mutableListOf<android.content.Intent>()
    var failures = 0
    @JvmStatic fun setIntentReturnCode(intent: android.content.Intent, code: Int) {
        if (failures > 0) { failures--; error("Injected native return-code setter failure") }
        intents += intent
        intent.putExtra("intent_return_code", code)
    }
}
