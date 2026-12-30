package t.mma.hooks.items.homesidepanel

import android.app.Activity

object WekitPanelRoutesTest {
    private const val common = "com.tencent.mm.plugin.setting.ui.setting_new.CommonSettingsUI"
    private const val legacy = "com.tencent.mm.plugin.setting.ui.setting.SettingsPersonalInfoUI"
    private var cases = 0
    private inline fun case(name: String, body: () -> Unit) {
        body(); cases++; println("PASS routes $name")
    }
    private fun host(vararg pages: String) = Activity().also { it.available.addAll(pages) }
    private fun profile(a: Activity) = HomeSidePanelPageLauncher.openPersonalProfile(a)
    private fun target(a: Activity, expected: String) {
        check(a.started.size == 1 && a.started.single().target == expected)
    }
    @JvmStatic fun main(args: Array<String>) {
        case("exact 8080/3220 opens CommonSettings once with personal-info extra") {
            val a=host(common,legacy); check(profile(a)); target(a,common)
            check(a.attempts.size==1)
            check(a.started.single().extras == mapOf("key_config_item" to "SettingGroup_Main_PersonalInfo"))
        }
        case("missing CommonSettings falls back to legacy") {
            val a=host(legacy); check(profile(a)); target(a,legacy); check(a.attempts.size==1)
        }
        case("CommonSettings launch failure falls back exactly once") {
            val a=host(common,legacy); a.failing.add(common)
            check(profile(a)); target(a,legacy); check(a.attempts.map{it.target}==listOf(common,legacy))
            check(a.started.single().extras.isEmpty())
        }
        case("both launches fail returns false") {
            val a=host(common,legacy); a.failing.addAll(listOf(common,legacy))
            check(!profile(a)); check(a.started.isEmpty() && a.attempts.size==2)
        }
        case("both classes missing returns false without start") {
            val a=host(); check(!profile(a)); check(a.attempts.isEmpty())
        }
        for((name,code) in listOf("8.0.78" to 3220,"8.0.80" to 3219,"8.0.81" to 3220)) {
            case("version isolation $name/$code uses only legacy") {
                val a=host(common,legacy); a.pm.info.versionName=name; a.pm.info.versionCode=code
                check(profile(a)); target(a,legacy); check(a.attempts.size==1)
            }
        }
        case("package read failure retains legacy") {
            val a=host(common,legacy); a.pm.fail=true; check(profile(a)); target(a,legacy)
        }
        for(sdk in listOf(27,28)) {
            case("SDK $sdk version-code ABI selects exact profile") {
                android.os.Build.VERSION.SDK_INT=sdk
                val a=host(common,legacy); check(profile(a)); target(a,common)
                android.os.Build.VERSION.SDK_INT=37
            }
        }
        case("wrong version never uses available CommonSettings when legacy missing") {
            val a=host(common); a.pm.info.versionCode=1; check(!profile(a)); check(a.attempts.isEmpty())
        }
        case("status first existing page receives KEY_IS_ENTER and starts once") {
            val first="com.tencent.mm.plugin.textstatus.ui.TextStatusDoWhatActivityV2"
            val a=host(first,"com.tencent.mm.plugin.textstatus.ui.TextStatusDoWhatActivity")
            check(HomeSidePanelPageLauncher.openStatus(a)); target(a,first)
            check(a.attempts.size==1 && a.started.single().extras==mapOf("KEY_IS_ENTER" to true))
        }
        case("status fallback has no enter flag") {
            val second="com.tencent.mm.plugin.textstatus.ui.TextStatusDoWhatActivity"
            val a=host(second); check(HomeSidePanelPageLauncher.openStatus(a)); target(a,second)
            check(a.started.single().extras.isEmpty())
        }
        case("scan shortcut retains official route") {
            val page="com.tencent.mm.plugin.scanner.ui.BaseScanUI"; val a=host(page)
            check(HomeSidePanelPageLauncher.openShortcut(a,HomeSidePanelSettings.Shortcut.SCAN)); target(a,page)
        }
        case("QR shortcut preserves fallback ordering") {
            val first="com.tencent.mm.plugin.setting.ui.setting.SelfQRCodeUI"
            val second="com.tencent.mm.plugin.setting.ui.setting.ColorfulSelfQRCodeUI"
            val a=host(first,second); a.failing.add(first)
            check(HomeSidePanelPageLauncher.openShortcut(a,HomeSidePanelSettings.Shortcut.QR_CODE))
            target(a,second); check(a.attempts.map{it.target}==listOf(first,second))
        }
        case("URL route retains action and URI") {
            val a=host(); check(HomeSidePanelPageLauncher.openUrl(a,"https://example.invalid/panel"))
            check(a.started.single().action=="android.intent.action.VIEW")
            check(a.started.single().uri.value=="https://example.invalid/panel")
        }
        println("PASS $cases executable production PageLauncher route cases")
    }
}
