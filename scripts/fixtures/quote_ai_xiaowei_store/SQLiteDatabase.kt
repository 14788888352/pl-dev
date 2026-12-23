package com.tencent.wcdb.compat

import android.database.Cursor
import com.tencent.wcdb.core.Database
import storefixture.FixtureDb

class SQLiteDatabase(val database: Database) {
    fun rawQuery(sql: String, args: Array<Any?>): Cursor? = FixtureDb.query(sql, args)
    fun close() { database.close() }
}
