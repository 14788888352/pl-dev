package t.mma.hooks.items.homesidepanel.panel

import android.app.Activity
import android.app.AlarmManager
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.widget.Toast
import java.util.concurrent.atomic.AtomicBoolean
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.items.quickread.QuickMarkReadRuntime
import t.mma.hooks.items.quickterminate.QuickTerminateRuntime
import t.mma.ui.SettingsUI
import t.mma.utils.HLog

internal object PanelActions {
    private const val WECHAT = "com.tencent.mm"
    private val markingRead = AtomicBoolean()

    fun run(activity: Activity, kind: PanelActionKind, closePanel: () -> Unit) {
        if (!activity.isLiveHost()) return
        closePanel()
        activity.window.decorView.postOnAnimation {
            if (!activity.isLiveHost()) return@postOnAnimation
            try {
                when (kind) {
                    PanelActionKind.ADD_FRIEND -> activity.open("com.tencent.mm.plugin.subapp.ui.pluginapp.AddMoreFriendsUI")
                    PanelActionKind.SCAN -> activity.open("com.tencent.mm.plugin.scanner.ui.BaseScanUI")
                    PanelActionKind.MOMENTS -> activity.open("com.tencent.mm.plugin.sns.ui.improve.ImproveSnsTimelineUI")
                    PanelActionKind.WALLET -> activity.open("com.tencent.mm.plugin.mall.ui.MallIndexUIv2") {
                        putExtra("key_not_goto_launcher_ui_when_back", true)
                    }
                    PanelActionKind.CHANNELS -> activity.open("com.tencent.mm.plugin.finder.ui.FinderHomeAffinityUI")
                    PanelActionKind.WECHAT_SETTINGS -> activity.open("com.tencent.mm.plugin.setting.ui.setting_new.MainSettingsUI")
                    PanelActionKind.FAVORITES -> activity.open("com.tencent.mm.plugin.fav.ui.FavoriteIndexUI")
                    PanelActionKind.WEKIT_SETTINGS -> SettingsUI.show(activity)
                    PanelActionKind.MARK_ALL_READ -> markAllRead(activity.applicationContext)
                    PanelActionKind.RESTART_WECHAT -> confirmExit(activity, restart = true)
                    PanelActionKind.FORCE_STOP_WECHAT -> confirmExit(activity, restart = false)
                }
            } catch (error: Throwable) {
                failure(activity, kind.title, error)
            }
        }
    }

    private fun Activity.isLiveHost() = packageName == WECHAT && !isFinishing && !isDestroyed

    private fun Activity.open(page: String, configure: Intent.() -> Unit = {}) {
        startActivity(Intent().setClassName(WECHAT, page).apply(configure))
    }

    private fun markAllRead(app: Context) {
        if (!markingRead.compareAndSet(false, true)) return
        try {
            val tasks = checkNotNull(WeChatApis.runtime().tasks())
            QuickMarkReadRuntime.requestPreparation()
            tasks.runAsync {
                try {
                    QuickMarkReadRuntime.markAllRead(app, true)
                } catch (error: Throwable) {
                    tasks.runOnMain { failure(app, PanelActionKind.MARK_ALL_READ.title, error) }
                } finally {
                    markingRead.set(false)
                }
            }
        } catch (error: Throwable) {
            markingRead.set(false)
            throw error
        }
    }

    private fun confirmExit(activity: Activity, restart: Boolean) {
        val title = if (restart) "重启微信" else "关闭微信"
        val message = if (restart) {
            "将结束当前微信进程并请求系统重新打开微信。若系统限制后台启动，请手动打开微信。"
        } else {
            "确定结束当前微信进程？未保存的内容可能丢失。"
        }
        AlertDialog.Builder(activity)
            .setTitle(title)
            .setMessage(message)
            .setNegativeButton("取消", null)
            .setPositiveButton(if (restart) "重启" else "关闭") { _, _ ->
                if (!activity.isLiveHost()) return@setPositiveButton
                try {
                    val config = WeChatApis.runtime().config()
                    check(config?.packageName() == WECHAT && config.isMainProcess())
                    if (restart && !scheduleRestart(activity)) return@setPositiveButton
                    QuickTerminateRuntime.terminateCurrentProcess()
                } catch (error: Throwable) {
                    failure(activity, title, error)
                }
            }
            .show()
    }

    // A handler in this process dies with it. Only exit after Android accepts the launch request.
    private fun scheduleRestart(activity: Activity): Boolean {
        val launch = checkNotNull(activity.packageManager.getLaunchIntentForPackage(WECHAT))
        check(launch.component?.packageName == WECHAT)
        val alarms = checkNotNull(activity.getSystemService(AlarmManager::class.java))
        if (Build.VERSION.SDK_INT >= 31 && !alarms.canScheduleExactAlarms()) {
            Toast.makeText(activity, "系统未允许定时重启，微信已保持运行", Toast.LENGTH_SHORT).show()
            return false
        }
        val pending = PendingIntent.getActivity(
            activity, 0x484350, launch,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_CANCEL_CURRENT
        )
        alarms.setExact(AlarmManager.ELAPSED_REALTIME, SystemClock.elapsedRealtime() + 1000L, pending)
        return true
    }

    private fun failure(context: Context, title: String, error: Throwable) {
        HLog.e("[Hchat:HomeSidePanel] $title 失败", error)
        Toast.makeText(context, "$title 失败，请稍后重试", Toast.LENGTH_SHORT).show()
    }
}
