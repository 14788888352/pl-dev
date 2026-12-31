package t.mma.hooks.items.homesidepanel.original

import android.content.SharedPreferences
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewTreeObserver
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupProperties
import t.mma.R
import t.mma.hooks.items.homesidepanel.AvatarEffectOptions
import t.mma.hooks.items.homesidepanel.AvatarHeaderEffect
import t.mma.hooks.items.homesidepanel.HomeAvatarAppearance
import t.mma.hooks.items.homesidepanel.HomeAvatarPreferences
import t.mma.hooks.items.homesidepanel.HomeSidePanelSettings
import kotlin.math.roundToInt

/** The toolbar deliberately omits this provider: its existing native foreground owns its effect. */
internal val LocalHomeAvatarAppearance = staticCompositionLocalOf<HomeAvatarAppearance?> { null }
internal val LocalHomeAvatarEffectsActive = staticCompositionLocalOf { false }
internal val LocalHomeAvatarEffectController = staticCompositionLocalOf<HomeAvatarEffectController?> { null }

/** Session-owned direct stop gate: closing must work even after the recomposer has paused. */
internal class HomeAvatarEffectController {
    private val effects = linkedMapOf<AvatarHeaderEffect, () -> Unit>()
    private var active = true
    private var closed = false

    fun register(effect: AvatarHeaderEffect, restart: () -> Unit) {
        if (closed) { effect.stop(); effect.callback = null; return }
        effects[effect] = restart
        if (active) restart() else { effect.stop(); effect.callback = null }
    }

    fun unregister(effect: AvatarHeaderEffect) {
        effects.remove(effect)
        effect.stop()
        effect.callback = null
    }

    fun restart(effect: AvatarHeaderEffect) {
        if (active && !closed) effects[effect]?.invoke()
    }

    fun setActive(active: Boolean) {
        if (closed) return
        this.active = active
        if (active) effects.values.toList().forEach { it() }
        else effects.keys.forEach { it.stop(); it.callback = null }
    }

    fun stopAll() = setActive(false)

    fun close() {
        if (closed) return
        stopAll()
        closed = true
        effects.clear()
    }
}

/** Fixed image geometry; the optional effect draws outside it without changing hit targets. */
@Composable
internal fun HomeSidePanelAvatarFrame(size: Dp, content: @Composable () -> Unit) {
    val appearance = LocalHomeAvatarAppearance.current
    if (appearance == null) {
        Box(Modifier.requiredSize(size)) { content() }
        return
    }
    val active = LocalHomeAvatarEffectsActive.current
    val controller = LocalHomeAvatarEffectController.current
    val host = LocalView.current
    val sidePx = with(LocalDensity.current) { size.toPx() }
    // Expanded effects own real layout space so the viewport and nickname cannot clip them.
    // The image itself stays the exact requested square, including its original click target.
    val effectInset = if (appearance.enabled && appearance.sizeScale > 1f) {
        (((size.value + 4f) * appearance.sizeScale - size.value) / 2f + 10f).dp
    } else 0.dp
    val insetPx = with(LocalDensity.current) { effectInset.toPx() }
    val frameSide = size + effectInset * 2
    val effect = remember(host) { AvatarHeaderEffect(host) }
    val invalidation = remember { mutableIntStateOf(0) }
    var focused by remember(host) { mutableStateOf(host.hasWindowFocus()) }
    var attached by remember(host) { mutableStateOf(host.isAttachedToWindow) }
    var visible by remember { mutableStateOf(false) }
    val viewport = remember(host) { Rect() }
    val hostLocation = remember(host) { IntArray(2) }
    val callback = remember(effect) {
        object : Drawable.Callback {
            override fun invalidateDrawable(who: Drawable) { invalidation.intValue++ }
            override fun scheduleDrawable(who: Drawable, what: Runnable, whenMillis: Long) = Unit
            override fun unscheduleDrawable(who: Drawable, what: Runnable) = Unit
        }
    }
    DisposableEffect(host) {
        val observer = host.viewTreeObserver
        val focusListener = ViewTreeObserver.OnWindowFocusChangeListener {
            focused = it
            if (!it) { effect.stop(); effect.callback = null }
            else controller?.restart(effect)
        }
        val attachListener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) { attached = true; focused = view.hasWindowFocus() }
            override fun onViewDetachedFromWindow(view: View) {
                attached = false
                effect.stop()
                effect.callback = null
            }
        }
        observer.addOnWindowFocusChangeListener(focusListener)
        host.addOnAttachStateChangeListener(attachListener)
        onDispose {
            if (observer.isAlive) observer.removeOnWindowFocusChangeListener(focusListener)
            else if (host.viewTreeObserver.isAlive) host.viewTreeObserver.removeOnWindowFocusChangeListener(focusListener)
            host.removeOnAttachStateChangeListener(attachListener)
        }
    }
    val runEffect = appearance.enabled && active && focused && attached && visible
    DisposableEffect(effect, controller, appearance, runEffect, sidePx) {
        val restart = {
            if (runEffect && host.isAttachedToWindow && host.isShown && host.hasWindowFocus()) {
                effect.callback = callback
                effect.update(
                    value = appearance.color,
                    speed = appearance.periodMs,
                    strokeWidth = appearance.strokeWidth,
                    electric = appearance.mode == AvatarEffectOptions.MODE_LIGHTNING,
                    mode = appearance.mode,
                    sizeScale = appearance.sizeScale,
                    avatarSidePx = sidePx,
                )
            } else {
                effect.stop()
                effect.callback = null
            }
        }
        if (controller == null) restart() else controller.register(effect, restart)
        onDispose { if (controller == null) { effect.stop(); effect.callback = null } else controller.unregister(effect) }
    }
    Box(Modifier
        .requiredSize(frameSide)
        .onGloballyPositioned { coordinates ->
            val bounds = coordinates.boundsInWindow()
            val hostVisible = host.getLocalVisibleRect(viewport)
            host.getLocationInWindow(hostLocation)
            val nextVisible = coordinates.isAttached && hostVisible && bounds.width > 0f && bounds.height > 0f &&
                bounds.right > viewport.left + hostLocation[0] && bounds.left < viewport.right + hostLocation[0] &&
                bounds.bottom > viewport.top + hostLocation[1] && bounds.top < viewport.bottom + hostLocation[1]
            visible = nextVisible
            if (!nextVisible) { effect.stop(); effect.callback = null }
        }
        .drawWithContent {
            drawContent()
            invalidation.intValue // Draw-phase observation invalidates only this avatar, never the host foreground.
            if (runEffect) {
                val canvas = drawContext.canvas.nativeCanvas
                val save = canvas.save()
                canvas.translate(insetPx, insetPx)
                effect.draw(canvas)
                canvas.restoreToCount(save)
            }
        },
        contentAlignment = Alignment.Center,
    ) { Box(Modifier.requiredSize(size)) { content() } }
}

/** Only the original panel's existing gear page adds these exact-3220 controls. */
@Composable
internal fun HomeSidePanelAvatarSettings() {
    val context = LocalContext.current
    val home = remember(context) { HomeSidePanelSettings.preferences(context) }
    val legacy = remember(context) { HomeAvatarPreferences.legacyPreferences(context) }
    var appearance by remember(home, legacy) { mutableStateOf(HomeAvatarPreferences.read(home, legacy)) }
    DisposableEffect(home, legacy) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (HomeAvatarPreferences.isPreferenceKey(key)) appearance = HomeAvatarPreferences.read(home, legacy)
        }
        home.registerOnSharedPreferenceChangeListener(listener)
        legacy.registerOnSharedPreferenceChangeListener(listener)
        appearance = HomeAvatarPreferences.read(home, legacy)
        onDispose {
            home.unregisterOnSharedPreferenceChangeListener(listener)
            legacy.unregisterOnSharedPreferenceChangeListener(listener)
        }
    }
    var expanded by remember { mutableStateOf(false) }
    val options = listOf(
        HomeAvatarPreferences.MODE_OFF to R.string.home_side_panel_avatar_mode_off,
        AvatarEffectOptions.MODE_FLOW to R.string.home_side_panel_avatar_mode_flow,
        AvatarEffectOptions.MODE_LIGHTNING to R.string.home_side_panel_avatar_mode_lightning,
        AvatarEffectOptions.MODE_BREATHING to R.string.home_side_panel_avatar_mode_breathing,
        AvatarEffectOptions.MODE_TWIN_ORBIT to R.string.home_side_panel_avatar_mode_twin_orbit,
    )
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(stringResource(R.string.home_side_panel_avatar_title), style = MaterialTheme.typography.titleMedium)
            Text(
                stringResource(R.string.home_side_panel_avatar_summary),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Box {
                OutlinedButton(onClick = { expanded = true }) {
                    Text(stringResource(R.string.home_side_panel_avatar_mode) + ": " +
                        stringResource(options.first { it.first == appearance.mode }.second))
                }
                DropdownMenu(
                    expanded = expanded,
                    onDismissRequest = { expanded = false },
                    // This injected session pauses its recomposer on Launcher window-focus loss.
                    // A focusable popup would pause the very composition needed to dismiss it.
                    // These five choices need touch, not their own focused input window.
                    properties = PopupProperties(focusable = false),
                ) {
                    options.forEach { (mode, label) ->
                        DropdownMenuItem(
                            text = { Text(stringResource(label)) },
                            onClick = { expanded = false; HomeAvatarPreferences.setMode(context, mode) },
                        )
                    }
                }
            }
            if (appearance.enabled) {
                var size by remember(appearance.sizeScale) { mutableStateOf(appearance.sizeScale) }
                Text(stringResource(R.string.home_side_panel_avatar_size, (size * 100f).roundToInt()))
                Slider(
                    value = size,
                    onValueChange = { size = it },
                    valueRange = AvatarEffectOptions.MIN_SIZE..AvatarEffectOptions.MAX_SIZE,
                    steps = 25,
                    onValueChangeFinished = { HomeAvatarPreferences.setSizeScale(context, size) },
                )
                var period by remember(appearance.periodMs) { mutableStateOf(appearance.periodMs.toFloat()) }
                Text(stringResource(R.string.home_side_panel_avatar_period, period.roundToInt()))
                Slider(
                    value = period,
                    onValueChange = { period = it },
                    valueRange = AvatarEffectOptions.MIN_PERIOD.toFloat()..AvatarEffectOptions.MAX_PERIOD.toFloat(),
                    steps = 46,
                    onValueChangeFinished = { HomeAvatarPreferences.setPeriodMs(context, period.roundToInt()) },
                )
            }
            var offset by remember(appearance.homeOffsetDp) { mutableStateOf(appearance.homeOffsetDp) }
            Text(stringResource(R.string.home_side_panel_avatar_home_offset, offset.roundToInt()))
            Text(
                stringResource(R.string.home_side_panel_avatar_home_offset_summary),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Slider(
                value = offset,
                onValueChange = { offset = it },
                valueRange = HomeAvatarPreferences.MIN_HOME_OFFSET_DP..HomeAvatarPreferences.MAX_HOME_OFFSET_DP,
                steps = 95,
                onValueChangeFinished = { HomeAvatarPreferences.setHomeOffsetDp(context, offset) },
            )
        }
    }
}
