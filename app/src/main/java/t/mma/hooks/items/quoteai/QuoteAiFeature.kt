package t.mma.hooks.items.quoteai

import android.content.SharedPreferences
import t.mma.event.Events
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.api.message.WeChatMessageChangeApi
import t.mma.hooks.core.BaseFeature
import t.mma.hooks.core.DexInstallScheduler
import t.mma.hooks.core.FeatureContext
import t.mma.preferences.HchatStorage

/** One authoritative source: new, locally sent quote records from the public DB API. */
class QuoteAiFeature : BaseFeature() {
    private var runtime: QuoteAiRuntime? = null
    private var subscription: WeChatMessageChangeApi.Subscription? = null

    override fun featureId(): String = ID
    override fun name(): String = "引用问AI"
    override fun isEnabled(context: FeatureContext): Boolean = true

    override fun onFeatureInit(context: FeatureContext) {
        registerSettingsProvider(QuoteAiSettingsProvider())
    }

    override fun onFeatureInstall(context: FeatureContext) {
        val prefs = HchatStorage.preferences(context.hostContext(), QuoteAiSettings.PREFS_NAME)
        val ticket = DexInstallScheduler.installation(ID, "引用问AI", DexInstallScheduler.Stage.WARMUP)
        var alive = true
        fun schedule() {
            ticket.schedule install@ {
                synchronized(this) {
                    if (!alive) return@install true
                    // Image-only setup is independent of AutoCache and file/video locators.
                    val imagesReady = WeChatApis.media()?.images()?.installNativeDownload(context) == true
                    if (subscription != null) return@install imagesReady
                    val changes = WeChatApis.message().changes() ?: return@install false
                    if (!changes.isAvailable) return@install false
                    changes.install()
                    if (!changes.isInstalled) return@install false
                    subscription = changes.subscribe { change ->
                        // UPDATE includes server acknowledgments, reads and media state changes.
                        if (change.isInsert()) synchronized(this) {
                            // An unsubscribed callback may already be in a message-source snapshot.
                            // It must never deliver into a later installation of this Feature object.
                            if (alive) runtime?.onMessage(change.message)
                        }
                    }
                    subscription != null && imagesReady
                }
            }
        }
        fun refresh() {
            synchronized(this) {
                if (!alive) return
                if (QuoteAiSettings.isEnabled(context.hostContext())) {
                    val takeover = QuoteAiSettings.isXiaoweiTakeover(context.hostContext())
                    // Closing the old owner cancels HTTP/native work and revokes its panels,
                    // even for a rapid model -> native -> model toggle (the ABA case).
                    if (runtime?.xiaoweiTakeover?.let { it != takeover } == true) {
                        runtime?.close()
                        runtime = null
                    }
                    if (runtime == null) runtime = QuoteAiRuntime(context.hostContext())
                    schedule()
                } else {
                    runtime?.close()
                    runtime = null
                }
            }
        }
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == QuoteAiSettings.KEY_ENABLE ||
                key == QuoteAiSettings.KEY_XIAOWEI_TAKEOVER) refresh()
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        trackResource {
            synchronized(this) {
                alive = false
                prefs.unregisterOnSharedPreferenceChangeListener(listener)
                ticket.close()
                subscription?.unsubscribe()
                subscription = null
                runtime?.close()
                runtime = null
            }
        }
        subscribe(Events.DexReady::class.java) { refresh() }
        refresh()
    }

    companion object { const val ID = "quote_ai" }
}
