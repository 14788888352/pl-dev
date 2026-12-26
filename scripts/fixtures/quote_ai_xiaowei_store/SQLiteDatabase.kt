package com.tencent.wcdb.compat

import android.database.Cursor
import com.tencent.wcdb.core.Database
import storefixture.FixtureDb
import java.io.IOException

class SQLiteDatabase(val database: Database) {
    init { FixtureDb.wrapperFailure?.let { throw it } }
    fun rawQuery(sql: String, args: Array<Any?>): Cursor? {
        FixtureDb.nativeQueries++
        if (!database.isOpened()) throw IOException("native pool has not opened; reference routes to read-only baseline")
        return FixtureDb.query(sql, args)
    }
    fun close() { database.close() }
}
