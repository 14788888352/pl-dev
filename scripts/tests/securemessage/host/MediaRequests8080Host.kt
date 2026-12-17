package gd5

/** Synthetic 8.0.80 UploadMsgImg request owner, indexed MsgSource at zero-based 9. */
class o37 : com.tencent.mm.protobuf.e()

/** Synthetic 8.0.80 uploadvideo request owner, MsgSource field t/tag 15. */
open class a47 {
    @JvmField var t: String? = null

    fun op(operation: Int, args: Array<Any?>): Int = operation
}

/** Same MsgSource field name on a different owner for exact-class gate coverage. */
class OtherVideoRequest {
    @JvmField var t: String? = null
}
