package t.mma.hooks.items.homesidepanel.panel

internal enum class PanelPage { HOME, SETTINGS, EDIT, ADD_CARD, DETAIL, ADD_ACTION, DISCARD }

/** All transitions are on main. The session performs IO and only promotes a committed draft. */
internal data class PanelEditor(
    val saved: List<PanelCard>,
    val draft: PanelDraft? = null,
    val page: PanelPage = PanelPage.HOME,
    val selected: String? = null,
    val saving: Boolean = false,
) {
    val cards: List<PanelCard> get() = draft?.cards ?: saved
    val current: PanelCard? get() = cards.firstOrNull { it.id == selected }

    fun edit() = copy(draft = PanelDraft(saved), page = PanelPage.EDIT)
    fun change(transform: PanelDraft.() -> PanelDraft): PanelEditor =
        if (saving || draft == null) this else copy(draft = draft.transform())
    fun add(card: PanelCard): PanelEditor {
        if (saving || draft == null || page != PanelPage.ADD_CARD || cards.any { it.id == card.id }) return this
        return change { add(card) }.copy(selected = card.id, page = PanelPage.DETAIL)
    }
    fun actions(id: String) = copy(selected = id, page = PanelPage.ADD_ACTION)
    fun addAction(kind: PanelActionKind): PanelEditor {
        if (saving || draft == null || page != PanelPage.ADD_ACTION) return this
        val card = current ?: return this
        if (card.type != PanelCardType.HORIZONTAL_ACTIONS && card.type != PanelCardType.VERTICAL_ACTIONS) return this
        return change { update(card.copy(actions = card.actions + PanelAction(kind))) }.copy(page = PanelPage.DETAIL)
    }
    fun back(): PanelEditor? = if (saving) this else when (page) {
        PanelPage.HOME -> null
        PanelPage.SETTINGS -> PanelEditor(saved)
        PanelPage.EDIT -> if (draft?.changed == true) copy(page = PanelPage.DISCARD) else PanelEditor(saved)
        PanelPage.DETAIL, PanelPage.ADD_CARD, PanelPage.DISCARD -> copy(page = PanelPage.EDIT, selected = null)
        PanelPage.ADD_ACTION -> copy(page = PanelPage.DETAIL)
    }
    fun finishSave(ok: Boolean) = if (ok) PanelEditor(cards) else copy(saving = false)
}

/** A draft owns only new files. Dropping it must never remove an existing layout's images. */
internal data class PanelDraft(
    val original: List<PanelCard>,
    val cards: List<PanelCard> = original,
    val imports: Set<String> = emptySet(),
) {
    val changed: Boolean get() = cards != original
    val obsolete: Set<String> get() = (original.mapNotNull { it.imageAssetId }.toSet() + imports) -
        cards.mapNotNull { it.imageAssetId }.toSet()

    fun add(card: PanelCard) = if (cards.any { it.id == card.id }) this else copy(cards = cards + card)
    fun remove(id: String) = copy(cards = cards.filterNot { it.id == id })
    fun update(card: PanelCard) = copy(cards = cards.map {
        if (it.id == card.id && it.type == card.type) card else it
    })

    // Merge metadata, not the pre-picker snapshot: scale/height may have changed during decode.
    fun attachImage(result: PanelCard): PanelDraft? {
        val asset = result.imageAssetId ?: return null
        val current = cards.singleOrNull { it.id == result.id && it.type == PanelCardType.IMAGE } ?: return null
        return update(current.copy(imageAssetId = asset, imageWidthPx = result.imageWidthPx,
            imageHeightPx = result.imageHeightPx)).copy(imports = imports + asset)
    }

    fun moveCard(from: Int, to: Int) = copy(cards = cards.moved(from, to))
    fun moveAction(cardId: String, from: Int, to: Int): PanelDraft {
        val card = cards.firstOrNull { it.id == cardId } ?: return this
        return update(card.copy(actions = card.actions.moved(from, to)))
    }

    fun place(move: PanelMove, target: String?, parent: String?): PanelDraft {
        val index = cards.indexOfFirst { it.id == target }.takeIf { it >= 0 } ?: cards.size
        when (move) {
            is PanelMove.Card -> return moveCard(cards.indexOfFirst { it.id == move.card.id },
                index.coerceAtMost(cards.lastIndex))
            is PanelMove.NewCard -> return if (cards.any { it.id == move.card.id }) this
                else copy(cards = cards.toMutableList().apply { add(index, move.card) })
            else -> Unit
        }
        val destination = cards.firstOrNull { it.id == parent } ?: return this
        if (destination.type !in setOf(PanelCardType.HORIZONTAL_ACTIONS, PanelCardType.VERTICAL_ACTIONS)) return this
        val slot = destination.actions.indexOfFirst { it.id == target }.takeIf { it >= 0 } ?: destination.actions.size
        val item: PanelAction
        val base = when (move) {
            is PanelMove.NewAction -> { item = PanelAction(move.kind); this }
            is PanelMove.Action -> {
                val source = cards.firstOrNull { it.id == move.parent } ?: return this
                item = source.actions.firstOrNull { it.id == move.action.id } ?: return this
                if (source.id == parent) return moveAction(source.id, source.actions.indexOf(item),
                    slot.coerceAtMost(source.actions.lastIndex))
                update(source.copy(actions = source.actions - item))
            }
            else -> return this
        }
        return base.update(destination.copy(actions = destination.actions.toMutableList().apply { add(slot, item) }))
    }

    private fun <T> List<T>.moved(from: Int, to: Int): List<T> {
        if (from !in indices || to !in indices || from == to) return this
        return toMutableList().apply { add(to, removeAt(from)) }
    }
}

internal sealed class PanelMove(val title: String) {
    class NewCard(val card: PanelCard) : PanelMove(card.type.title)
    class Card(val card: PanelCard) : PanelMove(card.type.title)
    class NewAction(val kind: PanelActionKind) : PanelMove(kind.title)
    class Action(val parent: String, val action: PanelAction) : PanelMove(action.kind.title)
    val isCard: Boolean get() = this is NewCard || this is Card
}

/** A stable ID, not an index, owns the single outstanding Android document result. */
internal class PanelPicker {
    private var pending: Pair<Int, String>? = null
    fun begin(code: Int, cardId: String): Boolean {
        if (pending != null) return false
        pending = code to cardId
        return true
    }
    fun take(code: Int): String? {
        val current = pending?.takeIf { it.first == code } ?: return null
        pending = null
        return current.second
    }
    fun clear() { pending = null }
}
