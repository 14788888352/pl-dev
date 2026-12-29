package fi5
interface m
object n0 {
    @JvmStatic fun c(type: Class<*>): m? {
        val host = t.mma.hooks.items.quoteai.xiaowei.Host
        host.native("service-lookup")
        host.serviceFailure?.let { throw it }
        check(type == uy.l8::class.java)
        if (host.serviceMissing) return null
        // The target service's onCreate owns registration; the module must not write it.
        if (host.serviceRegisters && com.tencent.wechat.aff.chatbot.n8.a == null) {
            com.tencent.wechat.aff.chatbot.n8.a = h00.v.a
        }
        return uy.e3()
    }
}
