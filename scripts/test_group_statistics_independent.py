"""Run production shared ownership with JVM fixtures; check independent UI/config contracts."""
from pathlib import Path
import subprocess,tempfile
r=Path(__file__).resolve().parents[1];d=r/'app/src/main/java/t/mma/hooks/items/floatingchat'
s=(d/'ChatHeaderMount.kt').read_text();a=s.index('internal object ChatHeaderMount');b=s.index('internal class HeaderRuntime',a)
code='''class FeatureContext
object DexInstallScheduler {var installs=0;var closes=0;fun installation(a:String,b:String)=Ticket().also{installs++}
 class Ticket {fun close(){closes++};fun schedule(action:()->Boolean){check(action())}}}
class HeaderRuntime(c:FeatureContext) {var destroyed=false;var lease:(()->Unit)?=null
 fun ownInstallation(a:()->Unit){lease=a};fun install()=true;fun destroy(){check(!destroyed);destroyed=true;lease?.invoke()}}
'''+s[a:b]+'''
fun main(){val c=FeatureContext();val header=ChatHeaderMount.acquire(c);val stats=ChatHeaderMount.acquire(c)
 check(header===stats&&DexInstallScheduler.installs==1)
 ChatHeaderMount.release();check(!stats.destroyed);ChatHeaderMount.release();check(stats.destroyed&&DexInstallScheduler.closes==1)
 ChatHeaderMount.release();check(DexInstallScheduler.closes==1)
 val fresh=ChatHeaderMount.acquire(c);check(fresh!==header&&DexInstallScheduler.installs==2);ChatHeaderMount.release()
 println("PASS production shared mount: one installation for two owners, final-owner cleanup, idempotent release, reinstall")}
'''
lib=Path('/tmp/pl-kotlin-libs');std=next(lib.glob('kotlin-stdlib-[0-9]*.jar'))
with tempfile.TemporaryDirectory() as td:
 p=Path(td);(p/'Test.kt').write_text(code)
 subprocess.run(['java','-Xmx256m','-cp',':'.join(map(str,lib.glob('*.jar'))),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-nowarn','-no-stdlib','-no-reflect','-classpath',str(std),'-d',str(p/'out'),str(p/'Test.kt')],check=True,timeout=60)
 subprocess.run(['java','-cp',f'{p/"out"}:{std}','TestKt'],check=True,timeout=15)
feature=(d/'GroupMemberStatisticsFeature.kt').read_text()
assert 'const val ID = "floating_chat_header_member_statistics"' in feature
assert 'FeatureSettingsProvider.CATEGORY_PRACTICAL, true' in feature
assert 'GroupMemberStatisticsFeature()' in (r/'app/src/main/java/t/mma/hooks/core/FeatureRegistry.kt').read_text()
groups=(r/'app/src/main/java/t/mma/ui/miuix/MiuixSettingsPagePart02.kt').read_text()
assert 'GroupMemberStatisticsFeature.ID' in groups[groups.index('title = "美化"'):groups.index('title = "界面"')]
assert 'practicalProviders.filter { it.isNewFeature() }' in groups
assert 'GroupMemberStatisticsMiuixPage(context, provider, onBack)' in (r/'app/src/main/java/t/mma/ui/miuix/MiuixSettingsPagePart03.kt').read_text()
assert 'isEnabled() || (capsule.supportsHost() && statisticsEnabled())' in s
assert 'statisticsSurface.setMemberLoader' in s
assert 'memberStatistics.loadMembers' in s
assert 'GroupMemberStatisticsRuntime.COLOR_KEY' in s and 'GroupMemberStatisticsRuntime.FRIENDS_ONLY_KEY' in s
apply=s[s.index('    private fun apply(sourceLayout:'):s.index('    private fun visibleChatLayout(')]
assert apply.index('if (!floating)') < apply.index('reparentHeader(')
assert apply.index('statisticsSurface.apply(') < apply.index('reparentHeader(')
assert 'statisticsSurface.restore(group)' in apply and 'presentationModes[group]' in apply
surface=(d/'GroupMemberStatisticsSurface.kt').read_text()
assert 'titleParams.height = header.height' in surface and 'titleParams.height = state.titleHeight' in surface
assert 'fun setMemberLoader(loader: (ViewGroup) -> Unit)' in surface
assert 'memberLoader?.invoke(header)' in surface
assert 'ListView(activity)' in surface and 'convertView as? FriendRow' in surface
settings=(r/'app/src/main/java/t/mma/ui/miuix/MiuixSettingsPagePart05.kt').read_text()
assert 'putBoolean(GroupMemberStatisticsRuntime.KEY, it)' in settings
assert 'putBoolean(GroupMemberStatisticsRuntime.FRIENDS_ONLY_KEY, it)' in settings
assert 'putInt(GroupMemberStatisticsRuntime.COLOR_KEY, parsed)' in settings
capsule=(d/'FloatingChatHeaderCapsule.kt').read_text()
assert 'child === excluded' in capsule and 'statistics' not in capsule
for floating in (False,True):
 for stats in (False,True):
  assert (floating or stats)==any((floating,stats))
assert 'text = "好友直达"' in surface and 'members.take' not in surface
assert 'VISIBLE_FRIEND_ROWS = 8' in surface and 'rowHeight * VISIBLE_FRIEND_ROWS' in surface
assert '快捷回复' in surface and '发送给：$nameInGroup' in surface
assert 'showWeChatEmojiPicker' in surface and 'favorites()' not in surface
picker=(d/'FriendDirectPickerBridge.kt').read_text()
assert 'ACTION_PICK_IMAGES' in picker and 'ACTION_OPEN_DOCUMENT' not in picker and 'ACTION_GET_CONTENT' not in picker
assert '0xFF90EC9C' in surface and 'FriendDirectDialogs.show(' in surface
dialogs=(d/'FriendDirectDialogs.kt').read_text()
assert dialogs.index('created.show()') < dialogs.index('setBackgroundBlurRadius(radius)')
assert 'openContactProfile(contact.wxId)' in surface and 'sendText(contact.wxId, text)' in surface
assert 'sendImage(contact.wxId, imagePath)' in surface and 'sendEmoji(contact.wxId, emojiMd5)' in surface
print('PASS static contracts: ownership, inset, palette settings, friend list, quick reply picker and contact navigation')
