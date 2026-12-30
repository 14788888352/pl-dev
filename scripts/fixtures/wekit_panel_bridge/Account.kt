package t.mma.hooks.api.contact

class WeChatAccountApi {
    var fixtureId = "wxid_fixture"
    var fixtureProvinceFailure: Throwable? = null
    var fixtureProvinceStarted: java.util.concurrent.CountDownLatch? = null
    var fixtureProvinceContinue: java.util.concurrent.CountDownLatch? = null
    fun selfWxId(): String = fixtureId
    fun refreshSelfWxId(): String = fixtureId
    fun selfName(): String = "Fixture"
    fun province(): String {
        val continueRead = fixtureProvinceContinue
        fixtureProvinceStarted?.countDown()
        check(continueRead?.await(10, java.util.concurrent.TimeUnit.SECONDS) != false)
        fixtureProvinceFailure?.let { throw it }
        return "北京"
    }
    fun city(): String = "北京"
}
