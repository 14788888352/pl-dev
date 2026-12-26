package com.tencent.wcdb.core

import java.io.File
import java.io.IOException
import storefixture.FixtureDb

class Database(val path: String) {
    companion object {
        // Exact extra overload from the real 8.0.80 Database, not exercised JNI.
        @JvmStatic private external fun isOpened(handle: Long): Boolean
    }
    init {
        FixtureDb.constructorFailure?.let { throw it }
        if (FixtureDb.failConstructor) throw IOException("synthetic ordinary open failure")
        check(File(path).absolutePath == File(FixtureDb.root, "ChatBot/chatbot_message.sqlite3").canonicalPath)
        FixtureDb.coreCreated++
    }
    fun isOpened(): Boolean {
        FixtureDb.stateFailure?.let { throw it }
        return FixtureDb.opened
    }
    fun close() { FixtureDb.coreClosed++; error("Store must not close a path-shared host pool") }
}
