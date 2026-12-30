package t.mma.hooks.items.homesidepanel.original

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
    private data class Binding(val owner: Any, val reader: () -> Long?, val query: () -> Unit)
    private val lock = Any()
    private var binding: Binding? = null
    private val _updates = MutableStateFlow<Long?>(null)
    val updates: StateFlow<Long?> = _updates.asStateFlow()

    fun install(owner: Any, reader: () -> Long?, query: () -> Unit) {
        synchronized(lock) {
            binding = Binding(owner, reader, query)
            _updates.value = null
        }
    }

    fun clear(owner: Any) {
        synchronized(lock) {
            if (binding?.owner !== owner) return
            binding = null
            _updates.value = null
        }
    }

    fun publish(owner: Any, balance: Long?) {
        synchronized(lock) {
            if (binding?.owner !== owner) return
            _updates.value = balance
        }
    }

    fun read(): Long? {
        val snapshot = synchronized(lock) { binding } ?: return null
        val value = runCatching(snapshot.reader).getOrElse {
            WeLogger.w("HomeSidePanelWallet", "failed to read wallet balance", it)
            null
        }
        return synchronized(lock) { if (binding === snapshot) value else null }
    }

    fun refresh() {
        val snapshot = synchronized(lock) { binding }
        if (snapshot == null) {
            synchronized(lock) { if (binding == null) _updates.value = null }
            return
        }
        val value = runCatching(snapshot.reader).getOrElse {
            WeLogger.w("HomeSidePanelWallet", "failed to read cached wallet balance", it)
            null
        }
        synchronized(lock) {
            if (binding !== snapshot) return
            _updates.value = value
        }
        // Native callbacks own their account generation; never execute them under the source lock.
        if (synchronized(lock) { binding !== snapshot }) return
        runCatching(snapshot.query).onFailure {
            WeLogger.w("HomeSidePanelWallet", "failed to request wallet balance", it)
        }
    }
}
