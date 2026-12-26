package com.tencent.wcdb.core

import java.io.File
import java.io.IOException
import storefixture.FixtureDb

class Database(val path: String) {
    init {
        FixtureDb.constructorFailure?.let { throw it }
        if (FixtureDb.failConstructor) throw IOException("synthetic ordinary open failure")
        check(File(path).absolutePath == File(FixtureDb.root, "ChatBot/chatbot_message.sqlite3").canonicalPath)
        FixtureDb.coreCreated++
    }
    fun isOpened(): Boolean = FixtureDb.opened
    fun close() { FixtureDb.coreClosed++; error("Store must not close a path-shared host pool") }
}
