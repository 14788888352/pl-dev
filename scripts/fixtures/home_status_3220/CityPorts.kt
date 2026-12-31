package t.mma.hooks.items.homesidepanel.original

class WeatherCityMatchResult
class HomeSidePanelCityIndex {
    fun matchLocation(province: String, city: String) = WeatherCityMatchResult()
}
object WeLogger {
    fun w(tag: String, message: String, error: Throwable?) {
        t.mma.utils.HLog.e("$tag $message", error)
    }
}
