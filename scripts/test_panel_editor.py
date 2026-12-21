"""Exercise the production editor transitions on JVM and compile the full Compose panel."""
import os
from pathlib import Path
import subprocess
import tempfile

import check_panel_sdk
from test_panel_layout import BASE, COMMON, JVM, LIBS, JSON, java_executable


TEST = '''package t.mma.hooks.items.homesidepanel.panel

private fun routes() {
    val home = PanelEditor(PanelLayout.defaults())
    check(home.back() == null)
    check(home.copy(page=PanelPage.SETTINGS).back() == home)
    check(home.edit().back() == home)
    val image = PanelCard(PanelCardType.IMAGE)
    val add = home.edit().copy(page=PanelPage.ADD_CARD)
    check(add.back() == home.edit())
    val detail = add.add(image)
    check(detail.current == image && detail.page == PanelPage.DETAIL && detail.add(image) == detail)
    check(detail.cards.size == home.cards.size + 1 && detail.saved == home.saved)
    val edit = detail.back()!!
    check(edit.current == null && edit.page == PanelPage.EDIT)
    check(edit.back()!!.page == PanelPage.DISCARD && edit.back()!!.back() == edit)
    val saving = edit.copy(saving=true)
    check(saving.back() == saving && saving.change { remove(image.id) } == saving)
    check(saving.finishSave(false) == edit && saving.finishSave(true) == PanelEditor(edit.cards))
    check(edit.change { remove(image.id) }.back() == home)
    println("PASS HOME/settings/edit/detail/discard/back hierarchy, duplicate click, failure retention, commit isolation")
}

private fun sorting() {
    val a = PanelCard(PanelCardType.HORIZONTAL_ACTIONS, actions=PanelActionKind.entries.map { PanelAction(it) })
    val b = PanelCard(PanelCardType.VERTICAL_ACTIONS)
    val c = PanelCard(PanelCardType.DATE_TIME)
    val initial = PanelDraft(listOf(a,b,c))
    check(initial.moveCard(-1,0) == initial && initial.moveAction(a.id,0,a.actions.size) == initial)
    check(initial.place(PanelMove.Card(c),a.id,null).cards == listOf(c,a,b))
    check(initial.place(PanelMove.NewCard(c),b.id,null) == initial)
    val d = PanelCard(PanelCardType.WEATHER)
    check(initial.place(PanelMove.NewCard(d),b.id,null).cards == listOf(a,d,b,c))
    check(initial.place(PanelMove.NewCard(d),null,null).cards == listOf(a,b,c,d))
    for (from in a.actions.indices) for (to in a.actions.indices) {
        val item = a.actions[from]
        val result = initial.place(PanelMove.Action(a.id,item), a.actions[to].id,a.id)
        val expected = a.actions.toMutableList().apply { add(to,removeAt(from)) }
        check(result.cards.first().actions == expected)
    }
    val action = a.actions.first()
    val move = PanelMove.Action(a.id,action)
    val moved = initial.place(move,null,b.id)
    check(moved.cards[0].actions == a.actions.drop(1) && moved.cards[1].actions == listOf(action))
    check(moved.place(move,null,b.id) == moved && initial.place(move,null,c.id) == initial)
    val inserted = moved.place(PanelMove.NewAction(action.kind),action.id,b.id)
    check(inserted.cards[1].actions.size == 2 && inserted.cards[1].actions.last() == action)
    check(inserted.cards[1].actions.first().id != action.id)
    val editor = PanelEditor(initial.cards).edit().actions(a.id)
    check(editor.back()?.page == PanelPage.DETAIL)
    val added = editor.addAction(PanelActionKind.WALLET)
    check(added.page == PanelPage.DETAIL && added.current!!.actions.size == a.actions.size+1)
    check(added.addAction(PanelActionKind.WALLET) == added)
    check(PanelLayout.decode(PanelLayout.encode(inserted.cards)) == inserted.cards)
    println("PASS all 121 action moves, cross-card and empty targets, stable IDs, drop and persisted order")
}

private fun assets() {
    val image = PanelCard(PanelCardType.IMAGE,imageAssetId="old")
    val second = PanelCard(PanelCardType.IMAGE,imageAssetId="old")
    val origin = PanelDraft(listOf(image,second))
    val changed = origin.update(image.copy(scaleMode=PanelScale.FIT,heightDp=328))
    val incoming = image.copy(imageAssetId="one",imageWidthPx=40,imageHeightPx=30)
    val imported = changed.attachImage(incoming)!!
    check(imported.cards.first() == incoming.copy(scaleMode=PanelScale.FIT,heightDp=328))
    check(imported.imports == setOf("one") && imported.obsolete.isEmpty())
    val replaced = imported.attachImage(incoming.copy(imageAssetId="two"))!!
    check(replaced.imports == setOf("one","two") && replaced.obsolete == setOf("one"))
    check(replaced.remove(second.id).obsolete == setOf("one","old"))
    check(replaced.remove(image.id).attachImage(incoming) == null)
    check(replaced.remove(image.id).obsolete == replaced.imports)
    check(origin.attachImage(image.copy(imageAssetId=null)) == null && !origin.changed)
    val picker = PanelPicker()
    check(picker.begin(0x6a00,image.id) && !picker.begin(0x6a01,second.id))
    check(picker.take(7) == null && picker.take(0x6a00) == image.id && picker.take(0x6a00) == null)
    check(picker.begin(0x6a01,second.id)); picker.clear(); check(picker.take(0x6a01) == null)
    println("PASS picker ownership, late/deleted result, preserve concurrent edits, shared images and orphan retirement")
}
fun main() { routes(); sorting(); assets() }
'''


def main():
    java = java_executable()
    std = next(LIBS.glob('kotlin-stdlib-[0-9]*.jar'))
    assert JSON and JSON.is_file(), 'Set JSON_JAR to org.json'
    cp = os.pathsep.join(map(str, (std, JSON)))
    with tempfile.TemporaryDirectory(prefix='panel-editor-', dir=os.environ.get('HCHAT_TEST_TMP')) as tmp:
        work = Path(tmp)
        for name, source in {**COMMON, 'Context.kt': JVM['Context.kt'], 'Uri.kt': JVM['Uri.kt'], 'EditorTest.kt': TEST}.items():
            (work / name).write_text(source, encoding='utf-8')
        src = [BASE/'PanelLayout.kt', BASE/'PanelEditor.kt', BASE/'data/HomeSidePanelDataModels.kt', *work.glob('*.kt')]
        out = work / 'jvm.jar'
        subprocess.run([java, '-Dfile.encoding=UTF-8', '-Xmx384m', '-cp', str(LIBS/'*'),
                        'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect',
                        '-classpath', cp, '-jvm-target', '17', '-d', str(out), *map(str,src)], check=True, timeout=120)
        subprocess.run([java, '-cp', str(out)+os.pathsep+cp, 't.mma.hooks.items.homesidepanel.panel.EditorTestKt'],
                       check=True, timeout=30)
    check_panel_sdk.main()


if __name__ == '__main__':
    main()
