package t.mma.hooks.items.homesidepanel.original

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import t.mma.hooks.api.core.WeChatApis
import java.math.BigDecimal
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale

data class HomeSidePanelWalletDisplayState(
    val defaultMaskEnabled: Boolean,
    val isMasked: Boolean = defaultMaskEnabled,
) {
    fun toggleFromCard(): HomeSidePanelWalletDisplayState =
        if (!defaultMaskEnabled) this else copy(isMasked = !isMasked)
    fun reset(): HomeSidePanelWalletDisplayState = copy(isMasked = defaultMaskEnabled)
}

data class HomeSidePanelWalletUiState(
    val balanceFen: Long? = null,
    val displayState: HomeSidePanelWalletDisplayState = HomeSidePanelWalletDisplayState(true),
) {
    val displayBalance: String
        get() = if (displayState.isMasked) "******" else formatHomeSidePanelWalletBalance(balanceFen)
    fun withBalance(balanceFen: Long?) = copy(balanceFen = balanceFen)
}

fun formatHomeSidePanelWalletBalance(balanceFen: Long?): String {
    if (balanceFen == null) return "¥ --"
    val formatter = DecimalFormat("#,##0.00", DecimalFormatSymbols(Locale.US))
    return "¥ ${formatter.format(BigDecimal.valueOf(balanceFen, 2))}"
}

/** A verified native owner may publish balances; obsolete owners cannot affect new sessions. */
object HomeSidePanelWalletBalanceSource {
    private data class Binding(val owner: Any, val reader: () -> Long?, val query: () -> Unit, val cancel: () -> Unit)
    private val lock = Any()
    private var binding: Binding? = null
    private var pendingRefresh: (() -> Boolean)? = null
    private val activeConsumers = HashSet<Any>()
    private var consumersTracked = false
    private var demandEpoch = 0L
    private var balanceEpoch = 0L
    private val _updates = MutableStateFlow<Long?>(null)
    val updates: StateFlow<Long?> = _updates.asStateFlow()

    fun install(owner: Any, reader: () -> Long?, query: () -> Unit) = install(owner, reader, query, {})

    fun install(owner: Any, reader: () -> Long?, query: () -> Unit, cancel: () -> Unit) {
        val next = Binding(owner, reader, query, cancel)
        val pending = synchronized(lock) {
            binding = next
            balanceEpoch++
            _updates.value = null
            pendingRefresh.also { pendingRefresh = null }
        }
        // Only replay a real card refresh; metadata installation alone must never query.
        if (pending != null && pending() && synchronized(lock) { binding === next && canRequest() }) {
            refreshIf(pending)
        }
    }

    /** A host owns demand, not the process-wide balance cache or another host's subscription. */
    fun setActive(consumer: Any, active: Boolean) {
        val cancel = synchronized(lock) {
            consumersTracked = true
            if (active) activeConsumers += consumer else activeConsumers -= consumer
            if (activeConsumers.isEmpty()) {
                pendingRefresh = null; demandEpoch++
                binding?.cancel
            } else null
        }
        cancel?.invoke()
    }

    fun removeConsumer(consumer: Any) = setActive(consumer, false)

    fun isRequested(): Boolean = synchronized(lock) { canRequest() }
    fun requestEpoch(): Long = synchronized(lock) { demandEpoch }
    fun isRequested(epoch: Long): Boolean = synchronized(lock) { demandEpoch == epoch && canRequest() }

    fun cancelPending() {
        synchronized(lock) { pendingRefresh = null; demandEpoch++ }
    }

    private fun canRequest(): Boolean = !consumersTracked || activeConsumers.isNotEmpty()

    fun clear(owner: Any) {
        synchronized(lock) {
            if (binding?.owner !== owner) return
            binding = null
            balanceEpoch++
            pendingRefresh = null
            _updates.value = null
        }
    }

    fun publish(owner: Any, balance: Long?) {
        synchronized(lock) {
            if (binding?.owner !== owner) return
            _updates.value = balance
        }
    }

    /** Serialize account retirement with read-result publication, even for the same owner/cache. */
    fun invalidate(owner: Any) {
        synchronized(lock) {
            if (binding?.owner !== owner) return
            balanceEpoch++
            _updates.value = null
        }
    }

    fun readAndPublish(owner: Any) {
        val (snapshot, epoch) = synchronized(lock) {
            val current = binding?.takeIf { it.owner === owner } ?: return
            current to balanceEpoch
        }
        val value = runCatching(snapshot.reader).getOrElse {
            WeLogger.w("HomeSidePanelWallet", "failed to read cached wallet balance", it)
            null
        }
        synchronized(lock) {
            if (binding === snapshot && balanceEpoch == epoch) _updates.value = value
        }
    }

    fun read(): Long? {
        val (snapshot, epoch) = synchronized(lock) { (binding ?: return null) to balanceEpoch }
        val value = runCatching(snapshot.reader).getOrElse {
            WeLogger.w("HomeSidePanelWallet", "failed to read wallet balance", it)
            null
        }
        return synchronized(lock) { if (binding === snapshot && balanceEpoch == epoch) value else null }
    }

    fun refresh() {
        val expected = WeChatApis.account()?.refreshSelfWxId()?.trim().orEmpty()
        val epoch = requestEpoch()
        refreshIf {
            isRequested(epoch) && (expected.isBlank() || WeChatApis.account()?.refreshSelfWxId()?.trim().orEmpty() == expected)
        }
    }

    private fun refreshIf(isCurrent: () -> Boolean) {
        val (snapshot, epoch) = synchronized(lock) {
            if (!canRequest()) return
            binding.also { if (it == null) pendingRefresh = isCurrent } to balanceEpoch
        }
        if (snapshot == null) {
            synchronized(lock) { if (binding == null) _updates.value = null }
            return
        }
        if (!isCurrent()) return
        val value = runCatching(snapshot.reader).getOrElse {
            WeLogger.w("HomeSidePanelWallet", "failed to read cached wallet balance", it)
            null
        }
        if (!isCurrent()) return
        synchronized(lock) {
            if (binding !== snapshot) return
            if (balanceEpoch == epoch) _updates.value = value
        }
        // Native callbacks own their account generation; never execute them under the source lock.
        if (!isCurrent() || synchronized(lock) { binding !== snapshot || !canRequest() }) return
        runCatching(snapshot.query).onFailure {
            WeLogger.w("HomeSidePanelWallet", "failed to request wallet balance", it)
        }
    }
}
