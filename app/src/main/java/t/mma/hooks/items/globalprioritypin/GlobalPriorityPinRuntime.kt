package t.mma.hooks.items.globalprioritypin

import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.callbacks.XCallback
import org.luckypray.dexkit.query.FindMethod
import org.luckypray.dexkit.query.enums.StringMatchType
import org.luckypray.dexkit.query.matchers.MethodMatcher
import t.mma.dexkit.DexMethodCache
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.core.HookRegistry
import t.mma.utils.HLog
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicLong

internal class GlobalPriorityPinRuntime(
    private val context: FeatureContext
) {
    private companion object {
        const val TAG = "[Hchat:GlobalPriorityPin]"
        const val METHOD_CACHE_PREFS = "Hchat_global_priority_pin_method_cache"
        const val CACHE_MAIN_QUERY = "main_conversation_query_v1"
        const val CACHE_GROUP_QUERY = "fold_group_conversation_query_v1"
        const val QUERY_ANCHOR =
            "select unReadCount, status, isSend, conversationTime, rconversation.username, content"
        const val GROUP_QUERY_ANCHOR = "select * from rconversation where"
        const val GROUP_PARENT_ANCHOR = "parentRef = '"
        const val CONVERSATION_TOP_FLAG = 1L shl 62
        const val LOG_COOLDOWN_MS = 10_000L
    }

    private data class Row(
        val talker: String,
        val originalIndex: Int,
        val values: Array<Any?>,
        val priority: Int?
    )

    private val hooks = ArrayList<XC_MethodHook.Unhook>()
    private val lastCursorErrorAt = AtomicLong(0L)
    @Volatile private var hostAbi: GlobalPriorityPinHostAbi? = null
    @Volatile private var installed = false
    @Volatile private var unsupported = false
    @Volatile private var destroyed = false

    @Synchronized
    fun install(): Boolean {
        if (destroyed || installed || unsupported) return true
        val host = context.hostContext()
        val packageInfo = runCatching {
            host.packageManager.getPackageInfo(host.packageName, 0)
        }.getOrElse {
            HLog.e("$TAG 读取微信版本失败，保持关闭", it)
            unsupported = true
            return true
        }
        @Suppress("DEPRECATION")
        val versionCode = if (Build.VERSION.SDK_INT >= 28) {
            packageInfo.longVersionCode
        } else {
            packageInfo.versionCode.toLong()
        }
        val versionName = packageInfo.versionName.orEmpty()
        val verifiedAbi = GlobalPriorityPinHostAbi.from(
            versionName,
            versionCode,
            context.hostClassLoader()
        )
        if (verifiedAbi == null) {
            HLog.w("$TAG 未核验微信 ABI，停止安装：$versionName/$versionCode")
            unsupported = true
            return true
        }
        hostAbi = verifiedAbi

        val mainQuery = locateMainQuery() ?: return false
        val groupQuery = locateGroupQuery() ?: return false
        if (mainQuery == groupQuery) {
            HLog.e("$TAG 首页与分组查询入口意外相同，保持关闭")
            return false
        }

        return try {
            hooks += HookRegistry.get().hook(mainQuery, reorderHook("首页会话"))
            hooks += HookRegistry.get().hook(groupQuery, reorderHook("分组会话"))
            installed = true
            HLog.i("$TAG 已挂接 ${verifiedAbi.versionName}/${verifiedAbi.versionCode} 首页和分组会话查询")
            true
        } catch (error: Throwable) {
            clearHooks()
            HLog.e("$TAG 安装会话排序 Hook 失败：${verifiedAbi.versionName}/${verifiedAbi.versionCode}", error)
            false
        }
    }

    @Synchronized
    fun destroy() {
        if (destroyed) return
        destroyed = true
        clearHooks()
        installed = false
        hostAbi = null
    }

    private fun reorderHook(label: String) = object : XC_MethodHook(XCallback.PRIORITY_HIGHEST) {
        override fun afterHookedMethod(param: MethodHookParam) {
            if (destroyed || !installed) return
            val cursor = param.result as? Cursor ?: return
            val orderedTalkers = GlobalPriorityPinSettings.load(context.hostContext())
            if (orderedTalkers.isEmpty()) return
            param.result = reorderCursor(cursor, orderedTalkers, label)
        }
    }

    private fun reorderCursor(cursor: Cursor, orderedTalkers: List<String>, label: String): Cursor {
        if (runCatching { cursor.isClosed }.getOrDefault(true)) return cursor
        val originalPosition = runCatching { cursor.position }.getOrDefault(-1)
        var replacement: MatrixCursor? = null
        try {
            val count = cursor.count
            if (count == 0) return cursor
            val columns = cursor.columnNames
            val usernameIndex = cursor.getColumnIndex("username")
            val flagIndex = cursor.getColumnIndex("flag")
            if (usernameIndex < 0) {
                throw IllegalStateException("会话游标缺少 username 列")
            }
            val priorityRanks = orderedTalkers.withIndex().associate { it.value to it.index }
            val rows = ArrayList<Row>(count)
            cursor.moveToPosition(-1)
            var index = 0
            while (cursor.moveToNext()) {
                if (cursor.getType(usernameIndex) != Cursor.FIELD_TYPE_STRING) {
                    throw IllegalStateException("会话游标 username 类型不匹配")
                }
                val talker = cursor.getString(usernameIndex)?.trim().orEmpty()
                val values = Array(columns.size) { column -> cursorValue(cursor, column) }
                if (flagIndex >= 0) {
                    val flagType = cursor.getType(flagIndex)
                    if (flagType != Cursor.FIELD_TYPE_INTEGER && flagType != Cursor.FIELD_TYPE_NULL) {
                        throw IllegalStateException("会话游标 flag 类型不匹配")
                    }
                }
                val priority = priorityRanks[talker]
                if (priority != null && flagIndex >= 0) {
                    val originalFlag = (values[flagIndex] as? Number)?.toLong() ?: 0L
                    values[flagIndex] = originalFlag or CONVERSATION_TOP_FLAG
                }
                rows += Row(talker, index++, values, priority)
            }
            if (rows.none { it.priority != null }) {
                cursor.moveToPosition(originalPosition)
                return cursor
            }

            val sorted = rows.sortedWith(
                compareBy<Row> { if (it.priority == null) 1 else 0 }
                    .thenBy { it.priority ?: 0 }
                    .thenBy { it.originalIndex }
            )
            val result = MatrixCursor(columns, sorted.size)
            replacement = result
            sorted.forEach { result.addRow(it.values) }
            copyCursorMetadata(cursor, result)
            runCatching { cursor.close() }
            replacement = null
            return result
        } catch (error: Throwable) {
            runCatching { replacement?.close() }
            runCatching { cursor.moveToPosition(originalPosition) }
            logCursorFailure(label, error)
            return cursor
        }
    }

    private fun copyCursorMetadata(source: Cursor, target: MatrixCursor) {
        target.setExtras(Bundle(source.extras))
        val resolver = context.hostContext().contentResolver
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val uris = source.notificationUris
            if (!uris.isNullOrEmpty()) {
                target.setNotificationUris(resolver, uris)
                return
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            source.notificationUri?.let { target.setNotificationUri(resolver, it) }
        }
    }

    private fun cursorValue(cursor: Cursor, column: Int): Any? = when (cursor.getType(column)) {
        Cursor.FIELD_TYPE_NULL -> null
        Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(column)
        Cursor.FIELD_TYPE_FLOAT -> cursor.getDouble(column)
        Cursor.FIELD_TYPE_BLOB -> cursor.getBlob(column)
        Cursor.FIELD_TYPE_STRING -> cursor.getString(column)
        else -> throw IllegalStateException("未知的会话游标字段类型: ${cursor.getType(column)}")
    }

    private fun logCursorFailure(label: String, error: Throwable) {
        val now = SystemClock.uptimeMillis()
        while (true) {
            val previous = lastCursorErrorAt.get()
            if (now - previous < LOG_COOLDOWN_MS) return
            if (lastCursorErrorAt.compareAndSet(previous, now)) break
        }
        HLog.e("$TAG $label 游标结构不匹配，保留微信原始顺序", error)
    }

    private fun locateMainQuery(): Method? = resolveQuery(
        CACHE_MAIN_QUERY,
        FindMethod().apply {
            matcher(MethodMatcher().apply {
                declaredClass("com.tencent.mm.storage.", StringMatchType.Contains, false)
                usingStrings(listOf(QUERY_ANCHOR, "parentRef is null", "message_fold"))
            })
        },
        ::isMainQuery
    )

    private fun locateGroupQuery(): Method? = resolveQuery(
        CACHE_GROUP_QUERY,
        FindMethod().apply {
            matcher(MethodMatcher().apply {
                declaredClass("com.tencent.mm.storage.", StringMatchType.Contains, false)
                usingStrings(listOf(GROUP_QUERY_ANCHOR, GROUP_PARENT_ANCHOR))
            })
        },
        ::isGroupQuery
    )

    private fun resolveQuery(
        key: String,
        query: FindMethod,
        predicate: (Method) -> Boolean
    ): Method? {
        val host = context.hostContext()
        val loader = context.hostClassLoader()
        val prefs = DexMethodCache.prefs(host, METHOD_CACHE_PREFS)
        val runtimeKey = DexMethodCache.runtimeKey(host, loader)
        DexMethodCache.load(prefs, runtimeKey, loader, key)?.takeIf(predicate)?.let { return it }

        val located = runCatching {
            context.dexKitManager().withCurrentBridge { bridge ->
                bridge.findMethod(query).asSequence()
                    .mapNotNull { runCatching { it.getMethodInstance(loader) }.getOrNull() }
                    .filter(predicate)
                    .distinctBy(Method::toGenericString)
                    .singleOrNull()
            }
        }.onFailure {
            HLog.e("$TAG 定位微信会话查询失败 key=$key", it)
        }.getOrNull()
        if (located == null) {
            DexMethodCache.clear(prefs, runtimeKey, key)
        } else {
            DexMethodCache.save(prefs, runtimeKey, key, located)
        }
        return located
    }

    private fun isMainQuery(method: Method): Boolean {
        val types = method.parameterTypes
        return isStorageMethod(method) && isCursorReplacementCompatible(method) &&
            types.size == 5 && types[0] == Integer.TYPE &&
            java.util.List::class.java.isAssignableFrom(types[1]) &&
            types[2] == String::class.java && types[3] == java.lang.Boolean.TYPE &&
            types[4] == String::class.java
    }

    private fun isGroupQuery(method: Method): Boolean {
        val types = method.parameterTypes
        return isStorageMethod(method) && isCursorReplacementCompatible(method) &&
            types.size == 4 && types[0] == Integer.TYPE &&
            java.util.List::class.java.isAssignableFrom(types[1]) &&
            types[2] == String::class.java && types[3] == Integer.TYPE
    }

    private fun isCursorReplacementCompatible(method: Method): Boolean =
        Cursor::class.java.isAssignableFrom(method.returnType) &&
            method.returnType.isAssignableFrom(MatrixCursor::class.java)

    private fun isStorageMethod(method: Method): Boolean =
        method.declaringClass.name.startsWith("com.tencent.mm.storage.") &&
            !Modifier.isStatic(method.modifiers) && !Modifier.isAbstract(method.modifiers)

    private fun clearHooks() {
        hooks.toList().forEach { handle -> runCatching { HookRegistry.get().unhook(handle) } }
        hooks.clear()
    }
}
