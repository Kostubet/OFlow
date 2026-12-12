package com.cosmod.launcherglass.xposed

import android.animation.ValueAnimator
import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import com.cosmod.launcherglass.BuildConfig
import com.cosmod.launcherglass.ui.FeatureSections
import com.cosmod.launcherglass.ui.FlexibleGridSettings as Keys
import com.cosmod.launcherglass.util.GlassLogger
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import java.lang.reflect.Member
import java.lang.reflect.Method

internal object FlexibleGrid {
    private var initialized = false
    private var live: Host? = null
    private var requestedMode = Mode()

    data class Mode(val resize: Boolean = false, val split: Boolean = false, val reset: Int = 0) {
        val enabled get() = resize || split
        val variant get() = (if (resize) 1 else 0) + (if (split) 2 else 0)
    }

    data class Motion(val animate: Boolean, val blurStrength: Int, val haptics: Boolean) {
        val animationsEnabled get() = animate && ValueAnimator.areAnimatorsEnabled()
    }

    fun configure(context: Context, loader: ClassLoader, prefs: Bundle, master: Boolean) {
        if (Application.getProcessName() != "com.android.systemui") return
        val enabled = master && prefs.getBoolean(FeatureSections.key("SHADE"), true)
        requestedMode = Mode(enabled && prefs.getBoolean(Keys.RESIZE), enabled && prefs.getBoolean(Keys.SPLIT_SLIDERS),
            prefs.getInt(Keys.RESET_GENERATION))
        val motion = Motion(prefs.getBoolean(Keys.ANIMATE),
            if (prefs.getBoolean(Keys.BLUR)) prefs.getInt(Keys.BLUR_STRENGTH).coerceIn(0, 100) else 0,
            prefs.getBoolean(Keys.HAPTICS))
        val playerLayout = Keys.playerLayout(prefs.getInt(Keys.PLAYER_LAYOUT))
        val playerSeek = prefs.getBoolean(Keys.PLAYER_SEEK, true)
        if (!initialized) {
            initialized = true
            if (requestedMode.enabled && android.os.Build.VERSION.SDK_INT >= 37) {
                val host = Host(loader, requestedMode, motion).apply {
                    this.playerLayout = playerLayout
                    this.playerSeek = playerSeek
                }
                val guard = startupGuard(context, host.mode)
                val started = SystemClock.elapsedRealtime()
                if (!AlertStartupGuard.begin(guard, started, BuildConfig.VERSION_CODE)) {
                    GlassLogger.i(TAG, "Stock control center: previous flexible grid startup was interrupted")
                    return
                }
                runCatching {
                    FlexibleGridStore.install(host)
                    if (host.mode.split) FlexibleGridSliders.install(host)
                    FlexibleGridResize.install(host)
                    if (host.mode.resize) FlexibleGridUnified.install(host, context)
                    live = host
                    GlassLogger.i(TAG, "Flexible grid initialized: resize=${host.mode.resize}, split=${host.mode.split}")
                }.onFailure { error ->
                    host.close()
                    GlassLogger.e(TAG, "Stock control center: unsupported grid contract", error)
                }
                Handler(Looper.getMainLooper()).postDelayed({ AlertStartupGuard.stable(guard, started) }, 30_000L)
            }
        }
        live?.motion = motion
        live?.let { host ->
            if (host.playerLayout != playerLayout || host.playerSeek != playerSeek) {
                host.playerLayout = playerLayout
                host.playerSeek = playerSeek
                host.refreshPlayerLayout()
            }
        }
    }

    fun clearStartupForRestart(context: Context) {
        val mode = live?.mode ?: requestedMode
        if (mode.enabled) AlertStartupGuard.clear(startupGuard(context, mode))
    }

    private fun startupGuard(context: Context, mode: Mode): SharedPreferences =
        context.createDeviceProtectedStorageContext().getSharedPreferences(
            "cpi_flexible_qs_${mode.variant}", Context.MODE_PRIVATE,
        )

    fun diagnostics(): String {
        val host = live
        return "Flexible grid active=${host?.active == true}, resize=${host?.mode?.resize == true}, " +
            "split=${host?.mode?.split == true}, restartPending=${requestedMode != (host?.mode ?: Mode(reset = requestedMode.reset))}"
    }

    class Host(private val loader: ClassLoader, val mode: Mode, @Volatile var motion: Motion) {
        private val hooks = ArrayList<XC_MethodHook.Unhook>()
        @Volatile var active = true
        var sliderLayers: (View, (View) -> Unit) -> Unit = { _, _ -> }
        var isSplitSlider: (View) -> Boolean = { false }
        var personalResizePreview: (View) -> Map<Any, Map<String, FlexibleGridNeighbors.Shift>> = { emptyMap() }
        var creatingSplitSlider: () -> Boolean = { false }
        var projectedRight: (Any?) -> RightProjection? = { null }
        @Volatile var playerLayout = Keys.PlayerLayout.STOCK
        @Volatile var playerSeek = true
        var refreshPlayerLayout: () -> Unit = {}

        fun avoidInlining(member: Member) {
            runCatching { XposedBridge::class.java.getMethod("deoptimizeMethod", Member::class.java).invoke(null, member) }
                .onFailure { GlassLogger.limited(TAG, "deoptimization") { "ART deoptimization is unavailable: $it" } }
        }

        fun type(name: String): Class<*> = loader.loadClass(name)
        fun qs(name: String): Class<*> = type("com.oplus.systemui.plugins.qs.$name")
        fun edit(name: String): Class<*> = qs("customize.$name")

        fun hook(member: Member, before: Boolean = false, action: (XC_MethodHook.MethodHookParam) -> Unit) {
            hooks += XposedBridge.hookMethod(member, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (before && active) execute(param)
                }

                override fun afterHookedMethod(param: MethodHookParam) {
                    if (!before && active && !param.hasThrowable()) execute(param)
                }

                private fun execute(param: MethodHookParam) {
                    runCatching { action(param) }.onFailure { error ->
                        GlassLogger.limited(TAG, member.name) { "${member.declaringClass.simpleName}.${member.name}: $error" }
                    }
                }
            })
        }

        fun scope(member: Member, depth: ThreadLocal<Int>) {
            hooks += XposedBridge.hookMethod(member, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    depth.set((depth.get() ?: 0) + 1)
                }

                override fun afterHookedMethod(param: MethodHookParam) {
                    val remaining = (depth.get() ?: 1) - 1
                    if (remaining == 0) depth.remove() else depth.set(remaining)
                }
            })
        }

        fun cleanup(member: Member, action: (XC_MethodHook.MethodHookParam) -> Unit) {
            hooks += XposedBridge.hookMethod(member, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    runCatching { action(param) }.onFailure { error ->
                        GlassLogger.limited(TAG, member.name) { "${member.name} cleanup: $error" }
                    }
                }
            })
        }

        fun installLowerTiles(install: () -> Unit) {
            val start = hooks.size
            runCatching(install).onFailure { error ->
                while (hooks.size > start) runCatching { hooks.removeAt(hooks.lastIndex).unhook() }
                GlassLogger.e(TAG, "Stock lower tile grid: unsupported resize contract", error)
            }
        }

        fun close() {
            active = false
            hooks.asReversed().forEach { runCatching { it.unhook() } }
            hooks.clear()
        }
    }

    data class RightProjection(val locations: List<*>, val pages: Int)

    const val TAG = "FlexibleGrid"
    const val COMBINED = "innerFake_brightness_volume"
    const val BRIGHTNESS = "innerFake_cpi_brightness"
    const val VOLUME = "innerFake_cpi_volume"

    fun slider(spec: Any?) = spec == BRIGHTNESS || spec == VOLUME
}

internal fun Class<*>.gridMethod(name: String, vararg params: Class<*>): Method =
    getDeclaredMethod(name, *params).also { it.isAccessible = true }
