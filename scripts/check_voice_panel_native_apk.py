"""Verify voice hook manifests against production; optional paths check sample DEX.

No Gradle, APK generation, emulator or third-party Python package is used.
python scripts/check_voice_panel_native_apk.py --apk /path/to/wechat8078.apk
python scripts/check_voice_panel_native_apk.py --apk-8080 /path/to/wechat8080.apk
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
        count, offset = self.words(80, 2)
        self.fields = []
        for i in range(count):
            owner, field_type, name = struct.unpack_from('<HHI', data, offset + i * 8)
            self.fields.append(self.types[owner] + '->' + self.strings[name] + ':' + self.types[field_type])
        count, offset = self.words(88, 2)
        self.methods = []
        for i in range(count):
            owner, proto, name = struct.unpack_from('<HHI', data, offset + i * 8)
            self.methods.append(self.types[owner] + '->' + self.strings[name] + self.protos[proto])
        count, offset = self.words(96, 2)
        self.classes = {}
        for i in range(count):
            class_index, access, superclass_index, interfaces_offset = self.words(offset + i * 32, 4)
            interfaces = []
            if interfaces_offset:
                size = self.words(interfaces_offset, 1)[0]
                interfaces = [self.types[struct.unpack_from('<H', data, interfaces_offset + 4 + j * 2)[0]]
                              for j in range(size)]
            superclass = None if superclass_index == 0xffffffff else self.types[superclass_index]
            self.classes[self.types[class_index]] = {'access': access, 'super': superclass, 'interfaces': interfaces}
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
        owner_pattern = r'cls\(viewItems \+ "' + owner + r'"\)' if owner != 'nq' else 'voice'
        result_pattern = r'java\.lang\.Boolean\.TYPE' if result is True else r'Void\.TYPE'
        assert re.search(r'entry\(' + owner_pattern + r', "' + name + r'", ' + result_pattern + ', ' + str(chat) + ', ' + str(message) + ',', source)
    assert 'WX_8078("8.0.78", 3180L)' in source and 'WX_8080("8.0.80", 3220L)' in source
    assert 'VoicePanelHostProfile.from(info.versionName.orEmpty(), versionCode)' in source
    assert 'if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()' in source
    assert 'KavaReflector.findDeclaredMethod(chat, "g")' in source
    assert 'param.result = if (entry.method.returnType == java.lang.Boolean.TYPE) true else null' in source
    assert '"getMsgId", "field_msgId", "msgId"' in source and '"getType", "field_type", "type"' in source
    assert '"performClick"' not in source and 'VoicePanelClickTarget' not in source


def verify_8080_sources(manifest, source, menu_source):
    assert len(manifest['entries']) == 4
    expected = [('gq', 'g0', 1, 2, True), ('nq', 'g0', 1, 2, True),
                ('sq', 'e', 1, 2, None), ('sq', 's', 1, 2, None)]
    for entry, (owner, name, chat, message, result) in zip(manifest['entries'], expected):
        assert entry['descriptor'].startswith(f'Lcom/tencent/mm/ui/chatting/viewitems/{owner};->{name}(')
        assert (entry['chatIndex'], entry['messageIndex'], entry['consumedResult']) == (chat, message, result)
        assert entry['descriptor'].endswith('Z' if result is True else 'V')
        assert f'entry({owner}, "{name}"' in source
    assert 'val gq = cls(viewItems + "gq")' in source
    assert 'val nq = cls(viewItems + "nq")' in source
    assert 'val sq = cls(viewItems + "sq")' in source
    assert '"com.tencent.mm.storage.f9"' in source and 'else "ws"' in source and 'else "wk5.d"' in source
    assert '"com.tencent.mm.storage.f9"' in menu_source and 'else "ws"' in menu_source
    assert 'else "wk5.d"' in menu_source and 'else "ak5.h4"' in menu_source
    assert 'ContextMenu::class.java.isAssignableFrom(menu)' in menu_source
    assert '"ak5.o4"' in menu_source and '"ak5.u4"' in menu_source
    for method in ('"findItem"', '"removeItem"', '"size"', '"getItem"'):
        assert method in menu_source
    assert 'findDeclaredMethod(chat, "g")' in menu_source
    assert manifest['message']['typeGetter'] == 'Lcom/tencent/mm/storage/f9;->getType()I'
    assert manifest['message']['messageIdField'] == 'Llm/d8;->field_msgId:J'
    assert manifest['message']['messageTypeField'] == 'Llm/d8;->field_type:I'
    assert manifest['message']['getMsgIdDefined'] is True
    assert manifest['message']['getMsgIdOwner'] == 'Llm/d8;->getMsgId()J'


def verify_8080_apk(path, manifest):
    with path.open('rb') as stream:
        digest = hashlib.sha256()
        while block := stream.read(1024 * 1024):
            digest.update(block)
    assert digest.hexdigest() == manifest['sample']['sha256'], 'Different 8.0.80 APK sample'
    assert path.stat().st_size == manifest['sample']['bytes']
    with zipfile.ZipFile(path) as archive:
        dexes = {}
        for name, expected in manifest['dex_sha256'].items():
            data = archive.read(name)
            assert hashlib.sha256(data).hexdigest() == expected, name
            dexes[name] = Dex(data)
        for entry in manifest['entries']:
            flags, code = dexes[entry['dex']].defined[entry['descriptor']]
            assert flags & 1 and flags & 8 and not flags & 0x500 and code > 0, entry['descriptor']
        message = manifest['message']
        msg_dex = dexes[message['dex']]
        assert msg_dex.classes[message['class']]['super'] == message['superclasses'][0]
        assert msg_dex.classes[message['superclasses'][0]]['super'] == message['superclasses'][1]
        for descriptor in (message['typeGetter'], message['getMsgIdOwner'], manifest['activityGetter']):
            flags, code = msg_dex.defined[descriptor]
            assert flags & 1 and not flags & 0x508 and code > 0, descriptor
        assert message['messageIdField'] in msg_dex.fields and message['messageTypeField'] in msg_dex.fields
        assert message['getMsgIdOwner'].split('->', 1)[0] == message['superclasses'][-1]
        menu = manifest['menu']
        menu_dex = dexes[menu['menuDex']]
        assert 'Landroid/view/ContextMenu;' in menu_dex.classes[menu['implementation']]['interfaces']
        for descriptor in menu['methods']:
            flags, code = menu_dex.defined[descriptor]
            assert flags & 1 and not flags & 0x508 and code > 0, descriptor
        owner_dex = dexes[menu['createDex']]
        for descriptor in (menu['create'], menu['select']):
            flags, code = owner_dex.defined[descriptor]
            assert flags & 1 and not flags & 0x508 and code > 0, descriptor
        assert 'Lak5/o4;' in owner_dex.classes['Lcom/tencent/mm/ui/chatting/viewitems/o0;']['interfaces']
        assert 'Lak5/u4;' in owner_dex.classes['Lcom/tencent/mm/ui/chatting/viewitems/r0;']['interfaces']
        for field_name, interface_key in ((menu['createInterface'], 'createInterfaceDex'),
                                          (menu['selectInterface'], 'selectInterfaceDex')):
            interface_dex = dexes[menu[interface_key]]
            owner = field_name.split('->', 1)[0]
            assert interface_dex.classes[owner]['access'] & 0x200
            flags, code = interface_dex.defined[field_name]
            assert flags & 1 and flags & 0x400 and code == 0, field_name


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--apk', type=Path)
    parser.add_argument('--apk-8080', type=Path)
    args = parser.parse_args()
    manifest = json.loads(MANIFEST.read_text(encoding='utf-8'))
    source = SOURCE.read_text(encoding='utf-8')
    verify_sources(manifest, source)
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
    manifest_8080 = json.loads((ROOT / 'docs/VOICE_PANEL_NATIVE_8080_EVIDENCE.json').read_text(encoding='utf-8'))
    verify_8080_sources(manifest_8080, source, menu_source)
    print('PASS production 8.0.78/8.0.80 playback profiles, exact menu callbacks and message accessors')
    if args.apk_8080 is not None:
        verify_8080_apk(args.apk_8080, manifest_8080)
        print('PASS exact official 8.0.80 APK, four DEX hashes, playback/message/menu/interface ABI')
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
