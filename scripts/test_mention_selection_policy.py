"""Execute exact production member-picker policies without Gradle or Android.

The production constant, Member declaration and complete policy method bodies are
copied without rewriting. Search UI source wiring is checked independently by
``test_mention_search_ui.py``; this test executes Kotlin, rather than a Python
reimplementation of the policies.
"""
from __future__ import annotations

import hashlib
import json
import os
from pathlib import Path
import re
import subprocess

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "app/src/main/java/t/mma/ui/miuix/MentionSelectionDialogs.kt"
METHODS = (
    "orderedMembers", "resolveSelection", "restoreSelection", "filterMembers", "canClearAll", "toggle", "all",
)


def method(text: str, name: str) -> str:
    """Return a complete production block-bodied policy, unchanged."""
    start = text.index("    internal fun " + name + "(")
    opening = text.index("{", start)
    depth = 0
    for pos in range(opening, len(text)):
        if text[pos] == "{":
            depth += 1
        elif text[pos] == "}":
            depth -= 1
            if depth == 0:
                return text[start:pos + 1]
    raise ValueError(f"Unterminated production policy: {name}")


def digest(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


SCENARIOS = r'''
private var cases = 0
private fun scenario(name: String, body: () -> Unit) {
    try {
        body()
        cases += 1
        println("PASS $name")
    } catch (cause: Throwable) {
        throw AssertionError("FAIL $name", cause)
    }
}
private fun ids(members: List<Member>): List<String> = members.map { it.id }

fun main() {
    with(Policy) {
        val old = listOf(Member("b", "placeholder"), Member("gone", "stale"))
        val actual = listOf(Member("a", "群A"), Member("b", "群B", "avatar"),
            Member("c", "群C"), Member("b", "duplicate"))
        val ordered = orderedMembers(old, actual)
        val chosen = resolveSelection(old, ordered)
        var message = ""
        val report: (String) -> Unit = { message = it }

        scenario("fresh nickname/avatar, stale seed removal and initial selected-first order") {
            check(ids(ordered) == listOf("b", "a", "c"))
            check(ordered.first().nickname == "群B" && ordered.first().avatarUrl == "avatar")
            check(chosen.size == 1 && chosen.first().nickname == "群B")
        }
        scenario("single toggle remains immutable and does not reorder the roster") {
            val newer = toggle(chosen, actual.first(), report)
            check(ids(newer) == listOf("b", "a") && chosen.size == 1)
            check(ids(ordered) == listOf("b", "a", "c"))
            check(toggle(newer, actual.first(), report) == chosen)
            check(all(ordered, chosen, report).size == 3)
            check(all(ordered, ordered, report).isEmpty())
        }

        val searchable = listOf(
            Member("wxid_ALIce_001", "群内Alice", "alice-avatar"),
            Member("WXID_BOB_002", "小博Bob"),
            Member("wxid_blank_003", ""),
            Member("WXID_SPACE_004", "   "),
            Member("id_team_005", "研发Team"),
            Member("literal_006", "100%_[成员]"),
            Member("wxid_dup_007", "群内Alice")
        )
        val originalSearchable = searchable.toList()
        scenario("display nickname and ID both support literal substring search") {
            check(ids(filterMembers(searchable, "群内")) == listOf("wxid_ALIce_001", "wxid_dup_007"))
            check(ids(filterMembers(searchable, "001")) == listOf("wxid_ALIce_001"))
            check(ids(filterMembers(searchable, "wxid_blank")) == listOf("wxid_blank_003"))
            check(ids(filterMembers(searchable, "SPACE_004")) == listOf("WXID_SPACE_004"))
            check(ids(filterMembers(searchable, "%_[")) == listOf("literal_006"))
        }
        scenario("nickname and ID matching ignore case and trim surrounding whitespace") {
            check(ids(filterMembers(searchable, "aLiCe")) == listOf("wxid_ALIce_001", "wxid_dup_007"))
            check(ids(filterMembers(searchable, "  wXiD_bOb_002\t")) == listOf("WXID_BOB_002"))
            check(ids(filterMembers(searchable, "\n  tEaM  \r")) == listOf("id_team_005"))
            check(filterMembers(searchable, "研发 Team").isEmpty())
        }
        scenario("empty and whitespace-only queries preserve every member and order") {
            for (query in listOf("", " ", "\t\r\n  ")) {
                check(filterMembers(searchable, query) == searchable)
            }
            check(filterMembers(emptyList(), "").isEmpty())
            check(filterMembers(emptyList(), "Alice").isEmpty())
            check(searchable == originalSearchable)
        }
        scenario("unmatched query returns an empty list without modifying its input") {
            check(filterMembers(searchable, "不存在的成员").isEmpty())
            check(searchable == originalSearchable)
        }
        scenario("filter keeps saved selected-first order and exact Member payloads") {
            val roster = orderedMembers(listOf(searchable[6], searchable[1]), searchable)
            check(ids(roster).take(2) == listOf("WXID_BOB_002", "wxid_dup_007"))
            val result = filterMembers(roster, "ALICE")
            check(ids(result) == listOf("wxid_dup_007", "wxid_ALIce_001"))
            check(result.last() === searchable.first())
            check(result.last().avatarUrl == "alice-avatar")
            val selected = toggle(listOf(searchable[6]), searchable[0], report)
            check(selected.size == 2)
            check(filterMembers(roster, "ALICE") == result)
            check(filterMembers(roster, "") == roster)
        }
        scenario("search away, add, return, remove and clear query retain hidden selections") {
            val roster = orderedMembers(listOf(searchable[0]), searchable)
            var selected = listOf(searchable[0])
            val aliceView = filterMembers(roster, "alice")
            check(selected.single() == searchable[0])
            val bobView = filterMembers(roster, "bOb")
            selected = toggle(selected, bobView.single(), report)
            check(ids(selected) == listOf("wxid_ALIce_001", "WXID_BOB_002"))
            check(filterMembers(roster, "无结果").isEmpty())
            check(ids(selected) == listOf("wxid_ALIce_001", "WXID_BOB_002"))
            check(filterMembers(roster, "alice") == aliceView)
            selected = toggle(selected, aliceView.first(), report)
            check(ids(selected) == listOf("WXID_BOB_002"))
            check(filterMembers(roster, "") == roster)
            check(ids(selected) == listOf("WXID_BOB_002"))
        }

        val hidden = Member("hidden", "隐藏成员")
        val visible = listOf(Member("v1", "同组一"), Member("v2", "同组二"))
        scenario("canClearAll requires a nonempty fully selected visible range below cap") {
            check(!canClearAll(visible, emptyList()))
            check(!canClearAll(visible, listOf(hidden, visible.first())))
            check(canClearAll(visible, listOf(hidden) + visible))
            check(canClearAll(listOf(visible.first(), visible.first()), listOf(visible.first())))
            check(!canClearAll(emptyList(), emptyList()))
            check(!canClearAll(emptyList(), listOf(hidden)))
        }
        scenario("filtered select-all merges IDs and preserves hidden selection and order") {
            val current = listOf(hidden, visible[1])
            val next = all(visible, current, report)
            check(ids(next) == listOf("hidden", "v2", "v1"))
            check(ids(current) == listOf("hidden", "v2"))
            check(next.first() === hidden)
            check(message.isEmpty())
        }
        scenario("filtered clear-all removes visible IDs only and keeps hidden selections") {
            val hidden2 = Member("hidden2", "另一个隐藏成员")
            val current = listOf(hidden, visible[1], hidden2, visible[0])
            check(all(visible, current, report) == listOf(hidden, hidden2))
            check(current.size == 4)
            check(all(listOf(visible[0], visible[0]), current, report) ==
                listOf(hidden, visible[1], hidden2))
        }
        scenario("select-all deduplicates candidates by ID without replacing current payloads") {
            val current = listOf(hidden)
            val duplicated = listOf(hidden.copy(nickname = "duplicate"), visible[0], visible[0], visible[1])
            val next = all(duplicated, current, report)
            check(ids(next) == listOf("hidden", "v1", "v2"))
            check(next.first() === hidden)
            check(message.isEmpty())
        }
        scenario("zero-result select-all is a selection no-op and raises no cap report") {
            val reports = mutableListOf<String>()
            val current = listOf(hidden)
            check(all(emptyList(), current) { reports += it } == current)
            check(all(emptyList(), emptyList()) { reports += it }.isEmpty())
            check(reports.all { it.isEmpty() })
        }

        val huge = (1..700).map { Member("user$it", "群$it") }
        scenario("original 700-candidate roster, late member and 499 select-all cap") {
            val roster = orderedMembers(listOf(huge.last()), huge)
            check(roster.size == 700 && roster.first().id == "user700")
            val capped = all(huge, listOf(huge.last()), report)
            check(capped.size == 499 && capped.first().id == "user700")
            check(message == "最多选择499位成员，可取消后按需勾选")
            check(ids(capped).distinct().size == 499)
            check(toggle(capped, huge[600], report) == capped)
            check(message == "最多选择499位成员")
            check(all(huge, capped, report).isEmpty())
            val smaller = toggle(capped, capped.first(), report)
            check(toggle(smaller, huge[600], report).size == 499)
            check(resolveSelection(listOf(huge[600]), huge).single().id == "user601")
        }
        scenario("exactly 499 visible candidates select without overflow report") {
            val exact = all(huge.take(499), emptyList(), report)
            check(exact == huge.take(499) && message.isEmpty())
            check(canClearAll(huge.take(499), exact))
            check(all(huge.take(499), exact, report).isEmpty())
        }
        scenario("498 hidden choices plus visible candidates fill one slot and report cap") {
            val current = huge.take(498)
            val candidates = listOf(huge[600], huge[601], huge[600])
            check(!canClearAll(candidates, current))
            val next = all(candidates, current, report)
            check(next == current + huge[600])
            check(next.size == 499 && current.size == 498)
            check(message == "最多选择499位成员，可取消后按需勾选")
        }
        scenario("499 current selections plus partial visible overlap clear only overlap") {
            val current = huge.take(499)
            val candidates = listOf(huge[2], huge[600])
            check(canClearAll(candidates, current))
            val next = all(candidates, current, report)
            check(next == current.filterNot { it.id == huge[2].id })
            check(next.size == 498 && huge[600] !in next && message.isEmpty())
        }
        scenario("499 hidden selections plus disjoint visible range preserve selections and report cap") {
            val current = huge.take(499)
            val candidates = huge.drop(499)
            check(!canClearAll(candidates, current))
            check(all(candidates, current, report) == current)
            check(message == "最多选择499位成员，可取消后按需勾选")
            val reports = mutableListOf<String>()
            check(!canClearAll(emptyList(), current))
            check(all(emptyList(), current) { reports += it } == current)
            check(reports.all { it.isEmpty() })
        }
        scenario("oversized 10000-candidate range respects union order, uniqueness and 499 cap") {
            val enormous = (1..10000).map { Member("large$it", "超大候选$it") }
            val current = listOf(hidden, enormous.last())
            val candidates = enormous + enormous.take(20)
            val next = all(candidates, current, report)
            check(next.size == 499 && ids(next).distinct().size == 499)
            check(next == current + enormous.take(497))
            check(message == "最多选择499位成员，可取消后按需勾选")
            check(canClearAll(candidates, next))
            check(all(candidates, next, report) == listOf(hidden))
            val fresh = all(candidates, emptyList(), report)
            check(fresh == enormous.take(499))
        }
        scenario("cap decisions count unique union IDs rather than duplicated candidates") {
            val current = huge.take(498)
            val candidates = List(700) { huge[600] }
            val next = all(candidates, current, report)
            check(next == current + huge[600] && message.isEmpty())
            val selectedOnly = List(700) { huge[0] }
            check(canClearAll(selectedOnly, current))
            check(all(selectedOnly, current, report) == current.drop(1))
        }
        scenario("absent memory preserves the initial avatar but explicit empty stays empty") {
            check(restoreSelection(old, ordered, null) == chosen)
            check(restoreSelection(old, actual, emptyList()).isEmpty())
        }
        scenario("remembered IDs replace the avatar seed with current roster payloads") {
            val restored = restoreSelection(listOf(actual[0]), actual, listOf("c", "b", "gone", "c"))
            check(ids(restored) == listOf("c", "b"))
            check(restored[1].nickname == "duplicate")
            check(orderedMembers(restored, actual).map { it.id } == listOf("b", "c", "a"))
        }
        scenario("remembered members outside current roster never reselect the avatar") {
            check(restoreSelection(listOf(actual[0]), actual, listOf("gone", "self")).isEmpty())
        }
        scenario("restored selection keeps memory order uniqueness and global cap") {
            val restored = restoreSelection(emptyList(), huge, (huge.reversed() + huge).map { it.id })
            check(restored == huge.reversed().take(499))
        }
        println("PASS actual picker policy: $cases scenarios; production bodies; 700/10000 candidates; 499 cap; search, memory restore and visible-range selection")
    }
}
'''


def main() -> None:
    original = SOURCE.read_bytes()
    text = original.decode("utf-8")
    constant = re.search(r"^    private const val MAX_SELECTED\s*=\s*\d+\s*$", text, re.M)
    member = re.search(r"^    data class Member\([^\n]+\)\s*$", text, re.M)
    if constant is None or member is None:
        raise ValueError("Production MAX_SELECTED or Member declaration was not found")
    extracted = {name: method(text, name) for name in METHODS}
    tool = next(p / ".toolchain" for p in ROOT.parents if (p / ".toolchain").is_dir())
    java = tool / "jdk-21.0.13+9/bin" / ("java.exe" if os.name == "nt" else "java")
    lib = tool / "folded-kotlin"
    std = next(lib.glob("kotlin-stdlib-*.jar"))
    report = ROOT / "build/reports/mention-selection-policy"
    report.mkdir(parents=True, exist_ok=True)
    code = ("package t.mma.ui.miuix\nimport t.mma.ui.miuix.Policy.Member\nobject Policy {\n"
            + constant.group() + "\n" + member.group() + "\n"
            + "\n".join(extracted.values()) + "\n}\n" + SCENARIOS)
    source = report / "PickerPolicy.kt"
    source.write_text(code, encoding="utf-8")
    jar = report / "policy.jar"
    compile_command = [str(java), "-Dfile.encoding=UTF-8", "-cp", str(lib / "*"),
                       "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect",
                       "-classpath", str(std), "-d", str(jar), str(source)]
    run_command = [str(java), "-Dfile.encoding=UTF-8", "-cp", os.pathsep.join((str(jar), str(std))),
                   "t.mma.ui.miuix.PickerPolicyKt"]
    evidence = {
        "production_source": str(SOURCE.relative_to(ROOT)),
        "production_sha256_before": digest(original),
        "extracted_method_sha256": {name: digest(body.encode("utf-8")) for name, body in extracted.items()},
        "production_declarations_copied": [constant.group(), member.group()],
        "compile_command": compile_command,
        "run_command": run_command,
        "gradle_invoked": False,
        "network_downloads": False,
        "device_tested": False,
    }
    try:
        for label, command, timeout in (("compiler", compile_command, 90), ("execution", run_command, 30)):
            result = subprocess.run(command, cwd=ROOT, capture_output=True, encoding="utf-8",
                                    errors="replace", timeout=timeout)
            log = result.stdout + result.stderr
            (report / f"{label}.log").write_text(log, encoding="utf-8")
            print(log, end="", flush=True)
            evidence[f"{label}_exit_code"] = result.returncode
            if label == "execution":
                evidence["scenario_results"] = [line for line in result.stdout.splitlines()
                                                if line.startswith("PASS ")]
                evidence["scenario_count"] = len(evidence["scenario_results"]) - 1
            result.check_returncode()
    finally:
        evidence["production_sha256_after"] = digest(SOURCE.read_bytes())
        evidence["production_source_unchanged"] = (
            evidence["production_sha256_before"] == evidence["production_sha256_after"])
        (report / "result.json").write_text(json.dumps(evidence, ensure_ascii=False, indent=2) + "\n",
                                           encoding="utf-8")
    if not evidence["production_source_unchanged"]:
        raise AssertionError("Production source changed during check; rerun after edits settle")
    print(f"Evidence: {report}", flush=True)


if __name__ == "__main__":
    main()
