"""Verify the voice hook manifest against production; --apk also checks the real DEX.

No Gradle, APK generation, emulator or third-party Python package is used.
python scripts/check_voice_panel_native_apk.py --apk /path/to/wechat8078.apk
"""
from pathlib import Path
import argparse
import hashlib
import json
import re
import struct
import zipfile

ROOT = Path(__file__).resolve().parents[1]
MANIFEST = ROOT / 'docs/VOICE_PANEL_NATIVE_8078_EVIDENCE.json'
SOURCE = ROOT / 'app/src/main/java/t/mma/hooks/items/voicepreview/VoicePanelMessageClicks.kt'


class Dex:
    def __init__(self, data):
        self.data = data
        assert data[:4] == b'dex\n', 'Expected ordinary DEX'
        count, offset = self.words(56, 2)
        self.strings = []
        for i in range(count):
            string_offset = self.words(offset + i * 4, 1)[0]
            _, start = self.uleb(string_offset)
            self.strings.append(data[start:data.index(b'\0', start)].decode('utf-8', errors='replace'))
        count, offset = self.words(64, 2)
        self.types = [self.strings[self.words(offset + i * 4, 1)[0]] for i in range(count)]
        count, offset = self.words(72, 2)
        self.protos = []
        for i in range(count):
            _, result, parameters = self.words(offset + i * 12, 3)
            params = []
            if parameters:
                size = self.words(parameters, 1)[0]
                params = [self.types[struct.unpack_from('<H', data, parameters + 4 + j * 2)[0]] for j in range(size)]
            self.protos.append('(' + ''.join(params) + ')' + self.types[result])
        count, offset = self.words(88, 2)
        self.methods = []
        for i in range(count):
            owner, proto, name = struct.unpack_from('<HHI', data, offset + i * 8)
            self.methods.append(self.types[owner] + '->' + self.strings[name] + self.protos[proto])
        self.defined = {}
        count, offset = self.words(96, 2)
        for i in range(count):
            class_data = self.words(offset + i * 32 + 24, 1)[0]
            if not class_data:
                continue
            counts = []
            cursor = class_data
            for _ in range(4):
                value, cursor = self.uleb(cursor)
                counts.append(value)
            for _ in range(counts[0] + counts[1]):
                _, cursor = self.uleb(cursor)
                _, cursor = self.uleb(cursor)
            for size in counts[2:]:
                index = 0
                for _ in range(size):
                    delta, cursor = self.uleb(cursor)
                    flags, cursor = self.uleb(cursor)
                    code, cursor = self.uleb(cursor)
                    index += delta
                    self.defined[self.methods[index]] = (flags, code)

    def words(self, offset, count):
        return struct.unpack_from('<' + 'I' * count, self.data, offset)

    def uleb(self, cursor):
        value, shift = 0, 0
        while True:
            byte = self.data[cursor]
            cursor += 1
            value |= (byte & 127) << shift
            if byte < 128:
                return value, cursor
            shift += 7
            assert shift <= 28, 'Invalid ULEB128'


def verify_sources(manifest, source):
    assert len(manifest['entries']) == 5
    expected = [
        ('bq', 'g0', 1, 2, True), ('iq', 'g0', 1, 2, True),
        ('nq', 'b', 2, 3, None), ('nq', 'e', 1, 2, None), ('nq', 'q', 1, 2, None),
    ]
    for entry, (owner, name, chat, message, result) in zip(manifest['entries'], expected):
        assert entry['descriptor'].startswith('Lcom/tencent/mm/ui/chatting/viewitems/' + owner + ';->' + name + '(')
        assert (entry['chatIndex'], entry['messageIndex'], entry['consumedResult']) == (chat, message, result)
        assert entry['descriptor'].endswith('Z' if result is True else 'V')
        owner_pattern = r'cls\("com\.tencent\.mm\.ui\.chatting\.viewitems\.' + owner + r'"\)' if owner != 'nq' else 'voice'
        result_pattern = r'java\.lang\.Boolean\.TYPE' if result is True else r'Void\.TYPE'
        assert re.search(r'entry\(' + owner_pattern + r', "' + name + r'", ' + result_pattern + ', ' + str(chat) + ', ' + str(message) + ',', source)
    assert 'info.versionName != "8.0.78" || versionCode != 3180L' in source
    assert 'if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()' in source
    assert 'KavaReflector.findMethod(chat, "g")' in source
    assert 'param.result = if (entry.method.returnType == java.lang.Boolean.TYPE) true else null' in source
    assert '"performClick"' not in source and 'VoicePanelClickTarget' not in source


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--apk', type=Path)
    args = parser.parse_args()
    manifest = json.loads(MANIFEST.read_text(encoding='utf-8'))
    verify_sources(manifest, SOURCE.read_text(encoding='utf-8'))
    menu_source = (SOURCE.parent / 'VoicePanelMenus.kt').read_text(encoding='utf-8')
    menu = manifest['menu']
    assert 'private val owner = cls("com.tencent.mm.ui.chatting.viewitems.o0")' in menu_source
    assert 'private val clickOwner = cls("com.tencent.mm.ui.chatting.viewitems.r0")' in menu_source
    assert 'findDeclaredMethod(owner, "a", menu, View::class.java, ContextMenu.ContextMenuInfo::class.java)' in menu_source
    assert 'findDeclaredMethod(clickOwner, "onMMMenuItemSelected", MenuItem::class.java, Integer.TYPE)' in menu_source
    assert 'findDeclaredMethod(tag, "c")' in menu_source
    assert 'findDeclaredField(owner, "a")' in menu_source
    assert 'KavaReflector.invokeOrThrow(b.message, tag)' in menu_source
    assert 'override fun afterHookedMethod' in menu_source and 'override fun beforeHookedMethod' in menu_source
    assert 'param.result' not in menu_source and 'SingleMessageMenuLocator' not in menu_source
    assert menu['normalContextMenuInfo'] is None and menu['selectBeforeAndKeepNativeCleanup']
    assert menu['addArguments'] == ['groupId', 'itemId', 'ignoredOrder', 'title', 'iconRes']
    print('PASS production five playback entries + two exact menu callbacks, message getter, argument/result types and version scope')
    if args.apk is None:
        return
    with args.apk.open('rb') as stream:
        digest = hashlib.sha256()
        while block := stream.read(1024 * 1024):
            digest.update(block)
    assert digest.hexdigest() == manifest['sample']['sha256'], 'Different APK sample'
    assert args.apk.stat().st_size == manifest['sample']['bytes']
    with zipfile.ZipFile(args.apk) as archive:
        dexes = {}
        for name, digest in manifest['dex_sha256'].items():
            data = archive.read(name)
            assert hashlib.sha256(data).hexdigest() == digest, name
            dexes[name] = Dex(data)
        for entry in manifest['entries']:
            flags, code = dexes[entry['dex']].defined[entry['descriptor']]
            assert flags & 8 and flags & 1 and not flags & 0x500 and code > 0, entry['descriptor']
        for descriptor in [menu['create'], menu['select']]:
            flags, code = dexes[menu['dex']].defined[descriptor]
            assert flags & 1 and not flags & 0x508 and code > 0, descriptor
        for descriptor in [menu['add'], menu['findItem']]:
            flags, code = dexes[menu['addDex']].defined[descriptor]
            assert flags & 1 and not flags & 0x508 and code > 0, descriptor
        flags, code = dexes['classes11.dex'].defined[menu['messageGetter']]
        assert flags & 1 and not flags & 0x508 and code > 0
        flags, code = dexes['classes11.dex'].defined[manifest['activityGetter']]
        assert not flags & 8 and code > 0
        for descriptor in ('Lim/c8;->getType()I', 'Lim/c8;->getMsgId()J'):
            flags, code = dexes['classes11.dex'].defined[descriptor]
            assert flags & 1 and not flags & 8 and code > 0
    print('PASS exact official APK, 3 DEX hashes, 5 static playback + 2 instance menu hooks, menu/message/Activity accessor ABI')
    print('BOUNDARY: DEX identity/signature validation, not phone UI execution')


if __name__ == '__main__':
    main()
