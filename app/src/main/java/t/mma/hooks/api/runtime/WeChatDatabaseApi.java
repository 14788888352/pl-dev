package t.mma.hooks.api.runtime;

import android.database.Cursor;
import android.content.ContentValues;
import android.text.TextUtils;

import t.mma.dexkit.DexFinder;
import t.mma.hooks.api.core.WeChatApis;
import t.mma.hooks.api.message.WeChatMessageStoreApi;
import t.mma.hooks.api.model.WeChatMessage;
import t.mma.utils.HLog;
import t.mma.utils.KavaReflector;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 微信数据库查询 API。
 *
 * 通过 DexKit 定位 MMKernel/CoreStorage/SqliteDB wrapper，运行时懒加载数据库对象。
 */
public final class WeChatDatabaseApi {
    public interface Logger {
        void log(String message);
    }

    private final DexFinder dexFinder;
    private final Logger logger;
    private volatile Object coreStorage;
    private volatile Object dbWrapper;
    private volatile Method queryMethod;
    private volatile Object messageStorage;
    private volatile Method messageTableMethod;
    private volatile Method nativeMessageByIdMethod;
    private volatile Method nativeMessage8080LookupMethod;
    private final Set<String> nativeMessage8080Failures = ConcurrentHashMap.newKeySet();
    private volatile Object nativeMessageUpdateStorage;
    private volatile Method nativeMessageUpdateMethod;
    private volatile List<Method> insertMethods;
    private volatile Method updateMethod;
    private volatile Method deleteMethod;
    private final ThreadLocal<String> lastMutationError = ThreadLocal.withInitial(() -> "");
    private final Map<String, String> messageTableCache = new ConcurrentHashMap<>();
    private final Map<String, Object> storageObjectCache = new ConcurrentHashMap<>();
    private volatile List<String> messageTables;

    public WeChatDatabaseApi(DexFinder dexFinder, Logger logger) {
        this.dexFinder = dexFinder;
        this.logger = logger;
    }

    public boolean isAvailable() {
        return dexFinder != null
                && dexFinder.coreStorageGetter != null
                && dexFinder.sqliteDbWrapperClass != null;
    }

    public boolean isReady() {
        return dbWrapper != null && queryMethod != null;
    }

    /**
     * Attempts to resolve the live WeChat database wrapper without executing a query.
     * Startup-sensitive features can use this to defer their first write until the
     * database is actually available.
     */
    public boolean prepare() {
        return ensureReady();
    }

    public Cursor rawQuery(String sql, String[] args) {
        if (TextUtils.isEmpty(sql)) return null;
        if (!ensureReady()) return null;
        return rawQueryInternal(sql, args, true);
    }

    public List<Map<String, Object>> query(String sql, String[] args) {
        List<Map<String, Object>> rows = new ArrayList<>();
        Cursor cursor = rawQuery(sql, args);
        if (cursor == null) return rows;
        try {
            String[] columns = cursor.getColumnNames();
            if (columns == null || !cursor.moveToFirst()) return rows;
            do {
                Map<String, Object> row = new HashMap<>();
                for (int i = 0; i < columns.length; i++) {
                    row.put(columns[i], cursorValue(cursor, i));
                }
                rows.add(row);
            } while (cursor.moveToNext());
        } catch (Throwable e) {
            log("SQL 结果读取异常: " + e.getMessage());
        } finally {
            try {
                cursor.close();
            } catch (Throwable ignored) {}
        }
        return rows;
    }

    public String queryFirstString(String sql, String[] args, String columnName) {
        Cursor cursor = rawQuery(sql, args);
        if (cursor == null) return "";
        try {
            if (!cursor.moveToFirst()) return "";
            int index = !TextUtils.isEmpty(columnName) ? cursor.getColumnIndex(columnName) : 0;
            if (index < 0) index = 0;
            String value = cursor.getString(index);
            return value != null ? value : "";
        } catch (Throwable e) {
            log("SQL 单值读取异常: " + e.getMessage());
            return "";
        } finally {
            try {
                cursor.close();
            } catch (Throwable ignored) {}
        }
    }

    public int update(String table, ContentValues values, String whereClause, String[] whereArgs) {
        lastMutationError.set("");
        if (TextUtils.isEmpty(table) || values == null) {
            return failUpdate("SQL 更新参数无效: table=" + table);
        }
        if (!ensureReady()) {
            return failUpdate("SQL 更新失败: 数据库未就绪 table=" + table);
        }
        Method method = updateMethod;
        if (method == null) {
            method = findUpdateMethod(dbWrapper.getClass());
            updateMethod = method;
        }
        if (method == null) {
            return failUpdate("未找到 SqliteDB 更新方法: " + dbWrapper.getClass().getName());
        }
        try {
            Object result = KavaReflector.invokeOrThrow(
                    method, dbWrapper, table, values, whereClause, whereArgs);
            int rows = result instanceof Number ? ((Number) result).intValue() : -1;
            if (rows >= 0) return rows;
            return failUpdate("SQL 更新返回无效结果: table=" + table
                    + " method=" + methodName(method));
        } catch (Throwable e) {
            return failUpdate("SQL 更新异常: " + throwableMessage(e) + " table=" + table
                    + " method=" + methodName(method));
        }
    }

    public long insert(String table, String nullColumnHack, ContentValues values) {
        lastMutationError.set("");
        if (TextUtils.isEmpty(table) || values == null) {
            return failInsert("SQL 插入参数无效: table=" + table);
        }
        if (!ensureReady()) {
            return failInsert("SQL 插入失败: 数据库未就绪 table=" + table);
        }
        List<Method> methods = insertMethods;
        if (methods == null) {
            methods = findInsertMethods(dbWrapper.getClass());
            insertMethods = methods;
        }
        if (methods == null || methods.isEmpty()) {
            return failInsert("未找到 SqliteDB 插入方法: " + dbWrapper.getClass().getName());
        }
        StringBuilder failures = new StringBuilder();
        for (Method method : methods) {
            try {
                Object result = KavaReflector.invokeOrThrow(
                        method, dbWrapper, table, nullColumnHack, values);
                long rowId = result instanceof Number ? ((Number) result).longValue() : -1L;
                if (rowId >= 0L) return rowId;
                appendFailure(failures, method, "返回值=" + String.valueOf(result));
            } catch (Throwable e) {
                appendFailure(failures, method, throwableMessage(e));
            }
        }
        return failInsert("SQL 插入失败: table=" + table + " attempts=" + failures);
    }

    public String lastMutationError() {
        return lastMutationError.get();
    }

    public int delete(String table, String whereClause, String[] whereArgs) {
        if (TextUtils.isEmpty(table)) return -1;
        if (!ensureReady()) return -1;
        Method method = deleteMethod;
        if (method == null) {
            method = findDeleteMethod(dbWrapper.getClass());
            deleteMethod = method;
        }
        if (method == null) {
            log("未找到 SqliteDB 删除方法: " + dbWrapper.getClass().getName());
            return -1;
        }
        try {
            Object result = KavaReflector.invoke(method, dbWrapper, table, whereClause, whereArgs);
            return result instanceof Number ? ((Number) result).intValue() : -1;
        } catch (Throwable e) {
            log("SQL 删除异常: " + e.getMessage() + " table=" + table);
            return -1;
        }
    }

    public String messageTableForTalker(String talker) {
        if (TextUtils.isEmpty(talker)) return "";
        String cached = messageTableCache.get(talker);
        if (!TextUtils.isEmpty(cached)) return cached;
        if (!ensureReady()) return "";

        String table = invokeMessageTableMethod(talker);
        if (isUsableMessageTable(table)) {
            messageTableCache.put(talker, table);
            return table;
        }

        table = findMessageTableMethod(talker);
        if (isUsableMessageTable(table)) {
            messageTableCache.put(talker, table);
            return table;
        }
        return "";
    }

    public Object nativeMessageById(long msgId) {
        if (msgId <= 0L) return null;
        if (isNativeMessage8080()) {
            try {
                WeChatMessageStoreApi store = WeChatApis.messageStore();
                WeChatMessage message = store != null ? store.getMessageById(msgId) : null;
                if (message == null || message.msgId != msgId || TextUtils.isEmpty(message.talker)) {
                    nativeMessage8080Failure("stored-owner", new IllegalStateException("Message owner unavailable"));
                    return null;
                }
                return nativeMessageById(message.talker, msgId);
            } catch (Throwable error) {
                nativeMessage8080Failure("stored-owner", error);
                return null;
            }
        }
        if (msgId <= 0L || dexFinder == null || dexFinder.localMessageClass == null) return null;
        if (!ensureReady()) return null;

        Object storage = messageStorage;
        Method method = nativeMessageByIdMethod;
        Object value = invokeNativeMessageById(storage, method, msgId);
        if (value != null) return value;

        storage = getCoreStorage();
        if (storage == null) return null;
        Set<Object> visited = new HashSet<>();
        for (Object candidate : storageFieldObjects(storage)) {
            if (candidate == null || visited.contains(candidate)) continue;
            visited.add(candidate);
            method = findNativeMessageByIdMethod(candidate);
            value = invokeNativeMessageById(candidate, method, msgId);
            if (value == null) continue;
            messageStorage = candidate;
            nativeMessageByIdMethod = method;
            return value;
        }
        return null;
    }

    /** Resolve the existing native message using the conversation-aware 8.0.80 API. */
    public Object nativeMessageById(String talker, long msgId) {
        if (!isNativeMessage8080()) return nativeMessageById(msgId);
        if (msgId <= 0L || TextUtils.isEmpty(talker) || dexFinder == null) return null;
        try {
            Class<?> anchor = dexFinder.localMessageClass != null
                    ? dexFinder.localMessageClass : dexFinder.mmKernelClass;
            if (anchor == null) throw new ClassNotFoundException("Host class loader unavailable");
            ClassLoader loader = anchor.getClassLoader();
            Class<?> messageClass = KavaReflector.loadClass("com.tencent.mm.storage.f9", loader);
            Class<?> apiClass = KavaReflector.loadClass("yx0.k0", loader);
            if (messageClass == null || apiClass == null) {
                throw new ClassNotFoundException("8.0.80 native message API unavailable");
            }
            Method method = nativeMessage8080LookupMethod;
            if (method == null || method.getDeclaringClass() != apiClass) {
                method = KavaReflector.findDeclaredMethod(apiClass, "k2", String.class, long.class);
                if (method == null || !KavaReflector.isStatic(method)
                        || method.getReturnType() != messageClass) {
                    throw new NoSuchMethodException("yx0.k0.k2(String,long):f9");
                }
                nativeMessage8080LookupMethod = method;
            }
            // k2 already validates the ID/talker and owns all ORM/migration behavior.
            // Never reconstruct f9 or probe unrelated long->message methods here.
            Object value = KavaReflector.invokeOrThrow(method, null, talker, msgId);
            if (value == null) return null;
            if (!messageClass.isInstance(value)) throw new IllegalStateException("Unexpected native message type");
            Field idField = KavaReflector.findFieldRecursive(messageClass, "field_msgId");
            Field talkerField = KavaReflector.findFieldRecursive(messageClass, "field_talker");
            if (idField == null || idField.getType() != long.class || KavaReflector.isStatic(idField)
                    || talkerField == null || talkerField.getType() != String.class || KavaReflector.isStatic(talkerField)) {
                throw new NoSuchFieldException("Native message identity fields unavailable");
            }
            Object storedId = KavaReflector.readField(idField, value);
            Object storedTalker = KavaReflector.readField(talkerField, value);
            if (!(storedId instanceof Long) || ((Long) storedId) != msgId || !talker.equals(storedTalker)) {
                throw new IllegalStateException("Native message identity mismatch");
            }
            return value;
        } catch (Throwable error) {
            nativeMessage8080Failure("native-lookup", error);
            return null;
        }
    }

    private boolean isNativeMessage8080() {
        WeChatVersionApi version = WeChatApis.version();
        return version != null && "8.0.80".equals(version.versionName())
                && version.versionCode() == 3220L;
    }

    private void nativeMessage8080Failure(String stage, Throwable error) {
        if (nativeMessage8080Failures.add(stage)) {
            HLog.e("[Hchat:NativeMessage8080] 微信8.0.80/3220 stage=" + stage
                    + " target=yx0.k0.k2(String,long):f9", error);
        }
    }

    public boolean updateNativeMessageContent(long msgId, String content, Object sourceMessage) {
        if (msgId <= 0L || dexFinder == null || dexFinder.localMessageClass == null) return false;
        Object nativeMessage = dexFinder.localMessageClass.isInstance(sourceMessage)
                ? sourceMessage
                : nativeMessageById(msgId);
        if (nativeMessage == null) return false;

        Method method = ensureNativeMessageUpdateMethod(nativeMessage);
        Object storage = nativeMessageUpdateStorage;
        if (method == null || storage == null) return false;

        Field contentField = KavaReflector.findFieldRecursive(nativeMessage.getClass(), "field_content");
        if (contentField == null) {
            contentField = KavaReflector.findFieldRecursive(nativeMessage.getClass(), "content");
        }
        if (contentField == null || contentField.getType() != String.class) return false;

        Object oldContent = KavaReflector.readField(contentField, nativeMessage);
        if (!KavaReflector.writeField(contentField, nativeMessage, content)) return false;
        try {
            Object result = KavaReflector.invokeOrThrow(method, storage, msgId, nativeMessage);
            int rows = result instanceof Number ? ((Number) result).intValue() : 0;
            if (rows > 0) return true;
            KavaReflector.writeField(contentField, nativeMessage, oldContent);
            return false;
        } catch (Throwable e) {
            KavaReflector.writeField(contentField, nativeMessage, oldContent);
            log("原生消息更新异常: " + e.getMessage() + " msgId=" + msgId);
            return false;
        }
    }

    public Object storageObjectForMethod(Method method) {
        if (method == null) return null;
        Class<?> owner = method.getDeclaringClass();
        if (owner == null) return null;
        String cacheKey = owner.getName();
        Object cached = storageObjectCache.get(cacheKey);
        if (cached != null) {
            if (owner.isInstance(cached)) {
                return cached;
            }
            storageObjectCache.remove(cacheKey);
        }
        Object storage = getCoreStorage();
        if (storage == null) return null;

        Set<Object> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        ArrayDeque<Object> queue = new ArrayDeque<>();
        queue.add(storage);
        while (!queue.isEmpty()) {
            Object current = queue.removeFirst();
            if (current == null || visited.contains(current)) continue;
            visited.add(current);
            if (owner.isInstance(current)) {
                storageObjectCache.put(cacheKey, current);
                return current;
            }
            enqueueNestedObjects(current, queue, visited);
        }
        return null;
    }

    public List<String> messageTables() {
        return messageTables(false);
    }

    /** Refresh only for callers that need partitions created since the last lookup. */
    public List<String> messageTables(boolean refresh) {
        List<String> cached = refresh ? null : messageTables;
        if (cached != null) return cached;
        if (!ensureReady()) return new ArrayList<>();
        synchronized (this) {
            if (!refresh && messageTables != null) return messageTables;
            List<String> result = new ArrayList<>();
            List<String> names = new ArrayList<>();
            try (Cursor cursor = rawQuery("SELECT name FROM sqlite_master WHERE type='table' "
                    + "AND name NOT LIKE 'sqlite_%'", null)) {
                if (cursor == null) throw new IllegalStateException("message table discovery unavailable");
                int column = cursor.getColumnIndexOrThrow("name");
                while (cursor.moveToNext()) names.add(cursor.getString(column));
            }
            for (String table : names) {
                if (Thread.currentThread().isInterrupted()) throw new IllegalStateException("message table discovery cancelled");
                // Known tables were already checked; inspect only newly created tables.
                if ((messageTables != null && messageTables.contains(table)) || isLikelyMessageTable(table)) result.add(table);
            }
            messageTables = result;
            return result;
        }
    }

    private synchronized boolean ensureReady() {
        if (dbWrapper != null && queryMethod != null) return true;
        if (!isAvailable()) {
            return false;
        }
        Object storage = getCoreStorage();
        if (storage == null) return false;
        Object wrapper = findDbWrapper(storage);
        if (wrapper == null) {
            log("未找到 SqliteDB wrapper");
            return false;
        }
        Method method = findQueryMethod(wrapper.getClass());
        if (method == null) {
            log("未找到 SqliteDB 查询方法: " + wrapper.getClass().getName());
            return false;
        }
        dbWrapper = wrapper;
        queryMethod = method;
        log("数据库API已就绪: wrapper=" + wrapper.getClass().getName()
                + " query=" + method.getName());
        return true;
    }

    private Cursor rawQueryInternal(String sql, String[] args, boolean logError) {
        try {
            Object result = KavaReflector.invoke(queryMethod, dbWrapper, sql, args);
            return result instanceof Cursor ? (Cursor) result : null;
        } catch (Throwable e) {
            if (logError) log("SQL 查询异常: " + e.getMessage() + " sql=" + sql);
            return null;
        }
    }

    private String invokeMessageTableMethod(String talker) {
        Object storage = messageStorage;
        Method method = messageTableMethod;
        if (storage == null || method == null) return "";
        try {
            Object value = KavaReflector.invoke(method, storage, talker);
            return value instanceof String ? (String) value : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    private String findMessageTableMethod(String talker) {
        Object storage = getCoreStorage();
        if (storage == null) return "";
        Set<Object> visited = new HashSet<>();
        for (Object candidate : storageFieldObjects(storage)) {
            if (candidate == null || visited.contains(candidate)) continue;
            visited.add(candidate);
            Method method = findMessageTableMethod(candidate, talker);
            if (method == null) continue;
            Object value = KavaReflector.invoke(method, candidate, talker);
            if (value instanceof String) {
                String table = (String) value;
                if (isUsableMessageTable(table)) {
                    messageStorage = candidate;
                    messageTableMethod = method;
                    return table;
                }
            }
        }
        return "";
    }

    private Object invokeNativeMessageById(Object storage, Method method, long msgId) {
        if (storage == null || method == null) return null;
        try {
            Object value = KavaReflector.invoke(method, storage, msgId);
            return dexFinder.localMessageClass.isInstance(value) ? value : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private Method findNativeMessageByIdMethod(Object candidate) {
        if (candidate == null || dexFinder == null || dexFinder.localMessageClass == null) return null;
        Class<?> cur = candidate.getClass();
        while (cur != null && cur != Object.class) {
            for (Method method : KavaReflector.declaredMethods(cur)) {
                if (!isNativeMessageByIdMethod(method)) continue;
                return KavaReflector.accessible(method);
            }
            cur = cur.getSuperclass();
        }
        return null;
    }

    private synchronized Method ensureNativeMessageUpdateMethod(Object nativeMessage) {
        Method cached = nativeMessageUpdateMethod;
        Object cachedStorage = nativeMessageUpdateStorage;
        if (cached != null && cachedStorage != null
                && cached.getDeclaringClass().isInstance(cachedStorage)
                && isNativeMessageUpdateMethod(cached, nativeMessage)) {
            return cached;
        }

        Set<Object> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        List<Object> candidates = new ArrayList<>();
        if (messageStorage != null) candidates.add(messageStorage);
        Object storage = getCoreStorage();
        if (storage != null) candidates.addAll(storageFieldObjects(storage));
        for (Object candidate : candidates) {
            if (candidate == null || !visited.add(candidate)) continue;
            Method method = findNativeMessageUpdateMethod(candidate, nativeMessage);
            if (method == null) continue;
            nativeMessageUpdateStorage = candidate;
            nativeMessageUpdateMethod = method;
            return method;
        }
        return null;
    }

    private Method findNativeMessageUpdateMethod(Object candidate, Object nativeMessage) {
        Class<?> cur = candidate.getClass();
        while (cur != null && cur != Object.class) {
            for (Method method : KavaReflector.declaredMethods(cur)) {
                if (isNativeMessageUpdateMethod(method, nativeMessage)) {
                    return KavaReflector.accessible(method);
                }
            }
            cur = cur.getSuperclass();
        }
        return null;
    }

    private boolean isNativeMessageUpdateMethod(Method method, Object nativeMessage) {
        if (method == null || nativeMessage == null || KavaReflector.isStatic(method)) return false;
        Class<?> returnType = method.getReturnType();
        if (returnType != int.class && returnType != Integer.class) return false;
        Class<?>[] params = method.getParameterTypes();
        return params.length == 2
                && (params[0] == long.class || params[0] == Long.class)
                && params[1].isAssignableFrom(nativeMessage.getClass());
    }

    private boolean isNativeMessageByIdMethod(Method method) {
        if (method == null || KavaReflector.isStatic(method)) return false;
        if (dexFinder == null || dexFinder.localMessageClass == null) return false;
        if (!dexFinder.localMessageClass.isAssignableFrom(method.getReturnType())) return false;
        Class<?>[] params = method.getParameterTypes();
        return params.length == 1 && (params[0] == long.class || params[0] == Long.class);
    }

    private List<Object> storageFieldObjects(Object storage) {
        List<Object> result = new ArrayList<>();
        Class<?> cur = storage.getClass();
        while (cur != null && cur != Object.class) {
            for (Field field : KavaReflector.declaredFields(cur)) {
                try {
                    if (KavaReflector.isStatic(field)) continue;
                    Class<?> type = field.getType();
                    if (type == null || type.isPrimitive() || type == String.class) continue;
                    Object value = KavaReflector.readField(field, storage);
                    if (value != null) result.add(value);
                } catch (Throwable ignored) {}
            }
            cur = cur.getSuperclass();
        }
        return result;
    }

    private Method findMessageTableMethod(Object candidate, String talker) {
        Class<?> cur = candidate.getClass();
        while (cur != null && cur != Object.class) {
            for (Method method : KavaReflector.declaredMethods(cur)) {
                if (!isMessageTableNameMethod(method)) continue;
                Object value = KavaReflector.invoke(method, candidate, talker);
                if (value instanceof String && isUsableMessageTable((String) value)) {
                    return method;
                }
            }
            cur = cur.getSuperclass();
        }
        return null;
    }

    private boolean isMessageTableNameMethod(Method method) {
        if (method == null || KavaReflector.isStatic(method)) return false;
        if (method.getReturnType() != String.class) return false;
        Class<?>[] params = method.getParameterTypes();
        return params.length == 1 && params[0] == String.class;
    }

    private boolean isUsableMessageTable(String table) {
        if (!isSafeTableName(table)) return false;
        String exists = queryFirstString(
                "SELECT name FROM sqlite_master WHERE type='table' AND name=? LIMIT 1",
                new String[]{table},
                "name");
        if (TextUtils.isEmpty(exists)) return false;
        Cursor cursor = rawQueryInternal(
                "SELECT msgId,msgSvrId,type,status,isSend,createTime,talker,content FROM "
                        + quoteTable(table) + " LIMIT 0",
                null,
                false);
        if (cursor == null) return false;
        try {
            return true;
        } finally {
            try {
                cursor.close();
            } catch (Throwable ignored) {}
        }
    }

    private boolean isLikelyMessageTable(String table) {
        if (!isSafeTableName(table)) return false;
        Cursor cursor = rawQueryInternal("PRAGMA table_info(" + quoteTable(table) + ")", null, false);
        if (cursor == null) return false;
        boolean hasMsgId = false;
        boolean hasMsgSvrId = false;
        boolean hasCreateTime = false;
        boolean hasContent = false;
        try {
            int index = cursor.getColumnIndex("name");
            if (index < 0) return false;
            while (cursor.moveToNext()) {
                String name = cursor.getString(index);
                if ("msgId".equals(name)) hasMsgId = true;
                if ("msgSvrId".equals(name)) hasMsgSvrId = true;
                if ("createTime".equals(name)) hasCreateTime = true;
                if ("content".equals(name)) hasContent = true;
            }
            return hasMsgId && hasMsgSvrId && hasCreateTime && hasContent;
        } catch (Throwable ignored) {
            return false;
        } finally {
            try {
                cursor.close();
            } catch (Throwable ignored) {}
        }
    }

    private boolean isSafeTableName(String table) {
        if (TextUtils.isEmpty(table)) return false;
        for (int i = 0; i < table.length(); i++) {
            char c = table.charAt(i);
            if ((c >= 'a' && c <= 'z')
                    || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9')
                    || c == '_') {
                continue;
            }
            return false;
        }
        return true;
    }

    public String quoteTable(String table) {
        return isSafeTableName(table) ? "`" + table + "`" : "";
    }

    private static String stringValue(Map<String, Object> row, String key) {
        Object value = row != null ? row.get(key) : null;
        return value != null ? String.valueOf(value) : "";
    }

    public Object getCoreStorage() {
        if (coreStorage != null) return coreStorage;
        try {
            Method getter = dexFinder.coreStorageGetter;
            Object target = KavaReflector.isStatic(getter) ? null : dexFinder.mmKernelClass;
            Object storage = KavaReflector.invoke(getter, target);
            if (storage != null) {
                coreStorage = storage;
                return storage;
            }
        } catch (Throwable e) {
            log("获取 CoreStorage 失败: " + e.getMessage());
        }
        return null;
    }

    private Object findDbWrapper(Object storage) {
        if (storage == null || dexFinder.sqliteDbWrapperClass == null) return null;
        Set<Object> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        ArrayDeque<Object> queue = new ArrayDeque<>();
        queue.add(storage);
        while (!queue.isEmpty()) {
            Object current = queue.removeFirst();
            if (current == null || visited.contains(current)) continue;
            visited.add(current);

            if (dexFinder.sqliteDbWrapperClass.isInstance(current)) {
                return current;
            }

            Method method = findQueryMethod(current.getClass());
            if (method != null) {
                return current;
            }

            enqueueNestedObjects(current, queue, visited);
        }
        return null;
    }

    private void enqueueNestedObjects(Object source,
                                      ArrayDeque<Object> queue,
                                      Set<Object> visited) {
        Class<?> cur = source.getClass();
        while (cur != null && cur != Object.class) {
            for (Field field : KavaReflector.declaredFields(cur)) {
                try {
                    if (KavaReflector.isStatic(field)) continue;
                    Class<?> type = field.getType();
                    if (type == null || type.isPrimitive() || type == String.class) continue;
                    Object value = KavaReflector.readField(field, source);
                    if (value != null && !visited.contains(value)) {
                        queue.addLast(value);
                    }
                } catch (Throwable ignored) {}
            }
            cur = cur.getSuperclass();
        }
    }

    private Method findQueryMethod(Class<?> wrapperClass) {
        Method best = null;
        Class<?> cur = wrapperClass;
        while (cur != null && cur != Object.class) {
            for (Method method : KavaReflector.declaredMethods(cur)) {
                if (!isQueryMethod(method)) continue;
                if (best == null || queryPriority(method) > queryPriority(best)) {
                    best = method;
                }
            }
            cur = cur.getSuperclass();
        }
        return best;
    }

    private Method findUpdateMethod(Class<?> wrapperClass) {
        Class<?> cur = wrapperClass;
        while (cur != null && cur != Object.class) {
            for (Method method : KavaReflector.declaredMethods(cur)) {
                if (!isUpdateMethod(method)) continue;
                return method;
            }
            cur = cur.getSuperclass();
        }
        return null;
    }

    private Method findDeleteMethod(Class<?> wrapperClass) {
        Class<?> cur = wrapperClass;
        while (cur != null && cur != Object.class) {
            for (Method method : KavaReflector.declaredMethods(cur)) {
                if (!isDeleteMethod(method)) continue;
                return method;
            }
            cur = cur.getSuperclass();
        }
        return null;
    }

    private int failUpdate(String message) {
        lastMutationError.set(message);
        log(message);
        return -1;
    }

    private long failInsert(String message) {
        lastMutationError.set(message);
        log(message);
        return -1L;
    }

    private void appendFailure(StringBuilder target, Method method, String reason) {
        if (target.length() > 0) target.append(" | ");
        target.append(methodName(method)).append(": ").append(reason);
    }

    private String methodName(Method method) {
        if (method == null) return "null";
        return method.getDeclaringClass().getName() + "#" + method.getName();
    }

    private String throwableMessage(Throwable throwable) {
        Throwable current = throwable;
        while (current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }
        String message = current.getMessage();
        return current.getClass().getName()
                + (TextUtils.isEmpty(message) ? "" : ": " + message);
    }

    private List<Method> findInsertMethods(Class<?> wrapperClass) {
        List<Method> result = new ArrayList<>();
        Class<?> cur = wrapperClass;
        while (cur != null && cur != Object.class) {
            for (Method method : KavaReflector.declaredMethods(cur)) {
                if (!isInsertMethod(method)) continue;
                result.add(method);
            }
            cur = cur.getSuperclass();
        }
        return result;
    }

    private boolean isInsertMethod(Method method) {
        if (method == null) return false;
        Class<?> returnType = method.getReturnType();
        if (returnType != long.class && returnType != Long.class) return false;
        Class<?>[] params = method.getParameterTypes();
        return params.length == 3
                && params[0] == String.class
                && params[1] == String.class
                && params[2] == ContentValues.class;
    }

    private boolean isUpdateMethod(Method method) {
        if (method == null) return false;
        Class<?> returnType = method.getReturnType();
        if (returnType != int.class && returnType != Integer.class) return false;
        Class<?>[] params = method.getParameterTypes();
        return params.length == 4
                && params[0] == String.class
                && params[1] == ContentValues.class
                && params[2] == String.class
                && params[3] == String[].class;
    }

    private boolean isDeleteMethod(Method method) {
        if (method == null) return false;
        Class<?> returnType = method.getReturnType();
        if (returnType != int.class && returnType != Integer.class) return false;
        Class<?>[] params = method.getParameterTypes();
        return params.length == 3
                && params[0] == String.class
                && params[1] == String.class
                && params[2] == String[].class;
    }

    private boolean isQueryMethod(Method method) {
        if (method == null || method.getReturnType() != Cursor.class) return false;
        Class<?>[] params = method.getParameterTypes();
        return params.length == 2 && params[0] == String.class && params[1] == String[].class;
    }

    private int queryPriority(Method method) {
        String name = method.getName();
        if ("rawQuery".equals(name)) return 100;
        if ("f".equals(name)) return 90;
        if ("j".equals(name)) return 80;
        if ("a".equals(name)) return 70;
        return 10;
    }

    /** Shared cursor decoding for internal message readers; failures retain empty values. */
    public Object cursorValue(Cursor cursor, int index) {
        try {
            switch (cursor.getType(index)) {
                case Cursor.FIELD_TYPE_NULL:
                    return "";
                case Cursor.FIELD_TYPE_INTEGER:
                    return cursor.getLong(index);
                case Cursor.FIELD_TYPE_FLOAT:
                    return cursor.getDouble(index);
                case Cursor.FIELD_TYPE_BLOB:
                    return cursor.getBlob(index);
                case Cursor.FIELD_TYPE_STRING:
                default:
                    String value = cursor.getString(index);
                    return value != null ? value : "";
            }
        } catch (Throwable ignored) {
            return "";
        }
    }

    private void log(String message) {
        if (logger != null) logger.log("[WeChatDatabaseApi] " + message);
    }
}
