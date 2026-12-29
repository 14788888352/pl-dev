package sn0

class v : f56.b() {
    var oldServiceStops = 0
    var reportCycles = 0
    override fun a(path: String): Int { oldServiceStops++; return super.a(path) }
    override fun b(path: String, md5: String): Int {
        val code = super.b(path, md5)
        reportCycles++
        return code
    }
}
