package t.mma.hooks.items.homesidepanel.original

import android.app.Activity
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.ImageView
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import t.mma.dexkit.DexMethodCache
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.api.media.WeChatInternalServices
import t.mma.hooks.core.DexInstallScheduler
import t.mma.hooks.core.FeatureContext
import t.mma.utils.HLog
import t.mma.utils.KavaReflector
import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** Exact, independently verified 8.0.80/3220 ABI. No account-owned native object is cached. */
object HomeSidePanelNative8080 {
    private const val BALANCE_KEY = "USERINFO_NEW_BALANCE_LONG_SYNC"
    private val registryLock = Any()
    private val sequence = AtomicLong()
    @Volatile private var current: Owner? = null

    fun install(context: FeatureContext): AutoCloseable {
        val host = context.hostContext()
        val info = host.packageManager.getPackageInfo(host.packageName, 0)
        val code = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
        if (host.packageName != "com.tencent.mm" || info.versionName != "8.0.80" || code != 3220L ||
            context.loadPackageParam().processName != "com.tencent.mm"
        ) return AutoCloseable { }
        val next = Owner(context, sequence.incrementAndGet())
        val old = synchronized(registryLock) { current.also { current = next } }
        old?.close()
        next.ensureRuntime()
        return next
    }

    fun readStatus(wxId: String): HomeSidePanelStatusUiState =
        current?.readStatus(wxId) ?: HomeSidePanelStatusUiState.Error

    fun openCurrentStatusActions(context: Context, wxId: String): Boolean =
        current?.openCurrentStatusActions(context, wxId) ?: false

    fun renderIcon(imageView: ImageView, iconId: String): Boolean {
        val owner = current
        if (owner != null && owner.renderIcon(imageView, iconId)) return true
        imageView.setImageDrawable(null)
        return false
    }

    private data class Account(val id: String, val epoch: Long)
    private data class Write(val account: Account, val cache: Any)
    private data class ActionsAbi(
        val parameters: Constructor<*>, val logic: Constructor<*>,
        val context: Field, val status: Field, val show: Method,
    )
    private data class CurrentStatus(val host: Any, val record: Any, val id: String)
    private data class StatusAbi(
        val service: Field, val storage: Method, val latest: Method,
        val record: Class<*>, val recordField: Field,
        val username: Field, val statusId: Field, val expire: Field,
        val description: Field, val iconId: Field,
        val topic: Method, val helper: Method, val label: Method, val icon: Method,
        val actions: ActionsAbi?,
    )
    private data class WalletAbi(
        val plugin: Class<*>, val cache: Method, val read: Method, val write: Method,
        val query: Method, val balanceKey: Any, val initialized: Method, val released: Method,
    )

    private class Owner(private val context: FeatureContext, private val identity: Long) : AutoCloseable {
        private val lock = Any()
        private val host = context.hostContext()
        private val loader = context.hostClassLoader()
        private val prefs = DexMethodCache.prefs(host, "home_side_panel_native_8080_v1")
        private val main = Handler(Looper.getMainLooper())
        private val lastLog = ConcurrentHashMap<String, Long>()
        private var statusInstall: DexInstallScheduler.Installation? = null
        private var walletInstall: DexInstallScheduler.Installation? = null
        private val hooks = ArrayList<XC_MethodHook.Unhook>()
        @Volatile private var closed = false
        @Volatile private var runtime = ""
        @Volatile private var status: StatusAbi? = null
        @Volatile private var wallet: WalletAbi? = null
        private var accountId = ""
        private var accountEpoch = 0L
        private var installationEpoch = 0L
        private val writeKey = "Hchat.panel.wallet.$identity"

        private fun alive(): Boolean = !closed && current === this

        /** A runtime-key change drops descriptors, hooks and data before another install attempt. */
        fun ensureRuntime() {
            if (!alive()) return
            runCatching {
                val key = DexMethodCache.runtimeKey(host, loader)
                check(key.isNotBlank()) { "empty runtime key" }
                synchronized(lock) {
                    if (!alive() || runtime == key && statusInstall != null) return
                    releaseBindings()
                    runtime = key
                    val generation = ++installationEpoch
                    statusInstall = DexInstallScheduler.installation(
                        "panel-native-status-$identity-$generation", "负一屏微信状态3220",
                    ).also { installation -> installation.schedule { installStatus(key) } }
                    walletInstall = DexInstallScheduler.installation(
                        "panel-native-wallet-$identity-$generation", "负一屏钱包缓存3220",
                    ).also { installation -> installation.schedule { installWallet(key) } }
                }
            }.onFailure { log("runtime", it) }
        }

        private fun validRuntime(): Boolean {
            ensureRuntime()
            return alive() && runtime.isNotBlank()
        }

        private fun installStatus(expected: String): Boolean = runCatching {
            val record = clazz("as4.a")
            val wrapper = clazz("vr4.k")
            val actualRecord = clazz("vr4.a")
            check(record.isAssignableFrom(actualRecord))
            val serviceClass = clazz("jq4.m0")
            val abi = StatusAbi(
                field(serviceClass, "a", serviceClass, true),
                method("status.storage", serviceClass, "H", clazz("br4.a")),
                method("status.latest", clazz("br4.a"), "b", clazz("vr4.h"), String::class.java, abstract = true),
                record, field(wrapper, "b", actualRecord),
                field(record, "field_UserName", String::class.java),
                field(record, "field_StatusID", String::class.java),
                field(record, "field_ExpireTime", Int::class.javaPrimitiveType!!),
                field(record, "field_Description", String::class.java),
                field(record, "field_IconID", String::class.java),
                method("status.topic", clazz("hi0.j0"), "a", clazz("yr4.o0"),
                    clazz("hi0.j0"), Boolean::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!,
                    Any::class.java, static = true),
                method("status.helper", clazz("ks4.t"), "a", clazz("ks4.q"), static = true),
                method("status.label", clazz("ks4.q"), "m", String::class.java, clazz("yr4.o0"), abstract = true),
                method("status.icon", clazz("ks4.q"), "V", Void.TYPE,
                    clazz("ks4.q"), ImageView::class.java, String::class.java,
                    clazz("kq4.d"), clazz("kq4.b"), clazz("vr4.h"),
                    Boolean::class.javaPrimitiveType!!, Boolean::class.javaPrimitiveType!!,
                    Int::class.javaPrimitiveType!!, Any::class.java, static = true),
                runCatching {
                    val logic = clazz("lr4.i1")
                    val parameters = clazz("kq4.k1")
                    ActionsAbi(constructor(parameters), constructor(logic, parameters),
                        field(logic, "f", Context::class.java), field(logic, "R", clazz("vr4.h")),
                        method("status.actions", logic, "b", Void.TYPE, Context::class.java, clazz("vr4.h")))
                }.getOrElse { log("status.actions.install", it); null },
            )
            synchronized(lock) {
                if (!publishAllowed(expected)) return false
                status = abi
            }
            true
        }.getOrElse { log("status.install", it); false }

        private fun installWallet(expected: String): Boolean = runCatching {
            val cache = clazz("com.tencent.mm.wallet_core.model.j1")
            val enum = clazz("com.tencent.mm.storage.u3")
            check(enum.isEnum)
            val key = enum.enumConstants!!.single { (it as Enum<*>).name == BALANCE_KEY }
            val plugin = clazz("com.tencent.mm.plugin.wxpay.api.IPluginWxPay")
            val implementation = clazz("com.tencent.mm.plugin.wxpay.g")
            check(plugin.isInterface && plugin.isAssignableFrom(implementation))
            val abi = WalletAbi(
                plugin,
                method("wallet.cache", plugin, "oh", cache, abstract = true),
                method("wallet.read", cache, "i", Any::class.java, enum, Any::class.java),
                method("wallet.write", cache, "j", Void.TYPE, enum, Any::class.java),
                method("wallet.query", clazz("mn3.q"), "a", Void.TYPE, clazz("mn3.p"),
                    Boolean::class.javaPrimitiveType!!, Boolean::class.javaPrimitiveType!!,
                    Int::class.javaPrimitiveType!!, static = true),
                key,
                method("wallet.initialized", implementation, "onAccountInitialized", Void.TYPE, Context::class.java),
                method("wallet.released", implementation, "onAccountReleased", Void.TYPE, Context::class.java),
            )
            synchronized(lock) {
                if (!publishAllowed(expected)) return false
                val acquired = ArrayList<XC_MethodHook.Unhook>()
                try {
                    acquired += XposedBridge.hookMethod(abi.write, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            if (!alive() || param.args.getOrNull(0) !== abi.balanceKey || param.args.getOrNull(1) !is Long) return
                            runCatching {
                                val account = account()
                                val cacheNow = currentCache(abi)
                                if (cacheNow === param.thisObject) param.setObjectExtra(writeKey, Write(account, cacheNow))
                            }.onFailure { log("wallet.write.before", it) }
                        }
                        override fun afterHookedMethod(param: MethodHookParam) {
                            if (!alive() || param.hasThrowable()) return
                            val write = param.getObjectExtra(writeKey) as? Write ?: return
                            runCatching {
                                requireAccount(write.account)
                                if (wallet !== abi || currentCache(abi) !== write.cache) return
                                readBalance()?.let { HomeSidePanelWalletBalanceSource.publish(this@Owner, it) }
                            }.onFailure { log("wallet.write.after", it) }
                        }
                    })
                    for (lifecycle in listOf(abi.initialized, abi.released)) {
                        acquired += XposedBridge.hookMethod(lifecycle, object : XC_MethodHook() {
                            override fun afterHookedMethod(param: MethodHookParam) {
                                if (alive()) invalidateAccount()
                            }
                        })
                    }
                    wallet = abi
                    hooks += acquired
                    HomeSidePanelWalletBalanceSource.install(this, ::readBalance, ::queryBalance)
                } catch (error: Throwable) {
                    acquired.asReversed().forEach { runCatching { it.unhook() } }
                    wallet = null
                    HomeSidePanelWalletBalanceSource.clear(this)
                    throw error
                }
            }
            // The panel may already be open while this asynchronous installer finishes.
            // Populate an existing native cache only; feature installation must not issue a network query.
            if (publishAllowed(expected) && wallet === abi) {
                val cached = readBalance()
                if (publishAllowed(expected) && wallet === abi) {
                    HomeSidePanelWalletBalanceSource.publish(this, cached)
                }
            }
            true
        }.getOrElse { log("wallet.install", it); false }

        private fun publishAllowed(expected: String): Boolean =
            alive() && runtime == expected && DexMethodCache.runtimeKey(host, loader) == expected

        private fun currentStatus(abi: StatusAbi, wxId: String, request: Account): CurrentStatus? {
            check(wxId.isNotBlank() && request.id == wxId) { "status account mismatch" }
            val service = checkNotNull(KavaReflector.readFieldOrThrow(abi.service, null))
            val storage = checkNotNull(KavaReflector.invokeOrThrow(abi.storage, service))
            val value = KavaReflector.invokeOrThrow(abi.latest, storage, wxId)
            requireAccount(request)
            check(status === abi && publishAllowed(runtime)) { "status ABI changed" }
            if (value == null) return null
            val record = checkNotNull(KavaReflector.readFieldOrThrow(abi.recordField, value))
            check(abi.record.isInstance(record)) { "invalid status record" }
            check(KavaReflector.readFieldOrThrow(abi.username, record) == wxId) { "foreign status record" }
            val id = KavaReflector.readFieldOrThrow(abi.statusId, record) as? String
            val expire = (KavaReflector.readFieldOrThrow(abi.expire, record) as Number).toLong()
            requireAccount(request)
            return if (id.isNullOrBlank() || expire <= System.currentTimeMillis() / 1000L) null
                else CurrentStatus(value, record, id)
        }

        fun openCurrentStatusActions(context: Context, wxId: String): Boolean = runCatching {
            check(Looper.myLooper() === Looper.getMainLooper()) { "status actions require main thread" }
            val activity = context as? Activity ?: error("status actions require Activity")
            check(!activity.isFinishing && !activity.isDestroyed) { "inactive Activity" }
            check(validRuntime()) { "inactive status provider" }
            val expected = runtime
            val abi = checkNotNull(status) { "status ABI pending" }
            val actions = checkNotNull(abi.actions) { "status actions ABI unavailable" }
            val request = account()
            val value = currentStatus(abi, wxId, request) ?: return false
            val parameters = checkNotNull(KavaReflector.newInstanceOrThrow(actions.parameters))
            val logic = checkNotNull(KavaReflector.newInstanceOrThrow(actions.logic, parameters))
            check(KavaReflector.writeField(actions.context, logic, activity))
            check(KavaReflector.writeField(actions.status, logic, value.host))
            requireAccount(request)
            check(status === abi && publishAllowed(expected) && !activity.isFinishing && !activity.isDestroyed)
            check(KavaReflector.readFieldOrThrow(abi.username, value.record) == request.id &&
                KavaReflector.readFieldOrThrow(abi.statusId, value.record) == value.id) { "status changed before menu" }
            check((KavaReflector.readFieldOrThrow(abi.expire, value.record) as Number).toLong() > System.currentTimeMillis() / 1000L)
            KavaReflector.invokeOrThrow(actions.show, logic, activity, value.host)
            requireAccount(request)
            check(status === abi && publishAllowed(expected))
            true
        }.getOrElse { log("status.actions.open", it); false }

        fun readStatus(wxId: String): HomeSidePanelStatusUiState = runCatching {
            check(validRuntime()) { "inactive status provider" }
            val abi = checkNotNull(status) { "status ABI pending" }
            val request = account()
            val value = currentStatus(abi, wxId, request) ?: return HomeSidePanelStatusUiState.NoStatus
            val hostObject = value.host
            val record = value.record
            val topic = checkNotNull(KavaReflector.invokeOrThrow(abi.topic, null, hostObject, false, 1, null))
            val helper = checkNotNull(KavaReflector.invokeOrThrow(abi.helper, null))
            val label = KavaReflector.invokeOrThrow(abi.label, helper, topic) as String
            val result = TextStatus(
                statusId = value.id, description = label,
                iconId = (KavaReflector.readFieldOrThrow(abi.iconId, record) as? String).orEmpty(),
                userText = (KavaReflector.readFieldOrThrow(abi.description, record) as? String).orEmpty(),
            )
            requireAccount(request)
            check(status === abi) { "status ABI changed" }
            HomeSidePanelStatusUiState.Ready(result)
        }.getOrElse { log("status.read", it); HomeSidePanelStatusUiState.Error }

        fun renderIcon(imageView: ImageView, iconId: String): Boolean = runCatching {
            check(Looper.myLooper() === Looper.getMainLooper()) { "icon requires main thread" }
            check(validRuntime() && iconId.isNotBlank()) { "inactive icon provider" }
            val abi = checkNotNull(status) { "icon ABI pending" }
            val helper = checkNotNull(KavaReflector.invokeOrThrow(abi.helper, null))
            KavaReflector.invokeOrThrow(abi.icon, null, helper, imageView, iconId,
                null, null, null, false, false, 124, null)
            check(alive() && status === abi)
            true
        }.getOrElse { log("status.icon", it); false }

        private fun readBalance(): Long? = runCatching {
            check(validRuntime()) { "inactive wallet provider" }
            val abi = checkNotNull(wallet) { "wallet ABI pending" }
            val request = account()
            val cache = currentCache(abi)
            val value = KavaReflector.invokeOrThrow(abi.read, cache, abi.balanceKey, null)
            requireAccount(request)
            check(wallet === abi && currentCache(abi) === cache) { "wallet cache changed" }
            check(value == null || value is Long) { "unexpected balance type" }
            value as Long?
        }.getOrElse { log("wallet.read", it); null }

        private fun queryBalance() {
            runCatching {
                check(validRuntime())
                val abi = checkNotNull(wallet)
                val request = account()
                main.post {
                    runCatching {
                        requireAccount(request)
                        check(wallet === abi)
                        // Same native entry and arguments as MallWalletUI; no synthetic request or response.
                        KavaReflector.invokeOrThrow(abi.query, null, null, true, false, 0)
                    }.onFailure { log("wallet.query", it) }
                }
            }.onFailure { log("wallet.query.schedule", it) }
        }

        private fun currentCache(abi: WalletAbi): Any {
            check(alive())
            val service = checkNotNull(WeChatInternalServices.getService(context.dexFinder(), abi.plugin)) {
                "wallet service unavailable"
            }
            return checkNotNull(KavaReflector.invokeOrThrow(abi.cache, service)) { "wallet cache unavailable" }
        }

        private fun account(): Account {
            check(alive())
            // refreshSelfWxId reads current userinfo, deliberately avoiding the account API's old login-pref cache.
            val id = WeChatApis.account()?.refreshSelfWxId()?.trim().orEmpty()
            var changed = false
            val snapshot = synchronized(lock) {
                check(alive())
                if (accountId != id) { accountId = id; accountEpoch++; changed = true }
                Account(id, accountEpoch)
            }
            if (changed) HomeSidePanelWalletBalanceSource.publish(this, null)
            check(id.isNotBlank()) { "account not ready" }
            return snapshot
        }

        private fun requireAccount(expected: Account) {
            check(account() == expected) { "account changed during native operation" }
        }

        private fun invalidateAccount() {
            synchronized(lock) { accountId = ""; accountEpoch++ }
            HomeSidePanelWalletBalanceSource.publish(this, null)
        }

        private fun clazz(name: String): Class<*> = checkNotNull(KavaReflector.loadClass(name, loader)) { "class $name" }

        private fun constructor(owner: Class<*>, vararg parameters: Class<*>): Constructor<*> {
            val value = checkNotNull(KavaReflector.findConstructor(owner, *parameters)) { "constructor ${owner.name}" }
            check(value.declaringClass == owner && value.parameterTypes.contentEquals(parameters) && Modifier.isPublic(value.modifiers))
            return value
        }

        private fun field(owner: Class<*>, name: String, type: Class<*>, static: Boolean = false): Field {
            val field = checkNotNull(KavaReflector.findDeclaredField(owner, name)) { "field ${owner.name}.$name" }
            check(field.declaringClass == owner && field.type == type && Modifier.isStatic(field.modifiers) == static)
            return field
        }

        private fun method(
            key: String, owner: Class<*>, name: String, result: Class<*>, vararg parameters: Class<*>,
            static: Boolean = false, abstract: Boolean = false,
        ): Method {
            // Read a fresh key at every locate, including cache hits; never retain a constructor-time key.
            val keyNow = DexMethodCache.runtimeKey(host, loader)
            fun matches(value: Method): Boolean = value.declaringClass == owner && value.name == name &&
                value.returnType == result && value.parameterTypes.contentEquals(parameters) &&
                Modifier.isStatic(value.modifiers) == static && Modifier.isAbstract(value.modifiers) == abstract
            val cached = DexMethodCache.load(prefs, keyNow, loader, key)
            if (cached != null && matches(cached)) return cached
            DexMethodCache.clear(prefs, keyNow, key)
            val resolved = checkNotNull(KavaReflector.findDeclaredMethod(owner, name, *parameters)) {
                "method ${owner.name}.$name"
            }
            check(matches(resolved)) { "ABI mismatch ${owner.name}.$name" }
            DexMethodCache.save(prefs, keyNow, key, resolved)
            return resolved
        }

        private fun releaseBindings() {
            statusInstall?.close(); statusInstall = null
            walletInstall?.close(); walletInstall = null
            status = null; wallet = null
            main.removeCallbacksAndMessages(null)
            hooks.asReversed().forEach { runCatching { it.unhook() }.onFailure { error -> log("unhook", error) } }
            hooks.clear()
            accountId = ""; accountEpoch++
            HomeSidePanelWalletBalanceSource.clear(this)
        }

        override fun close() {
            synchronized(registryLock) { if (current === this) current = null }
            synchronized(lock) {
                if (closed) return
                closed = true
                releaseBindings()
            }
        }

        private fun log(stage: String, error: Throwable) {
            val now = SystemClock.elapsedRealtime()
            val previous = lastLog.putIfAbsent(stage, now)
            if (previous == null || now - previous >= 30_000L && lastLog.replace(stage, previous, now)) {
                HLog.e("[Hchat:PanelNative8080] 微信8.0.80/3220 stage=$stage runtime=$runtime", error)
            }
        }
    }
}
