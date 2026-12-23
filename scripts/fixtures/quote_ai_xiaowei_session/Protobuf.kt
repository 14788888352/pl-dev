package com.tencent.mm.protobuf
open class f {
    fun toByteArray(): ByteArray = encode()
    protected open fun encode(): ByteArray = ByteArray(0)
}
