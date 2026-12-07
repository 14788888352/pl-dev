"""Compile the actual FriendDirectNames.kt and check friend-row production wiring.

The JVM part uses only tiny Outline/View/ViewOutlineProvider fixtures, not a
reimplementation of FriendDirectNames. The static part tokenizes real Kotlin:
comments, indentation and line wrapping do not determine contract outcomes.
It intentionally preserves the pre-existing shared WeChatContact.displayName()
and Runtime friendsOnly/member-source semantics. Video private-recipient,
room-name single-flight loading and generation-gated UI publication are checked
as production wiring. Composer-local variable names and media-selection details
are outside this contract. --self-test includes 24 broken-wiring controls.

Run on the Linux CI host (Java 17+, pre-existing compiler JARs):
    python3 scripts/test_friend_direct_row_contract.py --self-test
    KOTLIN_LIB_DIR=/tmp/pl-kotlin-libs python3 scripts/test_friend_direct_row_contract.py

Local source-only checks, without Java/Kotlin execution:
    python3 scripts/test_friend_direct_row_contract.py --static-only --self-test
An independently delivered copy can use --repo-root /path/to/repository.
No Gradle, network downloads, repository writes or Android activity are used.
"""
from __future__ import annotations

import argparse
from dataclasses import dataclass
import os
from pathlib import Path
import re
import subprocess
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parents[1]
BASE = Path("app/src/main/java/t/mma/hooks/items/floatingchat")
HELPER = BASE / "FriendDirectNames.kt"
SURFACE = BASE / "GroupMemberStatisticsSurface.kt"
RUNTIME = BASE / "GroupMemberStatisticsRuntime.kt"
CONTACT = Path("app/src/main/java/t/mma/hooks/api/model/WeChatContact.kt")
HINT = '"好友直达（点击头像查看资料）"'


class ContractError(AssertionError):
    pass


def need(condition: bool, message: str) -> None:
    if not condition:
        raise ContractError(message)


def tokens(source: str) -> list[str]:
    """A lexical scanner, not a Kotlin parser; keep literal contents exact.

    Supports nested block comments, line comments, quoted/character/raw strings
    and the identifiers/numbers used by these production files. Punctuation is
    deliberately single-token, so optional chaining and wrapped calls compare
    independently of spacing. Kotlin compilation remains the behavioral oracle.
    """
    result: list[str] = []
    index = 0
    word = re.compile(r"[A-Za-z_$][A-Za-z0-9_$]*|(?:\d+(?:\.\d+)?(?:[eE][+-]?\d+)?[fFdDlL]?|0[xX][0-9a-fA-F]+)")
    while index < len(source):
        if source[index].isspace():
            index += 1
        elif source.startswith("//", index):
            end = source.find("\n", index + 2)
            index = len(source) if end < 0 else end + 1
        elif source.startswith("/*", index):
            depth = 1
            index += 2
            while index < len(source) and depth:
                if source.startswith("/*", index):
                    depth += 1
                    index += 2
                elif source.startswith("*/", index):
                    depth -= 1
                    index += 2
                else:
                    index += 1
            need(depth == 0, "Unclosed Kotlin block comment")
        elif source.startswith('"""', index):
            end = source.find('"""', index + 3)
            need(end >= 0, "Unclosed Kotlin raw string")
            result.append(source[index:end + 3])
            index = end + 3
        elif source[index] in ('"', "'"):
            start = index
            quote = source[index]
            index += 1
            while index < len(source):
                if source[index] == "\\":
                    index += 2
                elif source[index] == quote:
                    index += 1
                    break
                else:
                    index += 1
            else:
                raise ContractError("Unclosed Kotlin quoted literal")
            result.append(source[start:index])
        else:
            match = word.match(source, index)
            if match:
                result.append(match.group())
                index = match.end()
            else:
                result.append(source[index])
                index += 1
    return result


def positions(scope: list[str], snippet: str | list[str]) -> list[int]:
    part = tokens(snippet) if isinstance(snippet, str) else snippet
    return [i for i in range(len(scope) - len(part) + 1) if scope[i:i + len(part)] == part]


def contains(scope: list[str], snippet: str | list[str]) -> bool:
    return bool(positions(scope, snippet))


def one_position(scope: list[str], snippet: str | list[str], label: str) -> int:
    found = positions(scope, snippet)
    need(len(found) == 1, f"{label}: expected one occurrence, got {len(found)}")
    return found[0]


def closing(scope: list[str], opening: int) -> int:
    pairs = {"(": ")", "[": "]", "{": "}"}
    need(scope[opening] in pairs, "Expected opening delimiter")
    stack = [pairs[scope[opening]]]
    for i in range(opening + 1, len(scope)):
        value = scope[i]
        if value in pairs:
            stack.append(pairs[value])
        elif value in pairs.values():
            need(bool(stack) and value == stack[-1], "Mismatched Kotlin delimiter")
            stack.pop()
            if not stack:
                return i
    raise ContractError("Unclosed Kotlin delimiter")


def braced(scope: list[str], snippet: str, label: str) -> list[str]:
    start = one_position(scope, snippet, label)
    part = tokens(snippet)
    opening = start + len(part) - 1 if part[-1] == "{" else scope.index("{", start + len(part))
    return scope[opening + 1:closing(scope, opening)]


def function(scope: list[str], name: str) -> list[str]:
    return braced(scope, f"fun {name} (", f"function {name}")


def arguments(scope: list[str]) -> list[list[str]]:
    if not scope:
        return []
    result: list[list[str]] = []
    start = index = 0
    while index < len(scope):
        if scope[index] in ("(", "[", "{"):
            index = closing(scope, index) + 1
        elif scope[index] == ",":
            result.append(scope[start:index])
            start = index + 1
            index += 1
        else:
            index += 1
    if start < len(scope):  # Kotlin trailing commas do not add an argument.
        result.append(scope[start:])
    return result


@dataclass
class Call:
    start: int
    end: int
    args: list[list[str]]
    receiver: str | None


def calls(scope: list[str], name: str) -> list[Call]:
    found = []
    starts = sorted(positions(scope, [name, "("]) + positions(scope, [name, "{"]))
    for index in starts:
        if index and scope[index - 1] == "fun":
            continue
        end = closing(scope, index + 1)
        receiver = scope[index - 2] if index >= 2 and scope[index - 1] == "." else None
        args = arguments(scope[index + 2:end]) if scope[index + 1] == "(" else []
        found.append(Call(index, end, args, receiver))
    return found


def only_call(scope: list[str], name: str, label: str) -> Call:
    found = calls(scope, name)
    need(len(found) == 1, f"{label}: expected one {name} call, got {len(found)}")
    return found[0]


def assigned(scope: list[str], name: str) -> list[str]:
    return braced(scope, f"val {name} =", f"initializer {name}")


def listener(scope: list[str], receiver: str) -> list[str]:
    return braced(scope, f"{receiver}.setOnClickListener {{", f"{receiver} click listener")


def layout_args(row: list[str], child: str) -> list[list[str]]:
    found = [call for call in calls(row, "addView") if call.args and call.args[0] == [child]]
    need(len(found) == 1, f"{child}: expected one addView")
    need(len(found[0].args) == 2, f"{child}: expected explicit layout params")
    params = only_call(found[0].args[1], "LayoutParams", f"{child} layout")
    return params.args


def same(scope: list[str], snippet: str) -> bool:
    return scope == tokens(snippet)


GLOBAL_DISPLAY_NAME = r'''
    if (isGroup()) {
        if (!TextUtils.isEmpty(nickname)) return nickname
        return wxId
    }
    if (!TextUtils.isEmpty(remarkName) && !TextUtils.isEmpty(nickname)) {
        return "$remarkName ($nickname)"
    }
    if (!TextUtils.isEmpty(remarkName)) return remarkName
    if (!TextUtils.isEmpty(nickname)) return nickname
    return wxId
'''


def check_contract(surface: list[str], runtime: list[str], contact: list[str]) -> int:
    """Check structure and boundary arguments, never composer-local variable names."""
    groups = 0
    row = braced(surface, "inner class FriendRow", "FriendRow")
    bind = function(row, "bind")
    profile = only_call(surface, "openContactProfile", "avatar-only profile entry")
    need(profile.args == [tokens("contact.wxId")], "Profile recipient must be contact.wxId")
    profile_body = assigned(bind, "profile")
    need(len(calls(profile_body, "openContactProfile")) == 1, "Profile must remain in the row profile listener")
    profile_attachments = [call for call in calls(row, "setOnClickListener") if call.args == [["profile"]]]
    need(len(profile_attachments) == 1 and profile_attachments[0].receiver == "avatarStack",
         "Only avatarStack may attach the profile listener")
    name_listeners = [call for call in calls(row, "setOnClickListener") if call.receiver == "name"]
    need(len(name_listeners) == 1 and name_listeners[0].args == [["null"]], "Nickname listener must be explicitly null")
    need(contains(bind, "name.isClickable = false") and not contains(row, "name.isClickable = true"),
         "Nickname must remain non-clickable after recycled-row binding")
    need(contains(bind, "name.isFocusable = false"), "Nickname must remain non-focusable")
    need(not any(call.receiver is None for call in calls(row, "setOnClickListener")), "The row itself must have no click listener")
    groups += 1

    name = assigned(row, "name")
    need(contains(name, "ellipsize = TextUtils.TruncateAt.END"), "Nickname requires END ellipsize")
    need(contains(name, "maxLines = 1") or contains(name, "setSingleLine(true)"), "Nickname must be single-line")
    params = layout_args(row, "name")
    need(len(params) == 3 and same(params[0], "0") and same(params[1], "-2"), "Nickname must use zero-width weighted layout")
    try:
        weight = float("".join(params[2]).rstrip("fF"))
    except (ValueError, IndexError):
        weight = 0.0
    need(weight == 1.0, "Nickname layout weight must equal one")
    display = only_call(bind, "display", "row-local display priority")
    need(display.receiver == "FriendDirectNames" and display.args == [tokens(value) for value in
         ("contact.remarkName", "roomNickname", "contact.nickname", "contact.wxId")], "Row must use the local display helper in priority order")
    avatar = assigned(row, "avatarStack")
    need(contains(avatar, "FriendDirectNames.decorateAvatar(this)"), "Avatar pixels must use the production circle outline helper")
    groups += 1

    member_list = function(surface, "showMemberList")
    title = assigned(member_list, "title")
    hint = only_call(title, "SpannableString", "friend-direct hint")
    need(hint.args == [[HINT]], "Friend-direct helper title must exactly say 点击头像查看资料")
    need(not contains(member_list, "setOnItemClickListener"), "List items must not add a profile click surface")
    mention = assigned(row, "mention")
    need(contains(row, 'capsuleButton(context, "@", filled = true)'), "Mention control must be an @ button")
    need(contains(mention, "shape = GradientDrawable.OVAL"), "Mention control must retain an oval drawable")
    params = layout_args(row, "mention")
    need(len(params) == 2 and params[0] == params[1], "Mention button must have equal width and height")
    groups += 1

    mention_click = listener(bind, "mention")
    worker = braced(mention_click, "Thread (", "mention worker")
    at = only_call(surface, "sendAt", "real group mention")
    need(at.args == [tokens("boundRoom"), tokens("contact.wxId"), tokens('""')],
         "sendAt must target boundRoom, contact.wxId and an empty suffix")
    need(contains(worker, 'WeChatApis.messages()?.sendAt(boundRoom, contact.wxId, "")'),
         "Mention must use the real messages sendAt API in its worker")
    thread_start = one_position(mention_click, "Thread (", "mention worker start")
    click_prefix = mention_click[:thread_start]
    room_check = "FriendDirectNames.currentRoom(boundRoom, WeChatApis.chatPage()?.currentTalker().orEmpty())"
    need(contains(click_prefix, f"if (closed || !{room_check}) {{"), "Mention click must reject stale or non-group context before starting work")
    need(contains(braced(click_prefix, f"if (closed || !{room_check})", "mention click gate"), "return@setOnClickListener"),
         "Failed mention click room gate must return")
    worker_gates = [f'if ({prefix}!{room_check}) false else WeChatApis.messages()?.sendAt(boundRoom, contact.wxId, "")'
                    for prefix in ("", "closed || ")]
    need(any(contains(worker, gate) for gate in worker_gates),
         "Mention worker must revalidate the same live group immediately before sendAt")
    need(len(calls(mention_click, "currentRoom")) == 2, "Mention needs both click-time and worker-time group checks")
    groups += 1

    reply_click = listener(bind, "reply")
    reply_open = only_call(reply_click, "showQuickReplyDialog", "private reply entry")
    need(len(reply_open.args) >= 2 and reply_open.args[1] == ["contact"], "Reply composer must receive the selected contact")
    composer = function(surface, "showQuickReplyDialog")
    for name in ("sendText", "sendImage", "sendEmoji"):
        need(bool(calls(composer, name)), f"Private reply must retain {name}")
    for name in ("sendText", "sendImage", "sendEmoji", "sendVideo"):
        for call in calls(composer, name):
            need(bool(call.args) and call.args[0] == tokens("contact.wxId"), f"Private reply {name} recipient must be contact.wxId")
    # The production video boundary is videos().send(), not a sendVideo wrapper.
    # Inspect only the API chain and recipient; the selected-media local name is irrelevant.
    video = only_call(composer, "send", "real private video sender")
    video_prefix = tokens("WeChatApis.media()?.videos()?.")
    need(composer[max(0, video.start - len(video_prefix)):video.start] == video_prefix,
         "Private video must use the actual media videos send API")
    need(len(video.args) == 2 and video.args[0] == tokens("contact.wxId"),
         "Private video send recipient must be contact.wxId")
    need(not calls(composer, "sendAt"), "Private reply composer must not become a group mention sender")
    emoji_picker = only_call(composer, "showWeChatEmojiPicker", "native emoji private recipient")
    need(len(emoji_picker.args) >= 2 and same(emoji_picker.args[1], "contact.wxId"), "Native emoji picker talker must remain contact.wxId")
    groups += 1

    opening = function(surface, "showMembers")
    opening_thread = one_position(opening, "Thread (", "room-name worker start")
    opening_prefix = opening[:opening_thread]
    flight_gate = one_position(opening_prefix,
                              "if (loadingMemberNames || activeListDialog?.isShowing == true) return",
                              "room-name single-flight return gate")
    flight_mark = one_position(opening_prefix, "loadingMemberNames = true", "room-name loading acquisition")
    need(flight_gate < flight_mark, "Reject duplicate room-name loads before acquiring the loading flag")
    need(contains(opening_prefix, "val ticket = ++memberListGeneration"),
         "Each room-name opening must capture a fresh generation before launching work")
    need(contains(function(surface, "clear"), "memberListGeneration++"),
         "Clearing the Surface must invalidate in-flight list publication")
    need(contains(opening, "val boundRoom = WeChatApis.chatPage()?.currentTalker().orEmpty()"), "Capture the current room once for this list opening")
    room_read = only_call(surface, "getGroupMemberRoomDisplayNames", "one bulk room-name read per opening")
    need(room_read.args == [["boundRoom"]], "Bulk room-name read must use the bound group")
    loader = braced(opening, "Thread (", "room-name background loader")
    need(len(calls(loader, "getGroupMemberRoomDisplayNames")) == 1, "Bulk room-name lookup must run in the opening worker")
    read_pos = only_call(loader, "getGroupMemberRoomDisplayNames", "loader bulk read").start
    publish_pos = one_position(loader, "activity.runOnUiThread {", "publish member list on UI")
    need(read_pos < publish_pos, "Read room map before posting the member list to the UI")
    publication = braced(loader, "activity.runOnUiThread {", "room-name UI publication")
    need(contains(publication, "if (ticket == memberListGeneration) loadingMemberNames = false"),
         "Only the current generation may release the room-name loading flag")
    publish_gate = braced(publication,
                          f"if (!closed && ticket == memberListGeneration && FriendDirectDialogs.isUsable(activity) && {room_check})",
                          "generation-checked member-list publication gate")
    need(len(calls(publication, "showMemberList")) == 1 and
         contains(publish_gate, "showMemberList(activity, members, boundRoom, roomNames)"),
         "The member list must be created inside the live-generation and current-group gate")
    need(contains(loader, f"{room_check}"), "List publication must discard stale group context")
    need(contains(loader, "showMemberList(activity, members, boundRoom, roomNames)"), "Pass this opening's room-name map to the member list")
    need(contains(member_list, "row.bind(getItem(position), boundRoom, roomNames[getItem(position).wxId])"), "Bind room nicknames by this contact's wxId")
    for name in ("getGroupMemberRoomDisplayName", "getGroupMemberRoomDisplayNames", "getGroupMemberDisplayName", "getDisplayName"):
        need(not calls(row, name) and not calls(member_list, name), "Rows must use the bulk map instead of per-row contact/name reads")
    need(contains(member_list, "fun getCount() = members.size") and contains(member_list, "fun getItem(position: Int) = members[position]"),
         "List adapter must retain the passed member set and order")
    need(not calls(member_list, "filter") and not calls(opening, "filter"), "Surface must not change original member eligibility")
    groups += 1

    load_members = function(runtime, "loadMembers")
    need(contains(load_members, "val onlyFriends = friendsOnly"), "Runtime must preserve the friendsOnly snapshot")
    members = only_call(load_members, "getGroupMembers", "original Runtime member source")
    need(members.args == [["current"]], "Runtime member source must remain the current group")
    need(contains(load_members, "if (onlyFriends) members.filter { it.isFriend() } else members"),
         "Runtime must filter friends only when friendsOnly is enabled")
    need(len(calls(load_members, "filter")) == 1, "Runtime must not add another membership filter")
    need(function(contact, "displayName") == tokens(GLOBAL_DISPLAY_NAME),
         "Shared WeChatContact.displayName() must retain its baseline global semantics")
    groups += 1
    return groups


def replace_tokens(scope: list[str], old: str, new: str, occurrence: int = 0) -> list[str]:
    before, after = tokens(old), tokens(new)
    found = positions(scope, before)
    need(len(found) > occurrence, f"Missing mutation anchor: {old}")
    index = found[occurrence]
    return scope[:index] + after + scope[index + len(before):]


def static_self_test(surface: list[str], runtime: list[str], contact: list[str]) -> int:
    # Re-layout every token and insert comments. Contract outcome stays identical.
    for scope in (surface, runtime, contact):
        need(tokens("\n /* layout-only */ \t".join(scope)) == scope, "Lexer changed semantics under whitespace/comments")
    need(tokens("a/* outer /* nested */ comment */?.b(\"x // y\", '\\n')") == tokens("a?.b(\"x // y\", '\\n')"), "Lexer must preserve literals and skip nested comments")
    check_contract(*(tokens("\n /* layout-only */ \t".join(scope)) for scope in (surface, runtime, contact)))
    row = braced(surface, "inner class FriendRow", "self-test FriendRow")
    worker = braced(listener(function(row, "bind"), "mention"), "Thread (", "self-test worker")
    room_check = "FriendDirectNames.currentRoom(boundRoom, WeChatApis.chatPage()?.currentTalker().orEmpty())"
    worker_gate = next(gate for prefix in ("", "closed || ")
                       if contains(worker, gate := f'if ({prefix}!{room_check}) false else WeChatApis.messages()?.sendAt(boundRoom, contact.wxId, "")'))
    mutations = [
        (0, "name.setOnClickListener(null)", "name.setOnClickListener(profile)"),
        (0, "avatarStack.setOnClickListener(profile)", "name.setOnClickListener(profile)"),
        (0, "name.isClickable = false", "name.isClickable = true"),
        (0, "maxLines = 1 ellipsize = TextUtils.TruncateAt.END", "maxLines = 1 ellipsize = TextUtils.TruncateAt.MIDDLE"),
        (0, "addView(name, LinearLayout.LayoutParams(0, -2, 1f))", "addView(name, LinearLayout.LayoutParams(0, -2, 0f))"),
        (0, "FriendDirectNames.decorateAvatar(this)", "run { }"),
        (0, HINT, '"好友直达（点击昵称查看资料）"'),
        (0, "openContactProfile(contact.wxId)", "openContactProfile(boundRoom)"),
        (0, "contact.remarkName, roomNickname, contact.nickname, contact.wxId", "roomNickname, contact.remarkName, contact.nickname, contact.wxId"),
        (0, 'sendAt(boundRoom, contact.wxId, "")', 'sendAt(contact.wxId, contact.wxId, "")'),
        (0, 'sendAt(boundRoom, contact.wxId, "")', 'sendAt(boundRoom, boundRoom, "")'),
        (0, 'sendAt(boundRoom, contact.wxId, "")', 'sendAt(boundRoom, contact.wxId, "@")'),
        (0, "if (closed || !FriendDirectNames.currentRoom", "if (closed || FriendDirectNames.currentRoom"),
        (0, worker_gate, worker_gate.replace("!FriendDirectNames.currentRoom", "FriendDirectNames.currentRoom")),
        (0, "sendText(contact.wxId,", "sendText(boundRoom,"),
        (0, "sendImage(contact.wxId,", "sendImage(boundRoom,"),
        (0, "sendEmoji(contact.wxId,", "sendEmoji(boundRoom,"),
        (0, "getGroupMemberRoomDisplayNames(boundRoom)", "getGroupMemberRoomDisplayNames(otherRoom)"),
        (0, "getGroupMemberRoomDisplayNames(boundRoom)", "getGroupMemberRoomDisplayName(boundRoom, contact.wxId)"),
        (1, "if (onlyFriends) members.filter { it.isFriend() } else members", "members.filter { it.isFriend() }"),
        (2, 'return "$remarkName ($nickname)"', "return remarkName"),
        (0, "videos()?.send(contact.wxId,", 'videos()?.send("wrong@chatroom",'),
        (0, "if (loadingMemberNames || activeListDialog?.isShowing == true) return",
            "if (activeListDialog?.isShowing == true) return"),
        (0, "if (!closed && ticket == memberListGeneration && FriendDirectDialogs.isUsable(activity) &&",
            "if (!closed && FriendDirectDialogs.isUsable(activity) &&"),
    ]
    for mutation in mutations:
        which, old, new, *occurrence = mutation
        sources = [surface, runtime, contact]
        sources[which] = replace_tokens(sources[which], old, new, occurrence[0] if occurrence else 0)
        try:
            check_contract(*sources)
        except ContractError:
            continue
        raise ContractError(f"Static negative control escaped detection: {old} -> {new}")
    print(f"PASS {len(mutations)} static negative controls plus comment/whitespace invariance", flush=True)
    return len(mutations)


FIXTURES = {
    "Outline.kt": r'''package android.graphics
class Outline {
    var oval: List<Int>? = null
    var calls = 0
    fun setOval(left: Int, top: Int, right: Int, bottom: Int) {
        oval = listOf(left, top, right, bottom)
        calls++
    }
}
''',
    "View.kt": r'''package android.view
import android.graphics.Outline
open class View(var width: Int = 0, var height: Int = 0) {
    var outlineProvider: ViewOutlineProvider? = null
    var clipToOutline = false
}
abstract class ViewOutlineProvider {
    abstract fun getOutline(target: View, outline: Outline)
}
''',
    "Main.kt": r'''package t.mma.hooks.items.floatingchat
import android.graphics.Outline
import android.view.View
import android.view.ViewOutlineProvider

private var cases = 0
private fun test(name: String, body: () -> Unit) {
    body(); cases++; println("PASS $name")
}
private fun name(expected: String, remark: String?, room: String?, nickname: String?, wxId: String = "wxid_fallback") {
    val actual = FriendDirectNames.display(remark, room, nickname, wxId)
    check(actual == expected) { "display expected=<$expected> actual=<$actual>" }
}
private fun oval(provider: ViewOutlineProvider, target: View, expected: List<Int>) {
    val outline = Outline()
    provider.getOutline(target, outline)
    check(outline.calls == 1 && outline.oval == expected) {
        "outline ${target.width}x${target.height}: expected $expected, actual ${outline.oval}"
    }
    val bounds = outline.oval!!
    check(bounds[2] - bounds[0] == bounds[3] - bounds[1]) { "Outline must be a circle, not a non-square ellipse" }
}

fun main() {
    test("remark wins singly over room nickname and global nickname") { name("备注", "备注", "本群", "昵称") }
    test("winning name is trimmed without concatenating lower priorities") { name("备注", " \t备注 \t", "本群", "昵称") }
    test("null or empty remark falls through to this group's nickname") {
        name("本群", null, "本群", "昵称"); name("本群", "", "本群", "昵称")
    }
    test("whitespace and line-only remark fall through to this group's nickname") {
        name("本群", " \t\r\n", " 本群 ", "昵称"); name("本群", "\u3000", "本群", "昵称")
    }
    test("same contact can have different per-opening room nicknames") {
        name("甲群称呼", null, "甲群称呼", "原昵称", "same_wxid")
        name("乙群称呼", null, "乙群称呼", "原昵称", "same_wxid")
    }
    test("missing room nickname uses global nickname") { name("昵称", null, null, "昵称") }
    test("whitespace room nickname uses global nickname") { name("昵称", " ", "\r\n\t", " 昵称 ") }
    test("missing or blank names use wxId") {
        name("wxid_fallback", null, null, null)
        name("wxid_fallback", " ", "\t", "\r\n")
    }
    test("wxId fallback is trimmed and made single line") { name("wx id", null, null, null, " \twx\nid\r ") }
    test("winning remark CR and LF become spaces") { name("备 注 名", "\r\n备\r注\n名\n", "本群", "昵称") }
    test("winning room nickname CRLF is flattened") { name("群  名", null, "\n群\r\n名\r", "昵称") }
    test("winning global nickname is flattened") { name("昵 称", null, " ", " 昵\n称\r") }
    test("empty wxId fallback remains total") { name("", null, null, null, "") }
    test("ordinary current group is valid") { check(FriendDirectNames.currentRoom("a@chatroom", "a@chatroom")) }
    test("enterprise current group is valid") { check(FriendDirectNames.currentRoom("a@im.chatroom", "a@im.chatroom")) }
    test("different room and changed group kind are invalid") {
        check(!FriendDirectNames.currentRoom("a@chatroom", "b@chatroom"))
        check(!FriendDirectNames.currentRoom("a@chatroom", "a@im.chatroom"))
    }
    test("non-group private and official talkers are invalid even when equal") {
        for (talker in listOf("wxid_contact", "gh_official", "a@chatroom.extra", "chatroom")) {
            check(!FriendDirectNames.currentRoom(talker, talker))
        }
    }
    test("empty, whitespace and absent current group are invalid") {
        for ((bound, current) in listOf("" to "", " " to " ", "\t\n" to "\t\n", "" to "a@chatroom", "a@chatroom" to "")) {
            check(!FriendDirectNames.currentRoom(bound, current))
        }
    }
    test("decorating installs an actual clipping outline before measurement") {
        val view = View()
        FriendDirectNames.decorateAvatar(view)
        check(view.clipToOutline); check(view.outlineProvider != null)
        oval(view.outlineProvider!!, view, listOf(0, 0, 0, 0))
    }
    test("square avatar clips the full centered circle") {
        val view = View(54, 54); FriendDirectNames.decorateAvatar(view)
        check(view.clipToOutline); oval(view.outlineProvider!!, view, listOf(0, 0, 54, 54))
    }
    test("wide avatar uses centered square bounds rather than a stretched oval") {
        val view = View(90, 54); FriendDirectNames.decorateAvatar(view)
        oval(view.outlineProvider!!, view, listOf(18, 0, 72, 54))
    }
    test("tall avatar uses centered square bounds") {
        val view = View(54, 90); FriendDirectNames.decorateAvatar(view)
        oval(view.outlineProvider!!, view, listOf(0, 18, 54, 72))
    }
    test("odd wide and tall sizes keep integer-centered circular bounds") {
        val view = View(91, 54); FriendDirectNames.decorateAvatar(view)
        oval(view.outlineProvider!!, view, listOf(18, 0, 72, 54))
        oval(view.outlineProvider!!, View(54, 91), listOf(0, 18, 54, 72))
    }
    test("outline uses callback target size and updates after layout changes") {
        val view = View(100, 20); FriendDirectNames.decorateAvatar(view)
        val provider = view.outlineProvider!!
        oval(provider, View(32, 80), listOf(0, 24, 32, 56))
        view.width = 20; view.height = 100
        oval(provider, view, listOf(0, 40, 20, 60))
        view.width = 0; view.height = 20
        oval(provider, view, listOf(0, 10, 0, 10))
    }
    test("decoration replaces stale providers and re-enables clipping") {
        val view = View(40, 40)
        view.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(target: View, outline: Outline) { error("stale provider used") }
        }
        FriendDirectNames.decorateAvatar(view)
        view.clipToOutline = false
        FriendDirectNames.decorateAvatar(view)
        check(view.clipToOutline); oval(view.outlineProvider!!, view, listOf(0, 0, 40, 40))
    }
    println("PASS $cases executed real FriendDirectNames production behavior cases")
}
''',
}


def run_jvm(root: Path) -> None:
    libraries = Path(os.environ.get("KOTLIN_LIB_DIR", "/tmp/pl-kotlin-libs"))
    jars = sorted(libraries.glob("*.jar"))
    compiler = [jar for jar in jars if jar.name.startswith("kotlin-compiler-embeddable-")]
    stdlibs = [jar for jar in jars if jar.name.startswith("kotlin-stdlib-") and not jar.name.startswith(("kotlin-stdlib-jdk", "kotlin-stdlib-common"))]
    if not compiler or not stdlibs:
        raise SystemExit(f"Missing Kotlin compiler/stdlib in {libraries}; production JVM regression not executed")
    for jar in jars:
        if not zipfile.is_zipfile(jar):
            raise SystemExit(f"Invalid/incomplete dependency: {jar}")
    production = root / HELPER
    if not production.is_file():
        raise SystemExit(f"Missing actual production helper: {production}")
    compiler_classpath = os.pathsep.join(map(str, jars))
    with tempfile.TemporaryDirectory(prefix="pl-friend-direct-row-") as temporary:
        folder = Path(temporary)
        sources = []
        for name, content in FIXTURES.items():
            path = folder / name
            path.write_text(content, encoding="utf-8")
            sources.append(path)
        output = folder / "classes"
        subprocess.run([
            "java", "-Xmx512m", "-cp", compiler_classpath,
            "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-jvm-target", "17",
            "-nowarn", "-no-stdlib", "-no-reflect", "-classpath", str(stdlibs[0]),
            "-d", str(output), *map(str, sources), str(production),
        ], cwd=root, check=True, timeout=120)
        subprocess.run([
            "java", "-cp", str(output) + os.pathsep + compiler_classpath,
            "t.mma.hooks.items.floatingchat.MainKt",
        ], cwd=root, check=True, timeout=45)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repo-root", type=Path, default=ROOT, help="Repository containing the actual app production files")
    parser.add_argument("--static-only", action="store_true", help="Check production wiring without running Java/Kotlin")
    parser.add_argument("--self-test", action="store_true", help="Also prove static checks reject representative broken wiring")
    args = parser.parse_args()
    root = args.repo_root.resolve()
    sources = []
    for relative in (SURFACE, RUNTIME, CONTACT):
        path = root / relative
        if not path.is_file():
            raise SystemExit(f"Missing actual production source: {path}")
        sources.append(tokens(path.read_text(encoding="utf-8")))
    groups = check_contract(*sources)
    print(f"PASS {groups} production row-wiring contract groups", flush=True)
    if args.self_test:
        static_self_test(*sources)
    if args.static_only:
        print("PASS static-only checks; production Kotlin compilation/execution intentionally omitted", flush=True)
    else:
        run_jvm(root)


if __name__ == "__main__":
    main()
