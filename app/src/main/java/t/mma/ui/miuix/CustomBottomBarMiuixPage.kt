package t.mma.ui.miuix

import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import t.mma.hooks.items.custombottombar.CustomBottomBarFeature
import t.mma.hooks.items.custombottombar.CustomBottomBarSettings
import t.mma.hooks.items.custombottombar.FloatingBottomBarSettings
import t.mma.hooks.items.custombottombar.NavBarConfig
import t.mma.hooks.items.custombottombar.NavBarPrefs
import t.mma.hooks.items.custombottombar.NavBarStyle
import t.mma.ui.FeatureSettingsProvider

@Composable
internal fun CustomBottomBarMiuixPage(
    context: Context,
    provider: FeatureSettingsProvider,
    onBack: () -> Unit,
) {
    val custom = remember { t.mma.preferences.HchatStorage.preferences(context, CustomBottomBarSettings.PREFS_NAME) }
    val floating = remember { t.mma.preferences.HchatStorage.preferences(context, FloatingBottomBarSettings.PREFS_NAME) }
    var config by remember { mutableStateOf(NavBarPrefs.load(custom, floating)) }
    var enabled by remember { mutableStateOf(NavBarPrefs.enabled(custom, floating)) }
    val activity = context as? Activity

    DisposableEffect(custom, floating) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            config = NavBarPrefs.load(custom, floating)
            enabled = NavBarPrefs.enabled(custom, floating)
        }
        custom.registerOnSharedPreferenceChangeListener(listener)
        floating.registerOnSharedPreferenceChangeListener(listener)
        onDispose {
            custom.unregisterOnSharedPreferenceChangeListener(listener)
            floating.unregisterOnSharedPreferenceChangeListener(listener)
        }
    }

    fun save(next: NavBarConfig) {
        config = next.normalized()
        NavBarPrefs.save(custom, config)
    }

    Reference1970Page(title = "美化底部导航栏", onBack = onBack) {
        Reference1970Section("微信首页导航")
        Reference1970Card {
            Reference1970Switch(
                "启用底栏美化",
                "使用统一配置接管原生、贴底或悬浮导航栏",
                enabled,
            ) { value ->
                // Persist the style before changing the legacy keys that determine its default.
                NavBarPrefs.save(custom, config)
                custom.edit().putBoolean(CustomBottomBarSettings.KEY_ENABLE, value).apply()
                floating.edit().putBoolean(FloatingBottomBarSettings.KEY_ENABLE, false).apply()
                enabled = value
            }
            Reference1970Action(
                "打开实时编辑器",
                "在微信首页预览样式、图标、页面顺序、角标和动画",
                onClick = {
                    if (activity != null) CustomBottomBarFeature.openEditor(activity)
                },
            )
        }

        Reference1970Section("底栏样式")
        Reference1970Card {
            NavBarStyle.entries.forEach { style ->
                Reference1970Choice(
                    style.label,
                    when (style) {
                        NavBarStyle.NATIVE -> "保留原生微信标签栏，按设置调整文字与图标"
                        NavBarStyle.DOCKED -> "在微信底栏容器中显示贴底导航"
                        NavBarStyle.FLOATING -> "将导航显示为悬浮胶囊"
                        NavBarStyle.LIQUID_GLASS -> "悬浮玻璃效果并模糊背后页面"
                        NavBarStyle.HIDDEN -> "隐藏底栏和全部标签"
                    },
                    selected = config.style == style,
                ) { save(config.copy(style = style)) }
            }
        }

        if (config.style.isFloating) {
            Reference1970Section("悬浮效果")
            Reference1970Card {
                Reference1970Switch(
                    "下滑时隐藏",
                    "在首页列表向下滑动时收起，向上滑动恢复",
                    config.autoHide,
                ) { save(config.copy(autoHide = it)) }
                if (config.style == NavBarStyle.LIQUID_GLASS) {
                    Reference1970Slider(
                        "背景模糊半径", config.blurRadius,
                        NavBarPrefs.MIN_BLUR_RADIUS..NavBarPrefs.MAX_BLUR_RADIUS, "px",
                    ) { save(config.copy(blurRadius = it)) }
                    Reference1970Switch(
                        "动态重力高光", "随设备姿态更新玻璃反光方向", config.gravityHighlight,
                    ) { save(config.copy(gravityHighlight = it)) }
                }
                Reference1970Slider(
                    "底栏缩放", config.scalePercent,
                    NavBarPrefs.MIN_BAR_SCALE..NavBarPrefs.MAX_BAR_SCALE, "%",
                ) { save(config.copy(scalePercent = it)) }
            }
        }

        Reference1970Section("标签与切换")
        Reference1970Card {
            Reference1970Switch(
                "页面切换动画", "点击标签时沿用微信左右翻页动画", config.animatePageChange,
            ) { save(config.copy(animatePageChange = it)) }
            Reference1970Action(
                "图标、文字与页面管理",
                "在微信首页编辑四个标签的显示方式、顺序和未读角标",
                onClick = {
                    if (activity != null) CustomBottomBarFeature.openEditor(activity)
                },
            )
        }
    }
}
