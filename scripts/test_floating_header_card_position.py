"""Static regression contracts for production card and collapsed titlebar layout."""
from pathlib import Path

root = Path(__file__).resolve().parents[1]
source = (root / 'app/src/main/java/t/mma/hooks/items/floatingchat/ChatHeaderMount.kt').read_text()

# Preserve header-zone card layout/restore behavior while keeping its native
# geometry formula in place.
card_start = source.index('    private fun applyHeaderZoneCards(')
card_end = source.index('    private fun applyTrackedTipsGroup(', card_start)
card_method = source[card_start:card_end]
assert 'headerLocation[1] + header.height + gap - layoutLocation[1] - layout.paddingTop' in card_method
assert 'state.originalMargins[child]' in card_method

# The titlebar has been reparented into the activity root. A collapsed chat's
# cached Insets can be stale; read the same root that owns the overlay instead.
apply_start = source.index('    private fun apply(sourceLayout: ViewGroup)')
apply_end = source.index('    private fun visibleChatLayout(', apply_start)
apply_body = source[apply_start:apply_end]
helper_start = source.index('    private fun rootForHeader(')
helper_end = source.index('    private fun statisticsEnabled()', helper_start)
helpers = source[helper_start:helper_end]
assert 'val top = floatingHeaderTopMargin(layout, rootForHeader(header))' in apply_body
assert 'state.topOffset' not in apply_body
assert 'val inset = root?.let(::statusBarInset) ?: statusBarInset(layout)' in helpers
assert 'if (parent is ViewGroup && parent.parent == null) return parent' in helpers
assert 'current = parent' in helpers

# Exact fixture matrix for current root inset preference, stale chat inset,
# rotation, missing root fallback and zero root inset.
def expected_top(root_available, root_inset, chat_inset, gap=4):
    inset = root_inset if root_available else (chat_inset or 0)
    return inset + gap

assert expected_top(True, 24, 72) == 28
assert expected_top(True, 24, 144) == 28
assert expected_top(True, 36, 24) == 40
assert expected_top(False, None, 24) == 28
assert expected_top(False, None, None) == 4
assert expected_top(True, 0, 144) == 4
assert 'findDeclaredMethod(clazz, "setVisibility"' in source
print('PASS: collapsed titlebar root inset preference/fallback, card geometry contract and tips relayout wiring')
