#!/usr/bin/env python3
"""Run settings/picker production Kotlin slices with an existing offline JDK.

The ContactOption/search, filterByIds, selectedFirst and favorite filter enum are
compiled unchanged. The exact picker visibility/remember expressions are lifted
from the production pages into a deterministic keyed-slot remember fixture.
This tests behavior and operation counts, not Android frame time or Compose's
compiler/runtime. No Gradle, downloads, APK, hooks or device execution.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile
import textwrap

import check_native_jump_bar_sdk as tools

ROOT = Path(__file__).resolve().parents[1]
RELATIVE = Path("app/src/main/java/t/mma/ui/miuix")


def section(text: str, start: str, end: str) -> str:
    if text.count(start) != 1:
        raise AssertionError(f"Expected one production section: {start!r}")
    remainder = text[text.index(start):]
    if end not in remainder:
        raise AssertionError(f"Missing production section end: {end!r}")
    return textwrap.dedent(remainder[:remainder.index(end)]).rstrip() + "\n"


def source_contracts(pages: dict[str, str]) -> None:
    page = pages["20"]
    favorite = section(page, "internal fun FavoritePickerPage(", "@Composable\ninternal fun GroupMemberPickerPage(")
    group = section(page, "internal fun GroupMemberPickerPage(", "@Composable\ninternal fun OptionPickerPage(")
    required = {
        "favorite data/query/initial-selection invalidation":
            "remember(favorites, filter, lower, initialSelectedIds)",
        "favorite identity-keyed lazy rows": "items(items = visible, key = { it.localId })",
        "group duplicate-safe identity-keyed lazy rows": "itemsIndexed(items = visible, key = { index, _ -> rowKeys[index] })",
        "group route/data/query/initial-selection invalidation":
            "remember(rows, routeGroup?.id, lower, initialSelectedEntries)",
        "group initial selection index": "initialSelectedEntries.mapTo(HashSet()) { it.substringBefore('/') }",
        "group row-key cache": "remember(visible) { contactPickerRowKeys(visible) }",
    }
    for name, expected in required.items():
        if expected not in page:
            raise AssertionError(f"Missing {name}: {expected}")
    if "selectedIds - visibleIds" not in favorite or "selectedIds + visibleIds" not in favorite:
        raise AssertionError("Favorite select-all must remain limited to the visible result")
    if "request.allowedGroupIds?.let { entry.substringBefore('/') in it } != false" not in group:
        raise AssertionError("The saved group-member candidate restriction changed")
    if "initialSelectedEntries.any { it.substringBefore('/') == option.id }" in group:
        raise AssertionError("Per-group full saved-entry scanning returned")
    if "val groupListState = rememberLazyListState()" not in group or "val memberListState = rememberLazyListState()" not in group:
        raise AssertionError("Independent group/member scroll state must be retained")
    if "SettingsRouteTransition(" not in group or "memberListState.scrollToItem(0)" not in group:
        raise AssertionError("Group-member navigation/scroll behavior changed")
    avatar = section(pages["22"], "suspend fun loadAvatarBitmap(", "internal fun avatarSources(")
    if "= withContext(Dispatchers.IO) {\n    AvatarImageLoader.load(avatarSources(wxId, primary, backup))\n}" not in avatar:
        raise AssertionError("Avatar source resolution must remain inside the existing IO dispatcher boundary")
    print("PASS source contracts: semantic remember keys, keyed lazy rows, scoped select-all, allowed groups, navigation/scroll state and avatar-source IO boundary", flush=True)


def production_slices(pages: dict[str, str]) -> dict[str, str]:
    favorite = section(pages["20"], "internal fun FavoritePickerPage(", "@Composable\ninternal fun GroupMemberPickerPage(")
    group = section(pages["20"], "internal fun GroupMemberPickerPage(", "@Composable\ninternal fun OptionPickerPage(")
    return {
        "contact": section(pages["22"], "internal data class ContactOption(", "internal fun contactPickerRowKeys("),
        "row_keys": section(pages["22"], "internal fun contactPickerRowKeys(", "internal data class MessageBlockContactOption("),
        "order": section(pages["02"], "internal fun List<FeatureSettingsProvider>.filterByIds(", "internal fun newFeatureProviders("),
        "selected": section(pages["22"], "internal fun <T> List<T>.selectedFirst(", "internal fun groupMemberEntry("),
        "entry": section(pages["22"], "internal fun groupMemberEntry(", "internal fun parseGroupMemberEntries("),
        "favorite_enum": section(pages["22"], "internal enum class FavoritePickerFilter(", "internal data class FavoriteMediaPreview("),
        "favorite_visible": section(favorite, "    val lower = query.trim().lowercase(Locale.US)", "    PageScaffold("),
        "group_index": section(group, "    val initialSelectedGroupIds = remember(initialSelectedEntries)", "    var selectedEntries by remember(request)"),
        "group_visible": section(group, "            val lower = query.trim().lowercase(Locale.US)", "            val routeListState ="),
    }


PRELUDE = r'''package t.mma.ui.miuix
import java.util.Locale

// Only the Compose keyed-slot primitive and non-production service models are fixtures.
// All visibility predicates, cache keys, selection partition and order helper below
// are extracted from the checked production snapshot, never restated here.
object Memory {
    data class Slot(val keys: List<Any?>, val value: Any?)
    val slots = mutableListOf<Slot>()
    var cursor = 0
    fun reset() { slots.clear(); cursor = 0 }
    fun begin() { cursor = 0 }
}
@Suppress("UNCHECKED_CAST")
fun <T> remember(vararg keys: Any?, calculation: () -> T): T {
    val index = Memory.cursor++
    val previous = Memory.slots.getOrNull(index)
    if (previous != null && previous.keys == keys.toList()) return previous.value as T
    val value = calculation()
    val slot = Memory.Slot(keys.toList(), value)
    if (index < Memory.slots.size) Memory.slots[index] = slot else Memory.slots.add(slot)
    return value
}
class FeatureSettingsProvider(private val id: String, val identity: Int = 0) {
    fun featureId(): String = id
}
data class FavoriteItem(
    val localId: Long, val type: Int, val title: String, val summary: String = "",
    val tags: List<String> = emptyList()
) {
    fun displayTitle() = title
    fun displaySummary() = summary
}
data class FavoriteView(val rows: List<FavoriteItem>, val ids: Set<String>, val allSelected: Boolean)
class ProbeList<T>(private val values: List<T>) : AbstractList<T>() {
    var reads = 0
    override val size: Int get() = values.size
    override fun get(index: Int): T { reads++; return values[index] }
}
class ProbeSet<T>(private val values: Set<T>) : Set<T> by values {
    var reads = 0
    override fun iterator(): Iterator<T> {
        val delegate = values.iterator()
        return object : Iterator<T> {
            override fun hasNext() = delegate.hasNext()
            override fun next(): T { reads++; return delegate.next() }
        }
    }
}
internal fun option(id: String, label: String = id, group: Boolean = false): ContactOption =
    ContactOption(id, label, group, "", "")
internal fun List<ContactOption>.ids() = map { it.id }
'''


def group_wrapper(name: str, slices: dict[str, str], visible: str | None = None) -> str:
    return f'''
internal fun {name}(groups: List<ContactOption>, members: List<ContactOption>, routeGroup: ContactOption?,
    query: String, initialSelectedEntries: Set<String>, selectedEntries: Set<String> = emptySet()): List<ContactOption> {{
    Memory.begin()
{slices["group_index"]}
{visible if visible is not None else slices["group_visible"]}
    return visible
}}
'''


def favorite_wrapper(name: str, visible: str) -> str:
    return f'''
internal fun {name}(favorites: List<FavoriteItem>, filter: FavoritePickerFilter, query: String,
    initialSelectedIds: Set<String>, selectedIds: Set<String>): FavoriteView {{
    Memory.begin()
{visible}
    return FavoriteView(visible, visibleIds, visibleAllSelected)
}}
'''


HARNESS = r'''
internal fun searchReference(row: ContactOption, lower: String): Boolean =
    lower.isEmpty() || row.label.lowercase(Locale.US).contains(lower) ||
        row.id.lowercase(Locale.US).contains(lower) ||
        row.labels.any { it.lowercase(Locale.US).contains(lower) } ||
        row.extraSummary.lowercase(Locale.US).contains(lower) ||
        row.searchAliases.any { it.lowercase(Locale.US).contains(lower) }

fun contacts() {
    val labels = ProbeList(listOf("Work", "朋友"))
    val aliases = ProbeList(listOf("İSTANBUL", "Remark"))
    val row = ContactOption("WX_ID", "Mixed Name", false, "a", "b", labels,
        extraSummary = "Extra Summary", searchAliases = aliases)
    check(row.matchesSearch("") && labels.reads == 0 && aliases.reads == 0) { "Blank search built an index" }
    val hash = row.hashCode()
    labels.reads = 0; aliases.reads = 0
    check(row.matchesSearch("remark"))
    val firstReads = labels.reads + aliases.reads
    check(firstReads == 4)
    repeat(200) { check(row.matchesSearch("remark")); check(!row.matchesSearch("not-present")) }
    check(labels.reads + aliases.reads == firstReads) { "Every search normalized all source fields again" }
    check(row.searchFieldsLower === row.searchFieldsLower)
    check(row.hashCode() == hash && row == row.copy()) { "Search state changed data-class equality" }
    check(row.copy(label = "Changed").matchesSearch("changed")) { "copy() reused an old index" }
    check(!row.copy(label = "Changed").matchesSearch("mixed name"))
    check(!option("CD", "AB").matchesSearch("bc")) { "A search crossed unrelated fields" }

    val oldLocale = Locale.getDefault()
    Locale.setDefault(Locale.forLanguageTag("tr-TR"))
    var comparisons = 0
    try {
        val words = listOf("Alpha", "中文", "İSTANBUL", "I", "Σ", "ς", "Straße", "Ångström", "👋")
        val queries = listOf("", "alpha", "中文", "i", "i\u0307", "σ", "ς", "strasse", "straße", "👋", "missing", " ", "@", "#")
        repeat(300) { index ->
            val current = ContactOption("WX_$index", words[index % words.size], index % 2 == 0, "", "",
                listOf(words[(index + 1) % words.size]), index % 3 == 0,
                words[(index + 2) % words.size], listOf(words[(index + 3) % words.size]))
            for (query in queries) {
                val lower = query.lowercase(Locale.US)
                check(current.matchesSearch(lower) == searchReference(current, lower)) { "Search changed for $current / $query" }
                comparisons++
            }
        }
    } finally { Locale.setDefault(oldLocale) }
    println("PASS actual ContactOption search: $comparisons old/new Unicode comparisons, locale independence, field boundaries, copy/equality; 400 repeated searches used $firstReads source reads total")
}

fun order() {
    val a = FeatureSettingsProvider("a", 1)
    val b = FeatureSettingsProvider("b", 2)
    val secondB = FeatureSettingsProvider("b", 3)
    val c = FeatureSettingsProvider("c", 4)
    val rows = listOf(a, b, secondB, c)
    check(rows.filterByIds("b", "a", "b").map { it.identity } == listOf(2, 3, 1))
    check(rows.filterByIds().isEmpty())
    check(rows.filterByIds("missing").isEmpty())
    val random = kotlin.random.Random(127)
    repeat(500) {
        val candidates = List(random.nextInt(0, 70)) { FeatureSettingsProvider("id-${random.nextInt(12)}", it) }
        val ids = List(random.nextInt(0, 35)) { "id-${random.nextInt(15)}" }
        val expected = candidates.filter { it.featureId() in ids }.sortedBy { ids.indexOf(it.featureId()) }
        check(candidates.filterByIds(*ids.toTypedArray()) == expected)
    }
    check(listOf(1, 2, 3, 4).selectedFirst { it % 2 == 0 } == listOf(2, 4, 1, 3))
    println("PASS actual ID-order helper: 500 seeded duplicate/missing-ID equivalence cases, first declared position, duplicate providers and stable selected partition")
}

fun groups() {
    Memory.reset()
    val groups = ProbeList(listOf(option("g0", "Zero", true), option("g2", "Two", true), option("g1", "One", true)))
    val members = ProbeList(listOf(option("a", "Alpha"), option("b", "Beta"), option("c", "Gamma")))
    val initial = ProbeSet(linkedSetOf("g2/b", "g2/c", "g1/b"))
    val first = groupVisible(groups, members, null, "", initial)
    check(first.ids() == listOf("g2", "g1", "g0"))
    val groupReads = groups.reads
    check(initial.reads == 3)
    repeat(100) { index ->
        check(groupVisible(groups, members, null, "", initial, setOf("g0/$index")) === first)
    }
    check(groups.reads == groupReads && initial.reads == 3) { "Selection rescanned candidates or saved entries" }
    check(groupVisible(groups, members, null, "one", initial).ids() == listOf("g1"))
    val g2 = option("g2", "Two", true)
    val g1 = option("g1", "One", true)
    val picked = groupVisible(groups, members, g2, "", initial)
    check(picked.ids() == listOf("b", "c", "a"))
    val memberReads = members.reads
    check(groupVisible(groups, members, g2, "", initial, setOf("g2/a")) === picked)
    check(members.reads == memberReads)
    check(groupVisible(groups, members, g2, "  ALPHA  ", initial).ids() == listOf("a"))
    val normalizedReads = members.reads
    check(groupVisible(groups, members, g2, "alpha", initial).ids() == listOf("a"))
    check(members.reads == normalizedReads) { "Equivalent normalized query invalidated visibility" }
    check(groupVisible(groups, members, g1, "", initial).ids() == listOf("b", "a", "c"))
    val changedMembers = members + option("d", "Delta")
    check(groupVisible(groups, changedMembers, g1, "delta", initial).ids() == listOf("d"))
    check(groupVisible(groups, members, g2, "", setOf("g2/a")).ids() == listOf("a", "b", "c"))
    check(groupVisible(groups, members, null, "", setOf("g0/a")).ids() == listOf("g0", "g2", "g1"))

    val duplicateRows = listOf(option("a", "Alpha"), option("b", "Beta"), option("a", "Alpha"),
        option("1:a:0", "Encoded-looking ID"), option("a:0", "Separator ID"), option("", "Blank ID"))
    val keys = contactPickerRowKeys(duplicateRows)
    check(keys.size == duplicateRows.size && keys.toSet().size == keys.size) { "Duplicate or encoded-looking ID collided" }
    check(keys.take(3) == listOf("1:a:0", "1:b:0", "1:a:1"))
    val filtered = duplicateRows.filter { it.label == "Alpha" }
    check(contactPickerRowKeys(filtered) == listOf(keys[0], keys[2])) { "Filtering an unrelated ID changed duplicate occurrence keys" }
    Memory.reset()
    val visibleDuplicates = groupVisible(duplicateRows, emptyList(), null, "alpha", emptySet())
    check(visibleDuplicates.size == 2 && visibleDuplicates.all { it.id == "a" }) { "Duplicate source rows were discarded" }
    check(contactPickerRowKeys(visibleDuplicates).toSet().size == 2)

    Memory.reset()
    val largeGroups = ProbeList(List(1000) { option("g$it", "Group $it", true) })
    val saved = ProbeSet((0 until 5000).mapTo(linkedSetOf()) { "g${it % 1000}/m$it" })
    val stable = groupVisible(largeGroups, emptyList(), null, "", saved)
    repeat(50) { check(groupVisible(largeGroups, emptyList(), null, "", saved, setOf("g0/new")) === stable) }
    check(largeGroups.reads == 1000 && saved.reads == 5000)
    println("PASS production group visibility expressions: query/candidates/route/initial-selection invalidation, live-selection stability; 1,000 groups + 5,000 saved entries + 50 rerenders used 1,000 candidate and 5,000 saved-entry reads")
}

fun favorites() {
    Memory.reset()
    val rows = ProbeList(listOf(
        FavoriteItem(1, 1, "Alpha"), FavoriteItem(2, 2, "Beta", tags = listOf("Work")),
        FavoriteItem(3, 1, "Gamma"), FavoriteItem(4, 3, "Voice", "Alpha source", listOf("Work"))))
    val initial = setOf("3")
    val first = favoriteVisible(rows, FavoritePickerFilter.ALL, "", initial, initial)
    check(first.rows.map { it.localId } == listOf(3L, 1L, 2L, 4L))
    check(first.ids == setOf("1", "2", "3", "4") && !first.allSelected)
    val reads = rows.reads
    repeat(100) { index ->
        val changed = favoriteVisible(rows, FavoritePickerFilter.ALL, "", initial, setOf(index.toString()))
        check(changed.rows === first.rows && changed.ids === first.ids)
    }
    check(rows.reads == reads) { "Favorite selection rebuilt its visible rows" }
    val work = favoriteVisible(rows, FavoritePickerFilter.ALL, " WORK ", initial, setOf("2", "4", "999"))
    check(work.rows.map { it.localId } == listOf(2L, 4L) && work.ids == setOf("2", "4") && work.allSelected)
    check(!favoriteVisible(rows, FavoritePickerFilter.ALL, "work", initial, setOf("2", "999")).allSelected)
    check(favoriteVisible(rows, FavoritePickerFilter.TEXT, "", initial, initial).rows.map { it.localId } == listOf(3L, 1L))
    check(favoriteVisible(rows, FavoritePickerFilter.ALL, "alpha", initial, initial).rows.map { it.localId } == listOf(1L, 4L))
    val changed = rows + FavoriteItem(5, 4, "Newly loaded")
    check(favoriteVisible(changed, FavoritePickerFilter.ALL, "newly", initial, emptySet()).rows.single().localId == 5L)
    check(favoriteVisible(rows, FavoritePickerFilter.ALL, "", setOf("4"), emptySet()).rows.first().localId == 4L)
    println("PASS production favorite visibility expressions: live-selection cache reuse, title/summary/tag/type filters, normalized query, background candidate and initial-selection invalidation, visible-only all-selected")
}

fun reject(label: String, test: () -> Unit) {
    check(runCatching(test).isFailure) { "Negative control was not detected: $label" }
    println("PASS negative control: $label")
}
fun mutations() {
    reject("duplicate ID last-index map") {
        val rows = listOf(FeatureSettingsProvider("a"), FeatureSettingsProvider("b"))
        check(rows.filterByIdsLast("b", "a", "b").map { it.featureId() } == listOf("b", "a"))
    }
    reject("joined search fields crossing boundaries") {
        check(!JoinedContactOption("CD", "AB", false, "", "").matchesSearch("bc"))
    }
    reject("query omitted from group remember keys") {
        Memory.reset()
        val rows = listOf(option("a", "Alpha"), option("b", "Beta"))
        groupWithoutQuery(rows, emptyList(), null, "alpha", emptySet())
        check(groupWithoutQuery(rows, emptyList(), null, "beta", emptySet()).ids() == listOf("b"))
    }
    reject("current selection included in group remember keys") {
        Memory.reset()
        val rows = listOf(option("a"), option("b"))
        val first = groupWithLiveSelection(rows, emptyList(), null, "", setOf("a/member"))
        check(groupWithLiveSelection(rows, emptyList(), null, "", setOf("a/member"), setOf("b/member")) === first)
    }
    reject("loaded favorites omitted from remember keys") {
        Memory.reset()
        val row = FavoriteItem(1, 1, "old")
        favoriteWithoutRows(listOf(row), FavoritePickerFilter.ALL, "", emptySet(), emptySet())
        check(favoriteWithoutRows(listOf(row, FavoriteItem(2, 1, "new")), FavoritePickerFilter.ALL,
            "", emptySet(), emptySet()).rows.size == 2)
    }
    reject("favorite visibility recomputed every rerender") {
        Memory.reset()
        val rows = listOf(FavoriteItem(1, 1, "old"), FavoriteItem(2, 1, "new"))
        val first = favoriteWithoutRemember(rows, FavoritePickerFilter.ALL, "", emptySet(), emptySet())
        check(favoriteWithoutRemember(rows, FavoritePickerFilter.ALL, "", emptySet(), setOf("2")).rows === first.rows)
    }
    reject("duplicate source IDs used as raw lazy row keys") {
        val rows = listOf(option("a"), option("a"))
        check(contactPickerRowKeysRaw(rows).toSet().size == rows.size)
    }
}
fun main() {
    contacts(); order(); groups(); favorites(); mutations()
    println("PASS settings/picker regression: actual production Kotlin slices and seven negative controls; no Gradle or device execution")
}
'''


def build_harness(slices: dict[str, str]) -> str:
    order_bad = slices["order"].replace(".filterByIds(", ".filterByIdsLast(").replace("if (id !in order)", "if (true)")
    contact_bad = slices["contact"].replace("ContactOption", "JoinedContactOption").replace(
        "searchFieldsLower.any { it.contains(lower) }", 'searchFieldsLower.joinToString("").contains(lower)')
    no_query = slices["group_visible"].replace("routeGroup?.id, lower, initialSelectedEntries", "routeGroup?.id, initialSelectedEntries")
    live_selection = slices["group_visible"].replace("lower, initialSelectedEntries)", "lower, initialSelectedEntries, selectedEntries)")
    no_rows = slices["favorite_visible"].replace("remember(favorites, filter, lower, initialSelectedIds)", "remember(filter, lower, initialSelectedIds)")
    no_remember = slices["favorite_visible"].replace("remember(favorites, filter, lower, initialSelectedIds)", "run")
    raw_keys = slices["row_keys"].replace("fun contactPickerRowKeys(", "fun contactPickerRowKeysRaw(").replace(
        '"${option.id.length}:${option.id}:$occurrence"', "option.id")
    for label, original, mutated in (
        ("duplicate ID", slices["order"], order_bad), ("search boundaries", slices["contact"], contact_bad),
        ("group query", slices["group_visible"], no_query), ("live selection", slices["group_visible"], live_selection),
        ("favorite rows", slices["favorite_visible"], no_rows), ("favorite remember", slices["favorite_visible"], no_remember),
        ("duplicate row keys", slices["row_keys"], raw_keys),
    ):
        if original == mutated:
            raise AssertionError(f"Mutation did not change its production slice: {label}")
    return "\n".join((PRELUDE, slices["contact"], slices["row_keys"], slices["order"], slices["selected"], slices["entry"],
        slices["favorite_enum"], group_wrapper("groupVisible", slices),
        favorite_wrapper("favoriteVisible", slices["favorite_visible"]), order_bad, contact_bad,
        group_wrapper("groupWithoutQuery", slices, no_query), group_wrapper("groupWithLiveSelection", slices, live_selection),
        favorite_wrapper("favoriteWithoutRows", no_rows), favorite_wrapper("favoriteWithoutRemember", no_remember), raw_keys, HARNESS))


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source-root", type=Path, default=ROOT)
    parser.add_argument("--toolchain", type=Path, help="Existing offline toolchain directory")
    parser.add_argument("--report", type=Path, help="Optional JSON evidence file")
    args = parser.parse_args()
    source_root = args.source_root.resolve()
    paths = {part: source_root / RELATIVE / f"MiuixSettingsPagePart{part}.kt" for part in ("02", "20", "22")}
    pages = {part: path.read_text(encoding="utf-8") for part, path in paths.items()}
    source_contracts(pages)
    slices = production_slices(pages)
    toolchains = tools.existing_toolchains(args.toolchain)
    java, _ = tools.discover_jdk(toolchains)
    jars, _, version, stdlib, annotations = tools.discover_compiler(toolchains)
    with tempfile.TemporaryDirectory(prefix="hchat-settings-perf-", dir=ROOT.parent) as temporary:
        folder = Path(temporary)
        source = folder / "SettingsUiPerformanceHarness.kt"
        source.write_text(build_harness(slices), encoding="utf-8")
        output = folder / "classes"
        output.mkdir()
        classpath = os.pathsep.join(map(str, (stdlib, annotations)))
        compile_command = [str(java), "-Xmx384m", "-cp", os.pathsep.join(map(str, jars)),
            "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-jvm-target", "17", "-no-stdlib", "-no-reflect",
            "-classpath", classpath, "-d", str(output), str(source)]
        subprocess.run(compile_command, check=True, timeout=120)
        run_command = [str(java), "-Xmx384m", "-cp", os.pathsep.join((str(output), classpath)),
            "t.mma.ui.miuix.SettingsUiPerformanceHarnessKt"]
        log_path = folder / "test.log"
        with log_path.open("w", encoding="utf-8") as stream:
            result = subprocess.run(run_command, stdout=stream, stderr=subprocess.STDOUT, timeout=60)
        log = log_path.read_text(encoding="utf-8", errors="replace")
        print(log, end="", flush=True)
        result.check_returncode()
        if args.report:
            args.report.parent.mkdir(parents=True, exist_ok=True)
            evidence = {
                "status": "PASS", "kotlinVersion": version,
                "scope": "production Kotlin functions and lifted visibility expressions; deterministic remember fixture",
                "fullPageCompiled": False, "deviceTested": False, "gradleInvoked": False, "networkDownloads": False,
                "sliceSha256": {name: hashlib.sha256(value.encode()).hexdigest() for name, value in slices.items()},
                "sources": [path.relative_to(source_root).as_posix() for path in paths.values()],
                "negativeControls": 7, "stdout": log,
                "compileCommand": compile_command, "runCommand": run_command,
            }
            args.report.write_text(json.dumps(evidence, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
