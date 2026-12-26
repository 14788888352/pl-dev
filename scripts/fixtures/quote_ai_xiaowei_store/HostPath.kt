package com.tencent.mm.vfs

import storefixture.FixtureDb

class t7 {
    companion object {
        var overridePath: String? = null
        @JvmStatic fun b(key: String): String {
            check(key == "chatbot")
            FixtureDb.pathFailure?.let { throw it }
            return overridePath ?: FixtureDb.root.absolutePath
        }
    }
}
