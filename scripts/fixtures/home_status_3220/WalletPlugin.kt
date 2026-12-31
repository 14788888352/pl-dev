package com.tencent.mm.plugin.wxpay

class g : com.tencent.mm.plugin.wxpay.api.IPluginWxPay {
    var current = com.tencent.mm.wallet_core.model.j1()
    override fun oh(): com.tencent.mm.wallet_core.model.j1 {
        check(nativeReady) { "native wallet account not ready" }
        return current
    }
    fun onAccountInitialized(context: android.content.Context) {}
    fun onAccountReleased(context: android.content.Context) {}
    companion object { var nativeReady = true }
}
