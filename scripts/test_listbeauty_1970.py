#!/usr/bin/env python3
"""Run the actual conversation island, restoration and preference code without Gradle.

Set JAVA_HOME + KOTLIN_LIB_DIR as in check_folded_header_sdk.py. The small Android
stand-ins model view ownership and attachment; this does not test device rendering.
"""
from __future__ import annotations

import os
from pathlib import Path
import subprocess
import tempfile

from check_folded_header_sdk import compile_kotlin, write_stubs

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / 'app/src/main/java/t/mma/hooks/items/conversationlistbeauty'
FILES = [SOURCE / f'Conversation{name}.kt' for name in ('Island', 'Decoration', 'ListBeautySettings')]

ANDROID = {
    'Prefs.kt': '''package android.content
class SharedPreferences {
    val values = mutableMapOf<String, Boolean>()
    fun getBoolean(key: String, defaultValue: Boolean) = values[key] ?: defaultValue
    fun contains(key: String) = key in values
    fun edit() = Editor()
    inner class Editor {
        fun putBoolean(key: String, value: Boolean) = apply { values[key] = value }
        fun remove(key: String) = apply { values.remove(key) }
        fun apply() {}
    }
}
''',
    'Drawable.kt': '''package android.graphics.drawable
open class Drawable
class ColorDrawable(val color: Int): Drawable()
''',
    'Color.kt': '''package android.graphics
object Color { const val TRANSPARENT = 0 }
''',
    'View.kt': '''package android.view
import android.graphics.drawable.Drawable
class ViewTreeObserver {
    val isAlive = true
    val listeners = mutableListOf<OnPreDrawListener>()
    interface OnPreDrawListener { fun onPreDraw(): Boolean }
    fun addOnPreDrawListener(listener: OnPreDrawListener) { listeners.add(listener) }
    fun removeOnPreDrawListener(listener: OnPreDrawListener) { listeners.remove(listener) }
}
open class View {
    companion object { const val VISIBLE = 0; const val GONE = 8 }
    var visibility = VISIBLE
    var background: Drawable? = null
    var paddingLeft = 1; var paddingTop = 2; var paddingRight = 3; var paddingBottom = 4
    var isAttachedToWindow = true
    val viewTreeObserver = ViewTreeObserver()
    val listeners = mutableListOf<OnAttachStateChangeListener>()
    interface OnAttachStateChangeListener {
        fun onViewAttachedToWindow(v: View)
        fun onViewDetachedFromWindow(v: View)
    }
    fun addOnAttachStateChangeListener(listener: OnAttachStateChangeListener) { listeners.add(listener) }
    fun removeOnAttachStateChangeListener(listener: OnAttachStateChangeListener) { listeners.remove(listener) }
    fun setPadding(l: Int, t: Int, r: Int, b: Int) {
        paddingLeft = l; paddingTop = t; paddingRight = r; paddingBottom = b
    }
    fun padding() = listOf(paddingLeft, paddingTop, paddingRight, paddingBottom)
}
open class ViewGroup(vararg val children: View): View() {
    fun getChildAt(index: Int) = children.getOrNull(index)
}
''',
    'ListView.kt': '''package android.widget
import android.view.ViewGroup
import android.graphics.drawable.Drawable
class ListView : ViewGroup() {
    var divider: Drawable? = null
    var dividerHeight: Int = 3
}
''',
    'Snapshot.kt': '''package t.mma.hooks.items.groupbar
internal data class AdapterPositionSnapshot(
    val visiblePosition: Int, val itemCount: Int, val currentRawPosition: Int,
    val previousRawPosition: Int?, val nextRawPosition: Int?,
)
''',
}

BEHAVIOR = '''package t.mma.hooks.items.conversationlistbeauty
import android.content.SharedPreferences
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import android.widget.ListView
import t.mma.hooks.items.groupbar.AdapterPositionSnapshot
import t.mma.hooks.items.conversationlistbeauty.ConversationListBeautySettings as Settings

private fun islands() {
    // Exercise every pin pattern on all non-empty filtered subsets, in both raw and reversed order.
    // The low bits and sign bit do not count as a pin. Invisible rows must never be fetched.
    val pinnedBit = 1L shl 62
    val indices = (0..5).toList()
    var tested = 0
    for (mask in 0..63) {
        fun pinned(raw: Int) = mask and (1 shl raw) != 0
        val flags = indices.map { Long.MIN_VALUE or it.toLong() or if (pinned(it)) pinnedBit else 0L }
        fun verify(visible: List<Int>, filtered: Boolean) {
            for ((position, raw) in visible.withIndex()) {
                val left = visible.getOrNull(position - 1)
                val right = visible.getOrNull(position + 1)
                val snap = if (filtered) AdapterPositionSnapshot(position, visible.size, raw, left, right) else null
                val reads = mutableListOf<Int>()
                val actual = checkNotNull(ConversationIsland.resolve(raw, snap,
                    { check(!filtered); flags.size }, { check(it in visible); reads += it; flags[it] }, { it as Long }))
                check(actual.conversation == flags[raw])
                check(actual.first == (left == null || pinned(raw) != pinned(left)))
                check(actual.last == (right == null || pinned(raw) != pinned(right)))
                check(actual.gapBefore == (left != null && pinned(raw) != pinned(left)))
                check(reads == listOfNotNull(raw, left, right))
                tested++
            }
        }
        verify(indices, false)
        for (subset in 1..63) {
            val visible = indices.filter { subset and (1 shl it) != 0 }
            verify(visible, true)
            verify(visible.reversed(), true)
        }
    }
    check(ConversationIsland.resolve(0, null, { 0 }, { error("empty") }, { 0L }) == null)
    check(ConversationIsland.resolve(0, null, { 1 }, { null }, { 0L }) == null)
    println("PASS $tested native/filtered island bindings, no hidden lookups")
}

private fun recycle() {
    val divider = View().also { it.visibility = 4 }
    val child = ViewGroup(View(), ViewGroup(View(), ViewGroup(View(), divider)))
    val row = ViewGroup(child)
    val original = Drawable(); val island = Drawable(); val pressed = Drawable()
    row.background = original
    repeat(50) {
        val state = ConversationDecoration(row) { _, error -> throw error }
        state.paint(row, island, 12, 8)
        state.paint(child, Drawable())
        state.hideDivider(row)
        check(row.padding() == listOf(13, 10, 15, 4) && state.gap == 8)
        check(row.background === island && divider.visibility == View.GONE)
        row.listeners.single().onViewDetachedFromWindow(row)
        check(row.viewTreeObserver.listeners.isEmpty())
        row.listeners.single().onViewAttachedToWindow(row)
        row.background = pressed
        check(row.viewTreeObserver.listeners.single().onPreDraw())
        check(row.background === island)
        state.restore(); state.restore()
        check(row.background === pressed && child.background == null)
        check(row.padding() == listOf(1, 2, 3, 4) && state.gap == 0)
        check(divider.visibility == 4 && row.listeners.isEmpty() && row.viewTreeObserver.listeners.isEmpty())
        row.background = original
    }
    val shorter = ViewGroup(ViewGroup(View(), ViewGroup(View(), divider)))
    val state = ConversationDecoration(shorter) { _, error -> throw error }
    state.hideDivider(shorter)
    check(divider.visibility == View.GONE)
    divider.visibility = View.VISIBLE
    state.restore()
    check(divider.visibility == View.VISIBLE)
    val list = ListView().also { it.divider = original }
    val native = ConversationListDivider(list)
    native.hide(list); native.hide(list)
    check(list.divider !== original && list.dividerHeight == 0)
    native.restore(list)
    check(list.divider === original && list.dividerHeight == 3)
    native.hide(list); list.divider = pressed; list.dividerHeight = 6
    native.restore(list)
    check(list.divider === pressed && list.dividerHeight == 6)
    println("PASS 50 recycle/press cycles, both divider paths, ownership and listener cleanup")
}

private fun migration() {
    val prefs = SharedPreferences()
    check(Settings.read(prefs) == Settings.Options(false, true, false, true))
    for (show in listOf(false, true)) {
        prefs.values.clear()
        prefs.values.putAll(mapOf("divider" to show, "unread_highlight" to true, "enable" to true))
        val migrated = Settings.read(prefs)
        check(migrated.hideDividers == !show && migrated.islands && migrated.highlightUnread)
        Settings.save(prefs, Settings.KEY_ISLAND, false)
        check(!prefs.contains("divider") && Settings.read(prefs).suppressNativeDividers == !show)
        prefs.values["divider"] = !show
        check(Settings.read(prefs).hideDividers == !show)
        Settings.save(prefs, Settings.KEY_HIDE_DIVIDERS, show)
        check(!prefs.contains("divider") && Settings.read(prefs).hideDividers == show)
        Settings.save(prefs, Settings.KEY_ENABLE, false)
        check(!Settings.read(prefs).suppressNativeDividers && !Settings.read(prefs).islands)
    }
    println("PASS default options, legacy inversion, newer-key priority and master switch")
}
fun main() { islands(); recycle(); migration() }
'''


def main():
    with tempfile.TemporaryDirectory(prefix='listbeauty-1970-') as folder:
        temp = Path(folder)
        stubs = write_stubs(temp, {**ANDROID, 'Behavior.kt': BEHAVIOR})
        java, stdlib, classes = compile_kotlin(temp, [*FILES, *stubs])
        subprocess.run([java, '-cp', os.pathsep.join(map(str, [classes, stdlib])),
                        't.mma.hooks.items.conversationlistbeauty.BehaviorKt'], check=True, timeout=30)


if __name__ == '__main__':
    main()
