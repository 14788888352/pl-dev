"""Verify the shipped cat's real alpha channel with the Python standard library."""
from pathlib import Path
import hashlib
import struct
import zlib


ROOT = Path(__file__).resolve().parents[1]
ICON = ROOT / "app/src/main/res/drawable-nodpi/hchat_message_menu_cat.png"


def pixels(path: Path):
    data = path.read_bytes()
    assert data[:8] == b"\x89PNG\r\n\x1a\n", "menu icon must be a PNG"
    cursor, compressed, header = 8, bytearray(), None
    while cursor < len(data):
        length = struct.unpack_from(">I", data, cursor)[0]
        kind = data[cursor + 4:cursor + 8]
        payload = data[cursor + 8:cursor + 8 + length]
        expected = struct.unpack_from(">I", data, cursor + 8 + length)[0]
        assert zlib.crc32(kind + payload) & 0xffffffff == expected, "PNG chunk CRC mismatch"
        if kind == b"IHDR":
            header = struct.unpack(">IIBBBBB", payload)
        elif kind == b"IDAT":
            compressed.extend(payload)
        cursor += length + 12
        if kind == b"IEND":
            break
    assert header is not None and cursor == len(data), "invalid PNG envelope"
    width, height, depth, color, compression, filtering, interlace = header
    assert 64 <= width == height <= 2048, "cat icon must be a bounded square"
    assert (depth, color, compression, filtering, interlace) == (8, 6, 0, 0, 0), "RGBA8 PNG required"
    raw = zlib.decompress(compressed)
    stride = width * 4
    assert len(raw) == (stride + 1) * height
    previous = bytearray(stride)
    for y in range(height):
        offset = y * (stride + 1)
        algorithm = raw[offset]
        row = bytearray(raw[offset + 1:offset + stride + 1])
        assert algorithm in range(5), "unknown PNG row filter"
        for x in range(stride):
            left = row[x - 4] if x >= 4 else 0
            above = previous[x]
            upper_left = previous[x - 4] if x >= 4 else 0
            if algorithm == 0:
                prediction = 0
            elif algorithm == 1:
                prediction = left
            elif algorithm == 2:
                prediction = above
            elif algorithm == 3:
                prediction = (left + above) // 2
            else:
                p = left + above - upper_left
                distances = (abs(p - left), abs(p - above), abs(p - upper_left))
                prediction = (left, above, upper_left)[distances.index(min(distances))]
            row[x] = (row[x] + prediction) & 255
        yield width, height, y, row
        previous = row


def main():
    transparent = opaque = near_opaque = edge = 0
    for width, height, y, row in pixels(ICON):
        for x in range(width):
            r, g, b, alpha = row[x * 4:x * 4 + 4]
            if alpha:
                assert (r, g, b) == (255, 255, 255), "only a white cat may be visible"
            if x in (0, width - 1) or y in (0, height - 1):
                assert alpha == 0, "an opaque icon background must never be shipped"
            transparent += alpha == 0
            opaque += alpha == 255
            near_opaque += alpha >= 250
            edge += 0 < alpha < 255
    total = width * height
    # The JPEG silhouette is near-black rather than #000000, so preserved
    # coverage includes alpha=254 in its interior as well as fully opaque pixels.
    assert transparent > total // 4 and near_opaque > total // 4 and opaque > 1000 and edge > 100
    feature = (ROOT / "app/src/main/java/t/mma/hooks/items/messagemenuaggregate/MessageMenuAggregateFeature.kt").read_text(encoding="utf-8")
    api = (ROOT / "app/src/main/java/t/mma/hooks/api/message/SingleMessageMenuAggregateApi.kt").read_text(encoding="utf-8")
    assert "createGroupIcon = {" in feature
    assert "context.moduleContext().resources.getDrawable(t.mma.R.drawable.hchat_message_menu_cat, null).mutate()" in feature
    assert "customIcon: Drawable?" in api and "this.icon = customIcon" in api
    print(f"PASS transparent white cat {width}x{height}: transparent={transparent}, opaque={opaque}, antialias={edge}; module resource and native menu provider wired")
    print(f"sha256={hashlib.sha256(ICON.read_bytes()).hexdigest()}")


if __name__ == "__main__":
    main()
