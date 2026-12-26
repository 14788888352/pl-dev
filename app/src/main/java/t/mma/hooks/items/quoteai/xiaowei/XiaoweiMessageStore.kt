package t.mma.hooks.items.quoteai.xiaowei

import android.database.Cursor
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import t.mma.utils.KavaReflector
import java.io.File
import java.io.IOException

/**
 * Request-local, SELECT-only reader for the 8.0.80/3220 chatbot message schema.
 * Both input modes bind through the submitted random marker, never a report long.
 * The caller owns bounded polling and decides whether a result is final.
 */
internal class XiaoweiMessageStore(
    private val loader: ClassLoader,
    private val current: () -> Boolean
) : AutoCloseable {
    private data class Identity(val dialogue: Long, val trace: String, val sequence: Long)

    private val coreClass = storeStep(XiaoweiStoreStep.INTERFACE) { hostClass("com.tencent.wcdb.core.Database") }
    private val wrapperClass = storeStep(XiaoweiStoreStep.INTERFACE) { hostClass("com.tencent.wcdb.compat.SQLiteDatabase") }
    private val coreConstructor = storeStep(XiaoweiStoreStep.INTERFACE) {
        KavaReflector.findConstructor(coreClass, String::class.java)
            ?: throw IOException("小微 WCDB Database(String) 接口缺失")
    }
    private val wrapperConstructor = storeStep(XiaoweiStoreStep.INTERFACE) {
        KavaReflector.findConstructor(wrapperClass, coreClass)
            ?: throw IOException("小微 WCDB compat 构造接口缺失")
    }
    private val rawQuery = storeStep(XiaoweiStoreStep.INTERFACE) {
        KavaReflector.findMethod(wrapperClass, "rawQuery", String::class.java, Array<Any>::class.java)
            ?.takeIf { it.returnType == Cursor::class.java && !KavaReflector.isStatic(it) }
            ?: throw IOException("小微 WCDB rawQuery 接口变化")
    }
    private val isOpened = storeStep(XiaoweiStoreStep.INTERFACE) {
        KavaReflector.findMethod(coreClass, "isOpened")
            ?.takeIf { it.parameterCount == 0 && !KavaReflector.isStatic(it) && it.returnType == Boolean::class.javaPrimitiveType }
            ?: throw IOException("小微 WCDB isOpened 接口变化")
    }
    private val documentPath = storeStep(XiaoweiStoreStep.INTERFACE) {
        KavaReflector.findMethod(hostClass("com.tencent.mm.vfs.t7"), "b", String::class.java)
            ?.takeIf { KavaReflector.isStatic(it) && it.returnType == String::class.java }
            ?: throw IOException("小微文档目录接口变化")
    }

    private var closed = false
    private var started = false
    private var marker = ""
    private var baseline = 0L
    private var database: File? = null
    private var core: Any? = null
    private var reader: Any? = null
    private var schemaValidated = false
    private var identity: Identity? = null
    private var answerTrace: String? = null
    private var lastText: String? = null
    private var lastTextServerId = 0L
    private var lastImage: XiaoweiImage? = null

    /** Call before submitting the input containing [marker]. This object is single-use. */
    @Synchronized
    fun begin(marker: String) {
        requireActive()
        if (started) throw IOException("小微消息监听已开始")
        if (marker.length !in 16..128 || marker.isBlank() || marker.any { it == '\u0000' || it.isISOControl() }) {
            throw IOException("小微请求编号无效")
        }
        this.marker = marker
        try {
            database = resolveDatabase()
            if (connect()) {
                baseline = storeStep(XiaoweiStoreStep.NATIVE_BASELINE) {
                    select(BASELINE_SQL, action = ::position)
                }
            } else if (database?.exists() == true) {
                // Nice picture initialPosition uses a private Android read-only
                // connection when the existing path's isOpened route is false.
                // Keep Hchat's pre-submit watermark for both input modes.
                baseline = readOnlyPosition(checkNotNull(database))
            }
            requireActive()
            started = true
        } catch (error: InterruptedException) {
            releaseReader()
            throw error
        } catch (error: java.io.InterruptedIOException) {
            releaseReader()
            throw error
        } catch (error: Exception) {
            releaseReader()
            throw failure("读取小微消息初始水位失败", error)
        }
    }

    /** A returned text is the whole current snapshot; repeated reads set newText=false. */
    @Synchronized
    fun read(): XiaoweiStoreUpdate? {
        if (closed || !current()) return null
        if (!started) throw IOException("小微消息监听尚未开始")
        try {
            if (resolveDatabase() != database) throw IOException("小微消息目录已变化")
            if (!connect()) {
                if (identity != null) throw IOException("小微消息数据库在绑定后不可用")
                return null
            }
            val bound = bind() ?: return null
            val fallback = sequenceTrace(bound)
            checkAnswerTraces(bound, fallback)
            var text: String? = null
            var textId = 0L
            var image: XiaoweiImage? = null
            select(ANSWER_SQL, bound.dialogue, baseline, bound.trace, bound.sequence, fallback) { cursor ->
                var count = 0
                while (cursor.moveToNext()) {
                    if (++count > 2) throw IOException("小微回答候选超过上限")
                    requireActive()
                    val serverId = cursor.getLong(0)
                    val length = cursor.getLong(1)
                    if (serverId <= 0) throw IOException("小微回答服务端编号无效")
                    if (length !in 1..MAX_BLOB.toLong()) throw IOException("小微回答卡片超限或为空")
                    val bytes = cursor.getBlob(2)
                    if (bytes == null || bytes.size.toLong() != length) throw IOException("小微回答卡片被截断")
                    val card = XiaoweiWire.card(bytes, bound.dialogue, serverId)
                    if (card != null) {
                        if (card.serverId != serverId) throw IOException("小微回答卡片编号不匹配")
                        card.text?.let {
                            if (it.length > MAX_BLOB) throw IOException("小微回答文字超限")
                            if (text != null) throw IOException("小微回答出现多个文字卡片")
                            text = it
                            textId = serverId
                        }
                        card.image?.let {
                            if (it.queryId != bound.dialogue || it.serverId != serverId) {
                                throw IOException("小微图片卡片归属不匹配")
                            }
                            image = image?.mergeDescriptor(it)
                                ?: if (image == null) it else throw IOException("小微回答出现多个图片卡片")
                        }
                    }
                }
            }
            requireActive()
            if (text == null && image == null) return null
            val currentImage = image
            val previousImage = lastImage
            if (currentImage != null && previousImage != null) image = previousImage.mergeDescriptor(currentImage)
                ?: throw IOException("小微请求在不同轮询出现多个图片结果")
            val newText = text != null && (text != lastText || textId != lastTextServerId)
            // SQL returns a full per-type snapshot. Retain an earlier matching type while
            // another type is being inserted, but never append duplicate full snapshots.
            if (text != null) {
                lastText = text
                lastTextServerId = textId
            }
            if (image != null) lastImage = image
            return XiaoweiStoreUpdate(bound.dialogue, bound.trace, lastText, lastTextServerId, lastImage, newText)
        } catch (error: InterruptedException) {
            throw error
        } catch (error: java.io.InterruptedIOException) {
            throw error
        } catch (error: Exception) {
            interruptionCause(error)?.let { throw it }
            if (closed || !current()) return null
            throw failure("读取小微回答失败", error)
        }
    }

    private fun bind(): Identity? {
        val candidate = select(BIND_SQL, baseline, marker) { cursor ->
            if (!cursor.moveToFirst()) return@select null
            val dialogue = cursor.getLong(0)
            val trace = boundedTrace(cursor, 1)
            val sequence = cursor.getLong(2)
            if (dialogue <= 0 || sequence < 0) throw IOException("小微请求落库身份无效")
            if (cursor.moveToNext()) throw IOException("小微请求编号匹配到多个身份")
            Identity(dialogue, trace, sequence)
        }
        val previous = identity
        if (previous != null && previous != candidate) throw IOException("小微请求落库身份已变化")
        if (candidate != null) identity = candidate
        return candidate
    }

    /** Only the already observed same-sequence outbound trace is an allowed fallback. */
    private fun sequenceTrace(bound: Identity): String? {
        if (bound.sequence <= 0) return null
        return select(SEQUENCE_SQL, bound.dialogue, bound.sequence, baseline) { cursor ->
            if (!cursor.moveToFirst()) return@select null
            val trace = boundedTrace(cursor, 0)
            if (cursor.moveToNext()) throw IOException("小微请求序列对应多个 trace")
            trace
        }
    }

    private fun checkAnswerTraces(bound: Identity, fallback: String?) {
        select(ANSWER_TRACES_SQL, bound.dialogue, baseline, bound.trace, bound.sequence, fallback) { cursor ->
            if (cursor.moveToFirst()) {
                val trace = boundedTrace(cursor, 0)
                if (cursor.moveToNext()) throw IOException("小微回答 trace 冲突")
                if (answerTrace != null && answerTrace != trace) throw IOException("小微回答 trace 在轮询间变化")
                answerTrace = trace
            }
        }
    }

    private fun boundedTrace(cursor: Cursor, column: Int): String {
        val value = cursor.getString(column) ?: throw IOException("小微消息 trace 缺失")
        if (value.length !in 1..256 || value.isBlank() || value.any { it == '\u0000' || it.isISOControl() }) {
            throw IOException("小微消息 trace 无效")
        }
        return value
    }

    private fun resolveDatabase(): File = storeStep(XiaoweiStoreStep.DIRECTORY) {
        val path = KavaReflector.invokeOrThrow(documentPath, null, "chatbot") as? String
            ?: throw IOException("小微文档目录缺失")
        if (path.isBlank() || path.length > 4096 || path.indexOf('\u0000') >= 0) {
            throw IOException("小微文档目录无效")
        }
        val root = File(path)
        if (!root.isAbsolute) throw IOException("小微文档目录不是绝对路径")
        File(File(root, "ChatBot"), "chatbot_message.sqlite3").canonicalFile
    }

    private fun connect(): Boolean {
        requireActive()
        val file = database ?: throw IOException("小微消息数据库目录尚未初始化")
        val exists = storeStep(XiaoweiStoreStep.FILE) {
            file.exists().also {
                if (it && (!file.isFile || !file.canRead())) throw IOException("小微消息数据库不是可读普通文件")
            }
        }
        if (!exists) {
            releaseReader()
            return false
        }
        if (reader == null) {
            core = storeStep(XiaoweiStoreStep.CORE) {
                KavaReflector.newInstanceOrThrow(coreConstructor, file.absolutePath)
                    ?: throw IOException("普通打开小微 WCDB 失败")
            }
            reader = storeStep(XiaoweiStoreStep.WRAPPER) {
                KavaReflector.newInstanceOrThrow(wrapperConstructor, core)
                    ?: throw IOException("创建小微 WCDB 查询包装失败")
            }
        }
        // Match the reference connect(File): isOpened is the route decision, not
        // a post-query assertion. rawQuery eagerly prepares/materializes its rows.
        val opened = storeStep(XiaoweiStoreStep.STATE) {
            (KavaReflector.invokeOrThrow(isOpened, core) == true).also {
                if (!it && schemaValidated) throw IOException("小微 WCDB 读取句柄已失效")
            }
        }
        if (!opened) {
            return false
        }
        if (!schemaValidated) {
            storeStep(XiaoweiStoreStep.NATIVE_SCHEMA) { select(SCHEMA_SQL, action = ::validateSchema) }
            schemaValidated = true
        }
        return true
    }

    private fun readOnlyPosition(file: File): Long {
        requireActive()
        // This is our connection only. A no-op error handler prevents Android's
        // default corruption callback from deleting a host-owned database file.
        val connection = storeStep(XiaoweiStoreStep.READONLY_OPEN) {
            SQLiteDatabase.openDatabase(file.absolutePath, null,
                SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
                DatabaseErrorHandler { _ -> })
        }
        return storeStep(XiaoweiStoreStep.READONLY_CLOSE) {
            connection.use {
                storeStep(XiaoweiStoreStep.READONLY_SCHEMA) {
                    requireActive()
                    val schema: Cursor? = it.rawQuery(SCHEMA_SQL, null)
                    (schema ?: throw IOException("小微只读字段查询没有返回 Cursor")).use(::validateSchema)
                }
                storeStep(XiaoweiStoreStep.READONLY_BASELINE) {
                    requireActive()
                    val cursor: Cursor? = it.rawQuery(BASELINE_SQL, null)
                    (cursor ?: throw IOException("小微只读水位查询没有返回 Cursor")).use(::position)
                }
            }
        }
    }

    private fun validateSchema(cursor: Cursor) {
        if (cursor.columnCount != 8) throw IOException("小微消息表字段不匹配")
    }

    private fun position(cursor: Cursor): Long {
        if (!cursor.moveToFirst() || cursor.isNull(0)) throw IOException("小微消息水位缺失")
        val value = cursor.getLong(0)
        if (value < 0 || cursor.moveToNext()) throw IOException("小微消息水位无效")
        return value
    }

    private inline fun <T> select(sql: String, vararg args: Any?, action: (Cursor) -> T): T {
        requireActive()
        val target = reader ?: throw IOException("小微 WCDB 查询句柄缺失")
        val cursor = KavaReflector.invokeOrThrow(rawQuery, target, sql, args) as? Cursor
            ?: throw IOException("小微 WCDB 查询没有返回 Cursor")
        return cursor.use { action(it) }
    }

    private fun hostClass(name: String): Class<*> = KavaReflector.loadClass(name, loader)
        ?: throw IOException("小微宿主接口缺失：$name")

    private inline fun <T> storeStep(step: XiaoweiStoreStep, action: () -> T): T = try {
        action()
    } catch (error: InterruptedException) {
        throw error
    } catch (error: java.io.InterruptedIOException) {
        throw error
    } catch (error: Exception) {
        // Reflective host APIs wrap their target exceptions in
        // InvocationTargetException. Preserve cancellation/interruption through
        // that wrapper instead of reporting it as a database stage failure.
        interruptionCause(error)?.let { throw it }
        if (error is XiaoweiStoreFailure) throw error
        throw XiaoweiStoreFailure(step, error)
    } catch (error: LinkageError) {
        // Retain class/JNI initialization errors at the exact boundary as well.
        throw XiaoweiStoreFailure(step, error)
    }

    private fun interruptionCause(error: Throwable): Exception? {
        var cause: Throwable? = error
        repeat(8) {
            when (val current = cause) {
                is InterruptedException -> return current
                is java.io.InterruptedIOException -> return current
            }
            val next = cause?.cause
            if (next === cause) return null
            cause = next
        }
        return null
    }

    private fun requireActive() {
        if (closed || !current()) throw IOException("小微消息任务已失效")
    }

    private fun failure(message: String, error: Exception): IOException {
        // The SDK/database may include raw SQL values or paths in exception text;
        // callers receive an explicit phase failure without reflecting those details.
        return IOException(message, error)
    }

    private fun releaseReader() {
        // Each cursor is closed by select(). A WCDB pool may be shared by path, so
        // closing the database itself could disrupt the host despite our own wrappers.
        reader = null
        core = null
        schemaValidated = false
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        releaseReader()
        marker = ""
        identity = null
        answerTrace = null
        lastText = null
        lastTextServerId = 0L
        lastImage = null
    }

    private companion object {
        const val MAX_BLOB = 65536
        const val SCHEMA_SQL = "SELECT localId,dialogueId,traceMsgid,userQaSeq,direction,type,svrid,cardWrapListData FROM chatbot_message LIMIT 0"
        const val BASELINE_SQL = "SELECT IFNULL(MAX(localId),0) FROM chatbot_message"
        const val BIND_SQL = "SELECT DISTINCT dialogueId,traceMsgid,IFNULL(userQaSeq,0) FROM chatbot_message WHERE localId>? AND direction=1 AND dialogueId>0 AND length(traceMsgid) BETWEEN 1 AND 256 AND length(CAST(cardWrapListData AS BLOB)) BETWEEN 1 AND 65536 AND instr(CAST(cardWrapListData AS BLOB),CAST(? AS BLOB))>0 LIMIT 2"
        const val SEQUENCE_SQL = "SELECT DISTINCT traceMsgid FROM chatbot_message WHERE dialogueId=? AND userQaSeq=? AND localId>? AND direction=1 AND type=1 AND length(traceMsgid) BETWEEN 1 AND 256 LIMIT 2"
        const val ANSWER_TRACES_SQL = "SELECT DISTINCT traceMsgid FROM chatbot_message WHERE dialogueId=? AND localId>? AND direction=0 AND type IN (1,30) AND (traceMsgid=? OR (userQaSeq=? AND userQaSeq>0 AND traceMsgid=?)) LIMIT 2"
        const val ANSWER_SQL = "SELECT svrid,length(CAST(cardWrapListData AS BLOB)),substr(CAST(cardWrapListData AS BLOB),1,65537) FROM chatbot_message WHERE localId IN (SELECT MAX(localId) FROM chatbot_message WHERE dialogueId=? AND localId>? AND direction=0 AND type IN (1,30) AND (traceMsgid=? OR (userQaSeq=? AND userQaSeq>0 AND traceMsgid=?)) GROUP BY type) ORDER BY type LIMIT 2"
    }
}
