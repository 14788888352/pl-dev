"""Exercise 3220 ordinary-add insertion using the real aggregation API and hook harness.

The inherited suite separately covers every existing (default) insertion and click route.
No production sources are copied or rewritten; no Gradle, APK or target code execution.
"""
from pathlib import Path
import importlib.util

path = Path(__file__).with_name("test_quote_ai_menu.py")
spec = importlib.util.spec_from_file_location("message_menu_api_fixture", path)
suite = importlib.util.module_from_spec(spec)
spec.loader.exec_module(suite)
suite.ANDROID["View.kt"] += '''
class StandardMenu:Menu() {
 var forbiddenOverloads=0
 fun m(id:Int,title:CharSequence,icon:android.graphics.drawable.Drawable):MenuItem {
  forbiddenOverloads++;error("3220 must use ordinary add + setIcon")
 }
 fun c(group:Int,id:Int,order:Int,title:CharSequence,res:Int):MenuItem {
  if(id!=0x48434D47)return add(group,id,order,title).also{it.setIcon(res)}
  forbiddenOverloads++;error("3220 must never seed a resource icon")
 }
}
'''
suite.CASES = suite.CASES.replace("fun main() {", '''
private fun checkStandardIconInsertion() {
 val groupId=SingleMessageMenuAggregateApi.GROUP_ITEM_ID
 var icon:android.graphics.drawable.Drawable?=android.graphics.drawable.Drawable()
 val errors=mutableListOf<Throwable>()
 val before=HookRegistry.hooks.size
 val lease=checkNotNull(SingleMessageMenuAggregateApi.install(context,{emptySet()},{false},
  {_,_,_->AutoCloseable{}},createGroupIcon={icon},standardIconAdd=true,
  logger={_,error->if(error!=null)errors+=error}))
 val menu=StandardMenu();val row=Bubble(menu=menu).open()
 val group=checkNotNull(menu.findItem(groupId)) { "entries=${menu.entries.map{it.title}} errors=$errors forbidden=${menu.forbiddenOverloads}" }
 check(group.icon===icon&&group.iconRes==0&&group.groupId==7)
 check(menu.forbiddenOverloads==0&&menu.size()==2&&menu.findItem(ID)==null)
 check(SingleMessageMenuAggregateApi.customIconFor(group)===icon)
 // A failed bitmap allocation must restore the actual existing actions, not
 // turn them into a new Hchat entry with another blank icon.
 icon=null
 val failedMenu=StandardMenu();val failed=Bubble(menu=failedMenu).open()
 check(failedMenu.findItem(groupId)==null&&failedMenu.findItem(ID)===failed.item)
 check(failedMenu.forbiddenOverloads==0&&failedMenu.size()==2&&errors.size==1)
 check(row.menu.findItem(ID)!=null) // previous menu's original actions restored
 lease.close();check(HookRegistry.hooks.size==before)
 println("PASS production 3220 API: standard add + Drawable only; legacy overload bypass; original group; null bitmap rolls back flat")
}
fun main() {''').replace("    checkAggregation()", "    checkStandardIconInsertion()\n    checkAggregation()")

if __name__ == "__main__":
    suite.main()
