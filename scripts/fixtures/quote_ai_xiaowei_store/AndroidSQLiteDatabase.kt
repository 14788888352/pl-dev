package android.database.sqlite

import android.database.Cursor
import android.database.DatabaseErrorHandler
import storefixture.FixtureDb
import java.io.File
import java.io.IOException

/** Signature-only Android boundary; SQL still runs against the in-memory Python database. */
class SQLiteDatabase private constructor() : AutoCloseable {
    interface CursorFactory
    private var closed = false
    fun rawQuery(sql: String, args: Array<String>?): Cursor? {
        check(!closed)
        return FixtureDb.query(sql, args ?: emptyArray())
    }
    override fun close() {
        if (!closed) {
            closed = true; FixtureDb.readOnlyClosed++
            FixtureDb.readOnlyCloseFailure?.let { throw it }
        }
    }
    companion object {
        const val OPEN_READONLY = 1
        const val NO_LOCALIZED_COLLATORS = 16
        @JvmStatic fun openDatabase(path: String, factory: CursorFactory?, flags: Int,
                                   handler: DatabaseErrorHandler): SQLiteDatabase {
            check(factory == null && File(path).canonicalPath == File(FixtureDb.root, "ChatBot/chatbot_message.sqlite3").canonicalPath)
            check(flags == (OPEN_READONLY or NO_LOCALIZED_COLLATORS))
            check(File(path).isFile) { "Read-only open must not create a missing database" }
            if (FixtureDb.failReadOnlyOpen) throw IOException("synthetic read-only open failure")
            FixtureDb.readOnlyOpened++
            FixtureDb.readOnlyFlags = flags
            return SQLiteDatabase().also {
                // A custom no-op handler must not invoke Android's default delete-on-corruption policy.
                handler.onCorruption(it)
                check(File(path).isFile)
            }
        }
    }
}
