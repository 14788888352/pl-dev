package mn3

interface p
class q {
    companion object {
        @JvmField var a = false
        var count = 0
        var afterQuery: (() -> Unit)? = null
        @JvmStatic fun a(callback: p?, refresh: Boolean, other: Boolean, scene: Int) {
            check(callback == null && refresh && !other && scene == 0)
            count++
            afterQuery?.invoke()
        }
    }
}
