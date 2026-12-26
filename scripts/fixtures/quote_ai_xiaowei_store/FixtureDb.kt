package storefixture

import android.database.Cursor
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.IOException
import java.lang.reflect.Proxy
import java.util.Base64

object FixtureDb {
    lateinit var root: File
    lateinit var process: Process
    lateinit var input: BufferedWriter
    lateinit var output: BufferedReader
    val queries = mutableListOf<Pair<String, List<Any?>>>()
    var cursorOpened = 0
    var cursorClosed = 0
    var coreCreated = 0
    var coreClosed = 0
    var nativeQueries = 0
    var readOnlyOpened = 0
    var readOnlyClosed = 0
    var readOnlyFlags = 0
    var failReadOnlyOpen = false
    var queryError = false
    var nullCursor = false
    var opened = true
    var failConstructor = false
    var constructorFailure: Throwable? = null
    var wrapperFailure: Throwable? = null
    var stateFailure: Throwable? = null
    var pathFailure: Throwable? = null
    var readOnlyCloseFailure: Throwable? = null
    var cursorFailure = ""
    var alterBlob = false
    var flipCurrent: (() -> Unit)? = null
    var beforeQuery: ((String) -> Unit)? = null

    fun start(python: String, bridge: String) {
        process = ProcessBuilder(python, "-B", bridge).redirectError(ProcessBuilder.Redirect.INHERIT).start()
        input = process.outputStream.bufferedWriter(Charsets.UTF_8)
        output = process.inputStream.bufferedReader(Charsets.UTF_8)
    }

    fun stop() {
        input.close()
        check(process.waitFor() == 0)
    }

    fun encode(value: Any?): String = when (value) {
        null -> "N"
        is Number -> "I$value"
        is ByteArray -> "B" + Base64.getEncoder().encodeToString(value)
        else -> "S" + Base64.getEncoder().encodeToString(value.toString().toByteArray(Charsets.UTF_8))
    }

    private fun decode(value: String): Any? = when (value[0]) {
        'N' -> null
        'I' -> value.substring(1).toLong()
        'B' -> Base64.getDecoder().decode(value.substring(1))
        'S' -> String(Base64.getDecoder().decode(value.substring(1)), Charsets.UTF_8)
        else -> error("Unexpected fixture value")
    }

    private fun request(command: String, sql: String, args: Array<out Any?>): Pair<Int, List<List<Any?>>> {
        val encodedSql = Base64.getEncoder().encodeToString(sql.toByteArray(Charsets.UTF_8))
        input.write((listOf(command, encodedSql) + args.map(::encode)).joinToString("\t") + "\n")
        input.flush()
        val header = (output.readLine() ?: error("SQLite fixture ended")).split('\t')
        if (header[0] == "ERR") throw IOException(decode(header[1]).toString())
        check(header[0] == "OK")
        val rows = List(header[2].toInt()) { output.readLine().split('\t').map(::decode) }
        return header[1].toInt() to rows
    }

    fun execute(sql: String, vararg args: Any?) { request("E", sql, args) }

    fun query(sql: String, args: Array<out Any?>): Cursor? {
        queries += sql to args.toList()
        check(sql.startsWith("SELECT ")) { "Store must only SELECT" }
        beforeQuery?.invoke(sql)
        if (queryError) throw IOException("synthetic ordinary query failure")
        if (nullCursor) return null
        val (columns, rows) = request("Q", sql, args)
        cursorOpened++
        var position = -1
        var closed = false
        return Proxy.newProxyInstance(Cursor::class.java.classLoader, arrayOf(Cursor::class.java)) { _, method, params ->
            if (method.name == "close") {
                if (!closed) { closed = true; cursorClosed++ }
                null
            } else {
                check(!closed) { "Cursor used after close" }
                if (method.name == cursorFailure) throw IllegalStateException("synthetic cursor failure")
                when (method.name) {
                    "moveToFirst" -> { position = 0; rows.isNotEmpty() }
                    "moveToNext" -> { position++; position < rows.size }
                    "getColumnCount" -> columns
                    "isNull" -> rows[position][params!![0] as Int] == null
                    "getLong" -> (rows[position][params!![0] as Int] as? Number)?.toLong() ?: 0L
                    "getString" -> rows[position][params!![0] as Int]?.toString()
                    "getBlob" -> {
                        flipCurrent?.invoke()
                        val blob = rows[position][params!![0] as Int] as? ByteArray
                        if (alterBlob) blob?.copyOf((blob.size - 1).coerceAtLeast(0)) else blob
                    }
                    "isClosed" -> closed
                    "toString" -> "FixtureCursor"
                    else -> error("Unexpected Cursor method ${method.name}")
                }
            }
        } as Cursor
    }

    fun reset(path: File) {
        input.write("RESET\n"); input.flush()
        check(output.readLine() == "OK\t0\t0")
        root = path
        queries.clear(); cursorOpened = 0; cursorClosed = 0
        coreCreated = 0; coreClosed = 0; nativeQueries = 0
        readOnlyOpened = 0; readOnlyClosed = 0; readOnlyFlags = 0; failReadOnlyOpen = false
        queryError = false; nullCursor = false
        opened = true; failConstructor = false; constructorFailure = null; wrapperFailure = null
        stateFailure = null; pathFailure = null; readOnlyCloseFailure = null
        cursorFailure = ""; alterBlob = false; flipCurrent = null; beforeQuery = null
        execute("CREATE TABLE chatbot_message(localId INTEGER PRIMARY KEY,dialogueId INTEGER,traceMsgid TEXT,userQaSeq INTEGER,direction INTEGER,type INTEGER,svrid INTEGER,cardWrapListData BLOB)")
    }

    fun add(id: Long, dialogue: Long = 77, trace: String = "trace-a", sequence: Long? = 0,
            direction: Int = 0, type: Int = 30, server: Long = 501, blob: Any? = text(dialogue, server, "answer")) {
        execute("INSERT INTO chatbot_message VALUES(?,?,?,?,?,?,?,?)", id, dialogue, trace, sequence, direction, type, server, blob)
    }

    fun text(dialogue: Long = 77, server: Long = 501, text: String = "answer"): ByteArray =
        "T|$dialogue|$server|$text".toByteArray(Charsets.UTF_8)
    fun image(dialogue: Long = 77, server: Long = 601): ByteArray =
        "I|$dialogue|$server|https://fixture.invalid/resource".toByteArray(Charsets.UTF_8)
}
