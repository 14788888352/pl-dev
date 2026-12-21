// Adapted from Ujhhgtg/WeKit commit e09e52aabbfbf8370c1b149371821c76258c6c5d.
// Licensed under GPL-3.0; see docs/third_party/monet-engine-module-generator-GPL-3.0.txt.
package t.mma.ui.miuix

import android.content.Context
import android.content.SharedPreferences
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import t.mma.hooks.items.globalbackground.BackgroundPolicy
import t.mma.hooks.items.globalbackground.GlobalBackgroundPicker
import t.mma.hooks.items.globalbackground.GlobalBackgroundSettings as Settings
import t.mma.hooks.items.globalbackground.GlobalBackgroundStore
import t.mma.hooks.items.globalbackground.activityOf
import t.mma.ui.FeatureSettingsProvider
import top.yukonga.miuix.kmp.theme.MiuixTheme

private data class BackgroundConfig(
    val enabled: Boolean, val dimming: Boolean, val percent: Int, val transparent: Boolean,
    val configured: Boolean, val revision: Int
)

@Composable
private fun backgroundConfig(prefs: SharedPreferences): BackgroundConfig {
    fun read() = BackgroundConfig(
        prefs.getBoolean(Settings.KEY_ENABLE, false), prefs.getBoolean(Settings.KEY_DIMMING, false),
        Settings.opacity(prefs), prefs.getBoolean(Settings.KEY_STATUS, false),
        Settings.configured(prefs), Settings.revision(prefs)
    )
    var config by remember(prefs) { mutableStateOf(read()) }
    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> config = read() }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        config = read()
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return config
}

@Composable
internal fun GlobalBackgroundMiuixPage(context: Context, provider: FeatureSettingsProvider, onBack: () -> Unit) {
    val prefs = remember(context) { Settings.preferences(context) }
    val config = backgroundConfig(prefs)
    val hasImage = remember(context, config.configured, config.revision) { GlobalBackgroundStore.hasImage(context) }
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    fun changeImage(clear: Boolean) {
        if (busy) return
        busy = true
        scope.launch {
            val app = context.applicationContext
            try {
                val uri = if (clear) null else {
                    GlobalBackgroundPicker.pick(checkNotNull(activityOf(context))) ?: return@launch
                }
                runInterruptible(Dispatchers.IO) {
                    if (uri == null) GlobalBackgroundStore.clear(app, config.revision) { ensureActive() }
                    else GlobalBackgroundStore.replace(app, uri, config.revision) { ensureActive() }
                }
                val message = if (clear) "已清除背景图片" else "背景图片已设置"
                Toast.makeText(app, message, Toast.LENGTH_SHORT).show()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Throwable) {
                ensureActive()
                val message = if (clear) "清除背景图片失败" else "背景图片导入失败，请选择 32 MB 以内的有效图片"
                Toast.makeText(app, message, Toast.LENGTH_SHORT).show()
            } finally {
                busy = false
            }
        }
    }
    Reference1970Page(provider.title(), onBack) {
        Reference1970Card {
            Reference1970Switch("启用全局背景", provider.subtitle(), config.enabled) {
                prefs.edit().putBoolean(Settings.KEY_ENABLE, it).apply()
            }
        }
        Reference1970Card {
            Reference1970Action("选择图片", when {
                busy -> "正在处理图片…"
                hasImage -> "已设置背景图片"
                else -> "未设置背景图片"
            }, trailing = {
                ClearImageButton(enabled = config.configured && !busy) { changeImage(clear = true) }
            }) { changeImage(clear = false) }
            Reference1970Slider("透明度", config.percent, BackgroundPolicy.opacityRange, "%", icon = { OpacityIcon() }) {
                prefs.edit().putInt(Settings.KEY_OPACITY, it.coerceIn(BackgroundPolicy.opacityRange)).apply()
            }
            Reference1970Switch("状态栏背景透明", "设置状态栏背景为透明", config.transparent) {
                prefs.edit().putBoolean(Settings.KEY_STATUS, it).apply()
            }
        }
    }
}

@Composable
internal fun DisableChatBackgroundDimmingMiuixPage(context: Context, provider: FeatureSettingsProvider, onBack: () -> Unit) {
    val prefs = remember(context) { Settings.preferences(context) }
    val config = backgroundConfig(prefs)
    Reference1970Page(provider.title(), onBack) {
        Reference1970Card {
            Reference1970Switch(provider.title(), provider.subtitle(), config.dimming) {
                prefs.edit().putBoolean(Settings.KEY_DIMMING, it).apply()
            }
        }
    }
}

@Composable
private fun ClearImageButton(enabled: Boolean, onClick: () -> Unit) {
    val ink = MiuixTheme.colorScheme.onSurface.copy(alpha = if (enabled) .9f else .3f)
    IconButton(enabled = enabled, onClick = onClick, modifier = Modifier.semantics { contentDescription = "清除图片" }) {
        Canvas(Modifier.size(24.dp)) {
            val step = size.width / 24f
            fun line(x: Int, y: Int, endX: Int, endY: Int) = drawLine(ink, Offset(x * step, y * step),
                Offset(endX * step, endY * step), 1.8f * step, StrokeCap.Round)
            line(5, 6, 19, 6)
            line(10, 4, 14, 4)
            line(7, 6, 7, 20)
            line(17, 6, 17, 20)
            line(7, 20, 17, 20)
            line(10, 10, 10, 16)
            line(14, 10, 14, 16)
        }
    }
}

@Composable
private fun OpacityIcon() {
    val ink = MiuixTheme.colorScheme.onSurface
    Canvas(Modifier.size(22.dp)) {
        val s = size.width / 24f
        val outline = Path().apply {
            moveTo(12 * s, 2 * s)
            cubicTo(10 * s, 5 * s, 5 * s, 9 * s, 5 * s, 14 * s)
            cubicTo(5 * s, 23.4f * s, 19 * s, 23.4f * s, 19 * s, 14 * s)
            cubicTo(19 * s, 9 * s, 14 * s, 5 * s, 12 * s, 2 * s)
            close()
        }
        drawPath(outline, ink, style = Stroke(1.8f * s))
        drawArc(ink, 0f, 180f, true, Offset(5 * s, 7 * s), Size(14 * s, 14 * s))
    }
}
