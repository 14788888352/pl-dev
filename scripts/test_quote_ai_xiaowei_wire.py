"""Compile the production codec and execute synthetic protobuf vectors on the JVM.

No Gradle, Android, WeChat class loading, JNI, network, or real service request.
Independent Python wire construction checks complete emitted request bytes; Kotlin
executes actual production parsers against positive, malformed and boundary inputs.
"""
from __future__ import annotations

import base64
import hashlib
import os
from pathlib import Path
import subprocess
import tempfile

from test_quote_ai_runtime import compiler_tools

ROOT = Path(__file__).resolve().parents[1]
BASE = ROOT / "app/src/main/java/t/mma/hooks/items/quoteai/xiaowei"
FIXTURE = ROOT / "scripts/fixtures/quote_ai_xiaowei_wire/Main.kt"
SOURCES = [BASE / "XiaoweiWire.kt", BASE / "XiaoweiContracts.kt", FIXTURE]
MARKER = "[请求编号 01234567-89ab-cdef-0123-456789abcdef]"


def varint(value: int) -> bytes:
    value &= (1 << 64) - 1
    result = bytearray()
    while value >= 128:
        result.append((value & 127) | 128)
        value >>= 7
    result.append(value)
    return bytes(result)


def number(field: int, value: int) -> bytes:
    return varint(field << 3) + varint(value)


def blob(field: int, data: bytes) -> bytes:
    return varint((field << 3) | 2) + varint(len(data)) + data


def text(field: int, value: str) -> bytes:
    return blob(field, value.encode("utf-8"))


def metadata(dialogue: int = 101, server: int = 202) -> bytes:
    return number(5, dialogue) + number(6, server)


def wrap(kind: int, body: bytes, dialogue: int = 101, server: int = 202, before: bool = False) -> bytes:
    value = number(1, kind)
    meta = blob(12, metadata(dialogue, server))
    return blob(1, value + (meta + body if before else body + meta))


def answer(*parts: str, dialogue: int = 101, server: int = 202) -> bytes:
    return wrap(30, blob(16, b"".join(text(2, part) for part in parts)), dialogue, server)


def image(url: str = "https://example.invalid/图🙂.png", file_id: str = "id-中文", key: str = "key", file_type: str = "2") -> bytes:
    return text(1, url) + text(2, file_id) + text(3, key) + text(4, file_type)


def padded(value: bytes, size: int) -> bytes:
    for count in range(size - len(value), max(-1, size - len(value) - 12), -1):
        result = value + blob(99, b"\0" * count)
        if len(result) == size:
            return result
    raise AssertionError("Unable to pad fixture")


def b64(value: str | bytes | None) -> str:
    if value is None:
        return "-"
    if isinstance(value, str):
        value = value.encode("utf-8")
    return base64.b64encode(value).decode("ascii")


def card_result(value: str | None = None, descriptor: tuple[str, str | None, str | None, str] | None = None) -> str:
    if descriptor is None:
        return "\t".join(["C", "202", b64(value), "0", "-", "-", "-", "-", "0", "0"])
    return "\t".join(["C", "202", b64(value), "1", *(b64(part) for part in descriptor), "101", "202"])


def vectors() -> list[tuple[str, str, bytes, int, int, str]]:
    rows: list[tuple[str, str, bytes, int, int, str]] = []

    def add(name: str, operation: str, value: bytes, expected: str, dialogue: int = 101, server: int = 202) -> None:
        rows.append((name, operation, value, dialogue, server, expected))

    start = number(1, 1234567890123) + number(2, 0)
    add("start", "start", start, "S\t1234567890123\t0")
    add("start-order", "start", number(2, 17) + number(1, 9), "S\t9\t17")
    add("start-max-long", "start", number(1, (1 << 63) - 1), f"S\t{(1 << 63) - 1}\t0")
    add("start-signed-error", "start", number(2, -1), "S\t0\t-1")
    add("start-default", "start", number(3, 0), "S\t0\t0")
    unknown = number(99, 999) + varint((100 << 3) | 1) + bytes(8) + blob(101, b"\xff\x00") + varint((102 << 3) | 5) + bytes(4)
    add("start-unknown-wires", "start", start + unknown, "S\t1234567890123\t0")
    add("start-max-tag", "start", start + number(0x1fffffff, 1), "S\t1234567890123\t0")
    add("start-exact-limit", "start", padded(start, 4096), "S\t1234567890123\t0")
    add("start-over-limit", "start", padded(start, 4097), "ERROR")

    receipt = text(1, "instance_中文🙂") + number(2, 9001) + number(4, 0)
    claim = number(1, 1) + number(2, 9001) + text(5, "sid_中文🙂")
    add("receipt", "receipt", receipt, f"R\t{b64('instance_中文🙂')}\t9001\t0\tfalse")
    add("receipt-error", "receipt", text(1, "i") + number(2, 0) + number(4, 31), f"R\t{b64('i')}\t0\t31\tfalse")
    add("receipt-default", "receipt", number(99, 7), f"R\t{b64('')}\t-1\t0\tfalse")
    add("claim", "claim", claim, f"R\t{b64('sid_中文🙂')}\t9001\t0\ttrue")
    add("claim-false", "claim", number(1, 0) + text(5, "sid") + number(2, 7), f"R\t{b64('sid')}\t7\t0\tfalse")
    add("claim-default", "claim", number(99, 7), f"R\t{b64('')}\t-1\t0\tfalse")
    add("claim-not-normal-error-field", "claim", claim + number(4, 19), f"R\t{b64('sid_中文🙂')}\t9001\t0\ttrue")
    add("receipt-max-key", "receipt", text(1, "x" * 512), f"R\t{b64('x' * 512)}\t-1\t0\tfalse")
    add("receipt-over-key", "receipt", text(1, "x" * 513), "ERROR")
    add("claim-over-key", "claim", text(5, "中" * 171), "ERROR")
    add("receipt-exact-limit", "receipt", padded(receipt, 262144), f"R\t{b64('instance_中文🙂')}\t9001\t0\tfalse")
    add("receipt-over-limit", "receipt", padded(receipt, 262145), "ERROR")
    add("claim-exact-limit", "claim", padded(claim, 262144), f"R\t{b64('sid_中文🙂')}\t9001\t0\ttrue")
    add("claim-over-limit", "claim", padded(claim, 262145), "ERROR")

    add("text-unicode", "card", answer("你好，", "世界🙂\né"), card_result("你好，世界🙂\né"))
    add("text-wraps", "card", answer("第一段") + answer("第二段"), card_result("第一段第二段"))
    add("text-foreign-dialogue", "card", answer("foreign", dialogue=102), "NULL")
    add("text-foreign-server", "card", answer("foreign", server=203), "NULL")
    add("text-ignore-foreign", "card", answer("foreign", dialogue=102) + answer("own"), card_result("own"))
    add("text-ignore-wrong-kind", "card", wrap(1, blob(16, text(2, "not text card"))), "NULL")
    add("text-no-meta", "card", blob(1, number(1, 30) + blob(16, text(2, "no identity"))), "NULL")
    add("text-zero-meta", "card", answer("no identity", dialogue=0), "NULL")
    add("text-empty", "card", answer(""), card_result(""))
    add("text-whitespace", "card", answer(" \n\t\u3000"), card_result(" \n\t\u3000"))
    add("text-present-empty-body", "card", wrap(30, blob(16, b"")), card_result(""))
    add("text-no-body", "card", wrap(30, b""), "NULL")
    add("text-foreign-empty-body", "card", answer("", dialogue=102), "NULL")
    generated_url = "http://wxapp.tc.qq.com/285/20304/stodownload?m=&filekey=fixture%2Bkey&hy=SH&storeid=fixture&bizid=1023&is_aigc=1&task_id=fixture"
    generated = (generated_url, None, None, "2")
    markdown = f"![]({generated_url})"
    add("markdown-edit-result", "card", answer("衣服已换成黑色，其余保留。\n\n" + markdown), card_result("衣服已换成黑色，其余保留。", generated))
    add("markdown-image-only", "card", answer(markdown), card_result("", generated))
    add("markdown-https-alt", "card", answer(f"![修改后的图片](<{generated_url.replace('http:', 'https:')}>)"), card_result("", (generated_url.replace("http:", "https:"), None, None, "2")))
    add("markdown-split-text-parts", "card", answer("完成\n![", f"]({generated_url})"), card_result("完成", generated))
    add("markdown-split-matching-wraps", "card", answer("完成\n![](") + answer(generated_url + ")"), card_result("完成", generated))
    add("markdown-identical-repeat", "card", answer(markdown + "\n" + markdown), card_result("", generated))
    add("markdown-conflicting-results", "card", answer(markdown + "\n" + markdown.replace("fixture%2Bkey", "other")), "ERROR")
    add("markdown-with-same-structured-resource", "card", answer("完成\n" + markdown) + wrap(1, blob(3, image(generated_url))), card_result("完成", (generated_url, "id-中文", "key", "2")))
    add("markdown-with-different-structured-resource", "card", answer(markdown) + wrap(1, blob(3, image())), "ERROR")
    add("markdown-foreign-dialogue", "card", answer(markdown, dialogue=102), "NULL")
    add("markdown-foreign-server", "card", answer(markdown, server=203), "NULL")
    add("markdown-foreign-keeps-own-text", "card", answer(markdown, dialogue=102) + answer("识图说明"), card_result("识图说明"))
    for label, value in [
        ("plain-link", generated_url),
        ("normal-markdown-link", f"[示例]({generated_url})"),
        ("ordinary-image", "![](https://example.invalid/example.png)"),
        ("inline-code", "`" + markdown + "`"),
        ("fenced-code", "```markdown\n" + markdown + "\n```"),
        ("tilde-fenced-code", "~~~markdown\n" + markdown + "\n~~~"),
        ("fence-interior-backticks", "```markdown\ntext ``` trailing\n" + markdown + "\n```"),
        ("fence-closure-trailing-text", "```markdown\n``` trailing\n" + markdown + "\n```"),
        ("fence-shorter-closure", "````markdown\n```\n" + markdown + "\n````"),
        ("fence-indented", "   ~~~markdown\n" + markdown + "\n   ~~~"),
        ("inline-long-backticks", "``literal ` text " + markdown + "``"),
        ("indented-code", "    " + markdown),
        ("tab-code", "\t" + markdown),
        ("escaped-image", "\\" + markdown),
        ("incomplete-image", markdown[:-1]),
        ("non-generated", markdown.replace("is_aigc=1", "is_aigc=0")),
        ("missing-generated", markdown.replace("&is_aigc=1", "")),
        ("duplicate-generated", markdown.replace("is_aigc=1", "is_aigc=1&is_aigc=1")),
        ("missing-filekey", markdown.replace("filekey=fixture%2Bkey", "filekey=")),
        ("duplicate-filekey", markdown.replace("filekey=fixture%2Bkey", "filekey=a&filekey=b")),
        ("wrong-host", markdown.replace("wxapp.tc.qq.com", "wxapp.tc.qq.com.example.invalid")),
        ("userinfo-host", markdown.replace("wxapp.tc.qq.com", "wxapp.tc.qq.com@example.invalid")),
        ("userinfo", markdown.replace("wxapp.tc.qq.com", "name@wxapp.tc.qq.com")),
        ("explicit-port", markdown.replace("wxapp.tc.qq.com", "wxapp.tc.qq.com:80")),
        ("wrong-path", markdown.replace("/stodownload", "/another")),
        ("path-traversal", markdown.replace("/285/20304/", "/285/../")),
        ("fragment", markdown[:-1] + "#part)"),
        ("newline", markdown.replace("filekey=", "filekey=\n")),
        ("overlong-url", markdown.replace("fixture%2Bkey", "x" * 4096)),
    ]:
        add("markdown-text-" + label, "card", answer(value), card_result(value))
    add("markdown-code-then-real", "card", answer("`" + markdown + "`\n" + markdown), card_result("`" + markdown + "`", generated))
    add("text-meta-first", "card", wrap(30, blob(16, text(2, "stable")), before=True), card_result("stable"))
    add("text-unknown-fields", "card", answer("stable") + unknown, card_result("stable"))
    add("card-exact-limit", "card", padded(answer("bounded"), 65536), card_result("bounded"))
    add("card-over-limit", "card", padded(answer("bounded"), 65537), "ERROR")
    add("card-positive-dialogue", "card", answer("x"), "ERROR", dialogue=0)
    add("card-positive-server", "card", answer("x"), "ERROR", server=-1)

    url = "https://example.invalid/图🙂.png"
    full_image = wrap(1, blob(3, image()))
    add("image-complete", "card", full_image, card_result(descriptor=(url, "id-中文", "key", "2")))
    add("image-url-only", "card", wrap(1, blob(3, text(1, url))), card_result(descriptor=(url, None, None, "2")))
    add("image-file-only", "card", wrap(1, blob(3, image("", "file", "token", ""))), card_result(descriptor=("", "file", "token", "2")))
    add("image-whitespace-type", "card", wrap(1, blob(3, image(url, "", "", " \t"))), card_result(descriptor=(url, None, None, "2")))
    add("image-missing-key", "card", wrap(1, blob(3, image("", "file", "", "2"))), "NULL")
    add("image-empty", "card", wrap(1, blob(3, b"")), "NULL")
    add("image-foreign-id", "card", wrap(1, blob(3, image()), server=203), "NULL")
    add("image-identical-duplicate", "card", full_image + full_image, card_result(descriptor=(url, "id-中文", "key", "2")))
    add("image-conflicting-duplicate", "card", full_image + wrap(1, blob(3, image("https://example.invalid/other"))), "ERROR")
    add("card-text-and-image", "card", answer("caption🙂") + full_image, card_result("caption🙂", (url, "id-中文", "key", "2")))
    add("card-empty-text-and-image", "card", answer("") + full_image, card_result("", (url, "id-中文", "key", "2")))
    add("image-max-url", "card", wrap(1, blob(3, text(1, "u" * 4096))), card_result(descriptor=("u" * 4096, None, None, "2")))
    add("image-over-url", "card", wrap(1, blob(3, text(1, "u" * 4097))), "ERROR")
    add("image-over-file", "card", wrap(1, blob(3, image("", "i" * 4097, "k"))), "ERROR")
    add("image-over-key", "card", wrap(1, blob(3, image(url, "id", "k" * 129))), "ERROR")
    add("image-over-file-type", "card", wrap(1, blob(3, image(url, "id", "k", "2" * 33))), "ERROR")

    malformed = {
        "empty": b"", "zero-tag": b"\x00", "zero-field": b"\x02\x00",
        "tag-overflow": varint(1 << 32), "truncated-tag": b"\x80",
        "wire-group-open": b"\x1b", "wire-group-close": b"\x1c", "wire-six": b"\x1e", "wire-seven": b"\x1f",
        "truncated-number": varint(99 << 3) + b"\x80",
        "overflow-number": varint(99 << 3) + b"\xff" * 9 + b"\x02",
        "eleven-byte-number": varint(99 << 3) + b"\x80" * 10 + b"\x00",
        "truncated-length": varint((99 << 3) | 2) + b"\x80",
        "negative-length": varint((99 << 3) | 2) + varint(-1),
        "oversized-length": varint((99 << 3) | 2) + varint(1 << 40),
        "length-overrun": b"\x9a\x06\x03\x01",
        "fixed64-truncated": varint((99 << 3) | 1) + bytes(7),
        "fixed32-truncated": varint((99 << 3) | 5) + bytes(3),
    }
    for operation in ("start", "receipt", "claim", "card"):
        for name, value in malformed.items():
            add(f"{operation}-{name}", operation, value, "ERROR")

    add("start-wrong-known-wire", "start", text(1, "a"), "ERROR")
    add("start-duplicate", "start", start + number(1, 8), "ERROR")
    add("receipt-wrong-wire", "receipt", number(1, 1), "ERROR")
    add("receipt-duplicate", "receipt", receipt + text(1, "second"), "ERROR")
    add("claim-wrong-wire", "claim", text(1, "a"), "ERROR")
    add("claim-invalid-bool", "claim", number(1, 2), "ERROR")
    add("claim-duplicate", "claim", claim + number(1, 0), "ERROR")
    add("card-wrong-wrap-wire", "card", number(1, 1), "ERROR")
    add("card-type-wrong-wire", "card", blob(1, text(1, "30")), "ERROR")
    add("card-meta-wrong-wire", "card", blob(1, number(12, 0)), "ERROR")
    add("card-meta-duplicate", "card", blob(1, number(1, 30) + blob(12, metadata() + number(5, 7))), "ERROR")
    add("card-text-wrong-wire", "card", wrap(30, blob(16, number(2, 1))), "ERROR")
    add("card-text-duplicate-body", "card", wrap(30, blob(16, text(2, "a")) + blob(16, text(2, "b"))), "ERROR")
    add("card-image-duplicate-url", "card", wrap(1, blob(3, image() + text(1, url))), "ERROR")
    nested = number(1, 1)
    for _ in range(100):
        nested = blob(1, nested)
    add("card-recursive-schema-rejected", "card", nested, "ERROR")

    bad_utf8 = [b"\xff", b"\xc0\xaf", b"\xed\xa0\x80", b"\xf4\x90\x80\x80", b"\xe2\x82"]
    for index, value in enumerate(bad_utf8):
        add(f"receipt-utf8-{index}", "receipt", blob(1, value), "ERROR")
        add(f"claim-utf8-{index}", "claim", blob(5, value), "ERROR")
        add(f"text-utf8-{index}", "card", wrap(30, blob(16, blob(2, value))), "ERROR")
        add(f"image-utf8-{index}", "card", wrap(1, blob(3, blob(1, value))), "ERROR")
    return rows


def verify_requests(directory: Path, image_bytes: bytes) -> None:
    question = "解释这段话并保留表情🙂\n\n" + MARKER
    content = "引用原文：\n引用原文\n第二行：é / 🙂\n\n我的指令：\n" + question
    initial = blob(1, blob(10, text(1, content)))
    expected = text(1, "hchat_quote_中文") + text(2, "reuse_🙂") + number(3, 6) + number(4, 2) + blob(8, initial) + number(13, 1)
    assert (directory / "text-request.bin").read_bytes() == expected, "text request full wire mismatch"

    digest = hashlib.md5(image_bytes).hexdigest()
    path = str((directory / "原图-🙂.image").resolve())
    image_json = '{"image_edit_ask_msg":{"image_msg":{"md5":"' + digest + '"}}}'
    picture_input = blob(1, text(2, image_json) + blob(11, text(1, path)))
    picture_input += blob(1, blob(10, text(1, "换成浅蓝背景🙂\n\n" + MARKER))) + number(2, 2)
    expected = number(1, 1) + text(2, "hchat_picture_中文") + text(3, digest) + number(4, 22) + blob(5, picture_input) + text(8, "{}")
    assert (directory / "picture-request.bin").read_bytes() == expected, "picture request full wire mismatch"
    assert (directory / "image-md5.txt").read_text(encoding="utf-8") == digest
    print("PASS independent Python golden bytes: complete text/picture requests, Unicode, marker, scene22 and standard file digest")


def main() -> None:
    java, libraries, stdlib = compiler_tools()
    before = {path: hashlib.sha256(path.read_bytes()).hexdigest() for path in SOURCES}
    temp_root = Path(os.environ.get("HCHAT_TEST_TMP", str(ROOT / ".toolchain/test-tmp")))
    temp_root.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix=".quote-xiaowei-wire-", dir=temp_root) as td:
        directory = Path(td)
        output = directory / "classes"
        output.mkdir()
        cases = vectors()
        (directory / "vectors.tsv").write_text("\n".join("\t".join([name, operation, b64(value), str(dialogue), str(server), b64(expected)])
            for name, operation, value, dialogue, server, expected in cases), encoding="utf-8")
        image_bytes = bytes(range(256)) * 64 + "原图内容🙂".encode("utf-8")
        (directory / "原图-🙂.image").write_bytes(image_bytes)
        arguments = ["-jvm-target", "17", "-no-stdlib", "-no-reflect", "-nowarn", "-classpath", str(stdlib), "-d", str(output), *map(str, SOURCES)]
        argfile = directory / "compile.args"
        argfile.write_text("\n".join('"' + argument.replace("\\", "/").replace('"', '\\"') + '"' for argument in arguments), encoding="utf-8")
        utf8 = ["-Dfile.encoding=UTF-8", "-Dsun.stdout.encoding=UTF-8", "-Dsun.stderr.encoding=UTF-8"]
        subprocess.run([java, *utf8, "-Xmx384m", "-cp", str(libraries / "*"), "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "@" + str(argfile)], check=True, timeout=90)
        subprocess.run([java, *utf8, "-cp", os.pathsep.join([str(output), str(stdlib)]), "t.mma.hooks.items.quoteai.xiaowei.MainKt", str(directory)], check=True, timeout=90)
        verify_requests(directory, image_bytes)
    after = {path: hashlib.sha256(path.read_bytes()).hexdigest() for path in SOURCES}
    assert before == after, "Production or fixture sources changed during regression; rerun required"
    for path, digest in after.items():
        print(f"SHA256 {path.relative_to(ROOT)} {digest}")
    print(f"PASS source hashes unchanged; {len(cases)} synthetic protobuf vectors")


if __name__ == "__main__":
    main()
