"""Check real WeChat home-list context-menu paths against the APK DEX files."""
from __future__ import annotations

import argparse
import hashlib
import os
from pathlib import Path
import struct
import zipfile

from check_voice_panel_native_apk import Dex


ROOT = Path(__file__).resolve().parents[1]
LONG_CLICK = "onItemLongClick(Landroid/widget/AdapterView;Landroid/view/View;IJ)Z"
CREATE_MENU = "onCreateContextMenu(Landroid/view/ContextMenu;Landroid/view/View;Landroid/view/ContextMenu$ContextMenuInfo;)V"
SELECT_MENU = "onMMMenuItemSelected(Landroid/view/MenuItem;I)V"
LONG_CLICK_LOG = "headercount:%d, postion:%d"
COMPARATOR_BASE = (
    "null cannot be cast to non-null type T of "
    "com.tencent.mm.plugin.mvvmlist.BaseMvvmListItem"
)
ROW_DEBUG = "[%s}]get mmkv editmsg is [%s],get conv editmsg is [%s]"


def instruction_offsets(data: bytes, start: int, size: int):
    """Walk DEX instructions, excluding operands and switch/array payload contents."""
    widths = [1] * 256
    for opcode in (0x02, 0x05, 0x08, 0x13, 0x15, 0x16, 0x19, 0x1A, 0x1C,
                   0x1F, 0x20, 0x22, 0x23, 0x29, 0xFE, 0xFF):
        widths[opcode] = 2
    for low, high in ((0x2D, 0x3D), (0x44, 0x6D), (0x90, 0xAF), (0xD0, 0xE2)):
        widths[low:high + 1] = [2] * (high - low + 1)
    for opcode in (0x03, 0x06, 0x09, 0x14, 0x17, 0x1B, 0x24, 0x25, 0x26,
                   0x2A, 0x2B, 0x2C, 0xFC, 0xFD):
        widths[opcode] = 3
    for low, high in ((0x6E, 0x72), (0x74, 0x78)):
        widths[low:high + 1] = [3] * (high - low + 1)
    widths[0x18] = 5
    widths[0xFA] = widths[0xFB] = 4
    index = 0
    while index < size:
        offset = start + index * 2
        unit = struct.unpack_from("<H", data, offset)[0]
        opcode = unit & 0xFF
        if unit in (0x0100, 0x0200, 0x0300):
            assert index + 2 <= size, "truncated DEX payload header"
            count = struct.unpack_from("<H", data, offset + 2)[0]
            if unit == 0x0100:
                width = 4 + count * 2
            elif unit == 0x0200:
                width = 2 + count * 4
            else:
                assert index + 4 <= size, "truncated DEX array header"
                elements = struct.unpack_from("<I", data, offset + 4)[0]
                width = 4 + (count * elements + 1) // 2
        else:
            width = widths[opcode]
            assert index + width <= size, "truncated DEX instruction"
            yield offset, opcode
        assert index + width <= size, "truncated DEX payload"
        index += width


def string_refs(dex: Dex, method: str) -> set[str]:
    definition = dex.defined.get(method)
    assert definition is not None and definition[1] > 0, f"method missing: {method}"
    code = definition[1]
    insns_size = struct.unpack_from("<I", dex.data, code + 12)[0]
    insns = code + 16
    result = set()
    for offset, opcode in instruction_offsets(dex.data, insns, insns_size):
        if opcode == 0x1A:
            string_index = struct.unpack_from("<H", dex.data, offset + 2)[0]
        elif opcode == 0x1B:
            string_index = struct.unpack_from("<I", dex.data, offset + 2)[0]
        else:
            continue
        if string_index < len(dex.strings):
            result.add(dex.strings[string_index])
    return result


def verify_instruction_decoder() -> None:
    # The operands and payload deliberately look like const-string instructions.
    units = [0x0014, 0x001A, 0, 0x001A, 1, 0x001B, 2, 0,
             0x0300, 2, 2, 0, 0x001A, 0, 0x000E]
    code = 4
    data = bytes(code + 12) + struct.pack("<I", len(units)) + struct.pack("<" + "H" * len(units), *units)
    fake = type("FakeDex", (), {"data": data, "defined": {"test": (1, code)},
                                  "strings": ["operand-only", "const", "jumbo"]})()
    assert string_refs(fake, "test") == {"const", "jumbo"}
    print("PASS DEX decoder excludes operands and array payloads from string evidence")


def load_apk(path: Path) -> tuple[dict[str, Dex], str]:
    digest = hashlib.sha256(path.read_bytes()).hexdigest()
    with zipfile.ZipFile(path) as archive:
        dexes = {
            name: Dex(archive.read(name))
            for name in archive.namelist()
            if name.startswith("classes") and name.endswith(".dex")
        }
    assert "classes11.dex" in dexes, f"home-list DEX is missing: {path}"
    return dexes, digest


def verify_profile(
    label: str,
    path: Path,
    menu_class: str,
    row_class: str,
    callback_class: str,
    compare_class: str,
    row_accessor: str,
) -> None:
    dexes, digest = load_apk(path)
    primary = dexes["classes11.dex"]
    menu = f"Lcom/tencent/mm/ui/conversation/{menu_class};"
    row = f"Lcom/tencent/mm/storage/{row_class};"
    callback = f"L{callback_class};"
    compare = f"L{compare_class};"

    long_click = f"{menu}->{LONG_CLICK}"
    create_menu = f"{menu}->{CREATE_MENU}"
    compare_method = f"{compare}->compareTo(Ljava/lang/Object;)I"
    row_method = f"{row}->{row_accessor}()Ljava/lang/String;"
    assert long_click in primary.defined, f"{label}: missing home long-click {long_click}"
    assert create_menu in primary.defined, f"{label}: missing native menu builder {create_menu}"
    assert LONG_CLICK_LOG in string_refs(primary, long_click), f"{label}: long-click anchor drifted"
    assert menu in primary.classes
    assert "Landroid/widget/AdapterView$OnItemLongClickListener;" in primary.classes[menu]["interfaces"]
    assert "Landroid/view/View$OnCreateContextMenuListener;" in primary.classes[menu]["interfaces"]

    menu_fields = [field for field in primary.fields if field.startswith(menu + "->")]
    assert f"{menu}->n:{callback}" in menu_fields, f"{label}: callback field drifted"
    assert any(field.startswith(menu + "->") and field.endswith(":Landroid/app/Activity;") for field in menu_fields)
    assert any(field.startswith(menu + "->") and field.endswith(":Ljava/lang/String;") for field in menu_fields)
    assert any(field.startswith(menu + "->") and field.endswith(":" + row) for field in menu_fields)

    all_classes = {owner: metadata for dex in dexes.values() for owner, metadata in dex.classes.items()}
    all_methods = {method for dex in dexes.values() for method in dex.methods}
    all_fields = {field for dex in dexes.values() for field in dex.fields}
    assert callback in all_classes and all_classes[callback]["access"] & 0x200
    assert f"{callback}->{SELECT_MENU}" in all_methods
    assert compare_method in primary.defined
    assert any(field.startswith(compare + "->") and field.endswith(":" + row) for field in primary.fields)

    row_chain = []
    current = row
    while current in all_classes:
        row_chain.append(current)
        current = all_classes[current]["super"]
    assert any(field.startswith(owner + "->field_username:Ljava/lang/String;") for owner in row_chain for field in all_fields)
    assert any(field.startswith(owner + "->field_flag:J") for owner in row_chain for field in all_fields)
    assert {"MicroMsg.Conversation", ROW_DEBUG} <= string_refs(primary, row_method)
    compare_super = all_classes[compare]["super"]
    # A referenced method_id may be defined in another DEX; only inspect code_items.
    base_methods = [
        method for dex in dexes.values() for method, (_, code) in dex.defined.items()
        if code > 0 and method.startswith(compare_super + "->")
        and COMPARATOR_BASE in string_refs(dex, method)
    ]
    assert base_methods, f"{label}: comparator superclass anchor drifted"

    print(
        f"PASS {label}: {menu_class}.onItemLongClick -> {menu_class}.onCreateContextMenu; "
        f"{compare_class}.compareTo; sha256={digest}"
    )


def verify_sources() -> None:
    locator = (ROOT / "app/src/main/java/t/mma/hooks/items/quickcontactedit/ConversationMenuLocator.kt").read_text(encoding="utf-8")
    host = (ROOT / "app/src/main/java/t/mma/hooks/items/globalprioritypin/GlobalPriorityPinHostAbi.kt").read_text(encoding="utf-8")
    runtime = (ROOT / "app/src/main/java/t/mma/hooks/items/globalprioritypin/GlobalPriorityPinRuntime.kt").read_text(encoding="utf-8")
    assert LONG_CLICK_LOG in locator
    assert '"onCreateContextMenu"' in locator
    assert 'val compare = host.compare ?: run {' in runtime
    assert 'hook(create, object : XC_MethodHook()' in runtime
    assert 'val ordering: Pair<Method, Field>? = runCatching { locate(context, MVVM' in host
    print("PASS production locator keeps menu installation independent from comparator availability")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apk-8078", type=Path, default=os.getenv("WECHAT_APK_8078"))
    parser.add_argument("--apk-8080", type=Path, default=os.getenv("WECHAT_APK_8080"))
    args = parser.parse_args()
    verify_instruction_decoder()
    verify_sources()
    if args.apk_8078:
        verify_profile("8.0.78/3180", args.apk_8078, "s3", "k4", "kj5/v4", "jo5/z", "z0")
    if args.apk_8080:
        verify_profile("8.0.80/3220", args.apk_8080, "x3", "l4", "ak5/u4", "cp5/a0", "A0")


if __name__ == "__main__":
    main()
