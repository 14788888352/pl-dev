package com.tencent.mm.protobuf

/** Synthetic subset of the indexed PB3 API used by the exact 8.0.80 image request. */
open class e {
    private val values = HashMap<Int, Any?>()

    fun getString(index: Int): String? = values[index] as? String

    fun set(index: Int, value: Any?) {
        values[index] = value
    }

    fun computeSize(): Int = values.size

    fun writeFields(output: Any?) = Unit
}
