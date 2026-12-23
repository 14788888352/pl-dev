package fi5

interface m

class n0 {
    companion object {
        @JvmField var service: m = r72.z()
        @JvmStatic fun c(token: Class<*>): m {
            check(token == u72.v::class.java)
            return service
        }
    }
}
