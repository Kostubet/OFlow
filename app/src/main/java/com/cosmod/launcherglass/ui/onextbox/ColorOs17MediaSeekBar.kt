// Hosts native ColorOS 17 COUIIntentSeekBar from SystemUI with Compose fallback.
package com.cosmod.launcherglass.ui.onextbox

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color as AndroidColor
import android.graphics.RuntimeShader
import android.os.Build
import android.util.AttributeSet
import android.util.Log
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.AbsSeekBar
import android.widget.FrameLayout
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

private const val MEDIA_SEEK_TAG = "OFlow.MediaSeekBar"
private const val SYSTEMUI_PKG = "com.android.systemui"
private const val COUI_INTENT_SEEKBAR_CLASS = "com.coui.appcompat.seekbar.COUIIntentSeekBar"
private const val COUI_SEEKBAR_LISTENER_CLASS = "com.coui.appcompat.seekbar.core.COUISeekBarCore\$OnSeekBarChangeListener"
private const val NATIVE_SEEK_MAX = 1000

/**
 * Standard ColorOS 17 media playback seekbar (`COUIIntentSeekBar`) loaded from SystemUI,
 * with a pure-Compose spotlight fallback on non-ColorOS devices.
 */
@Composable
fun ColorOs17MediaSeekBar(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    playing: Boolean = false,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    onValueChangeFinished: (() -> Unit)? = null,
) {
    val start = valueRange.start
    val span = (valueRange.endInclusive - start).coerceAtLeast(1e-4f)
    val clampedValue = value.coerceIn(start, start + span)

    val context = LocalContext.current
    val colorScheme = COUITheme.colorScheme
    val isDarkPalette = colorScheme.background.luminance() < 0.5f
    val labelPrimaryArgb = colorScheme.labelPrimary.toArgb()
    val primaryArgb = colorScheme.primary.toArgb()

    val currentOnValueChange by rememberUpdatedState(onValueChange)
    val currentOnValueChangeFinished by rememberUpdatedState(onValueChangeFinished)
    val appContext = context.applicationContext

    var nativeHolder by remember(context, isDarkPalette) {
        mutableStateOf(NativeIntentSeekBarHolder.createImmediateIfWarm(appContext, context, isDarkPalette))
    }
    LaunchedEffect(context, isDarkPalette) {
        if (nativeHolder == null && !NativeIntentSeekBarHolder.isKnownUnavailable(isDarkPalette)) {
            nativeHolder = NativeIntentSeekBarHolder.createAsync(appContext, context, isDarkPalette)
        }
    }

    if (nativeHolder != null) {
        val holder = nativeHolder!!
        DisposableEffect(holder) {
            onDispose { holder.release() }
        }
        val targetProgress = (((clampedValue - start) / span) * NATIVE_SEEK_MAX)
            .roundToInt()
            .coerceIn(0, NATIVE_SEEK_MAX)

        AndroidView(
            factory = { holder.container },
            update = {
                holder.onFractionChanged = { frac ->
                    currentOnValueChange(start + span * frac.coerceIn(0f, 1f))
                }
                holder.onSeekFinished = {
                    currentOnValueChangeFinished?.invoke()
                }
                holder.sync(
                    progress = targetProgress,
                    enabled = enabled,
                    playing = playing,
                    dark = isDarkPalette,
                    labelPrimaryArgb = labelPrimaryArgb,
                    primaryArgb = primaryArgb,
                )
            },
            modifier = modifier
                .fillMaxWidth()
                .height(NativeSeekTargetHeight)
                .graphicsLayer { clip = false },
        )
    } else {
        ColorOs17MediaSeekBarFallback(
            value = clampedValue,
            onValueChange = onValueChange,
            modifier = modifier,
            enabled = enabled,
            playing = playing,
            valueRange = valueRange,
            onValueChangeFinished = onValueChangeFinished,
        )
    }
}

private class NativeIntentSeekBarHolder private constructor(
    val container: HostFrameLayout,
    val seek: AbsSeekBar,
    private val methods: SeekBarMethods,
) {
    var onFractionChanged: ((Float) -> Unit)? = null
    var onSeekFinished: (() -> Unit)? = null

    private var isTracking = false
    private var programmaticUpdate = false
    private var lastPlaying: Boolean? = null
    private var lastDark: Boolean? = null
    private var lastPrimary: Int? = null
    private var lastLabel: Int? = null
    private val defaultConicColor: Int = methods.getConicColor(seek)

    init {
        attachListener()
    }

    fun sync(
        progress: Int,
        enabled: Boolean,
        playing: Boolean,
        dark: Boolean,
        labelPrimaryArgb: Int,
        primaryArgb: Int,
    ) {
        if (seek.isEnabled != enabled) seek.isEnabled = enabled
        if (!isTracking && seek.progress != progress) {
            programmaticUpdate = true
            try {
                seek.progress = progress
            } finally {
                programmaticUpdate = false
            }
        }
        if (lastPlaying != playing) {
            lastPlaying = playing
            methods.setPlaybackState(seek, playing)
        }
        if (lastDark != dark || lastPrimary != primaryArgb || lastLabel != labelPrimaryArgb) {
            lastDark = dark
            lastPrimary = primaryArgb
            lastLabel = labelPrimaryArgb
            methods.applyPalette(seek, dark, defaultConicColor, labelPrimaryArgb, primaryArgb)
        }
    }

    fun release() {
        onFractionChanged = null
        onSeekFinished = null
        methods.clearListener(seek)
    }

    private fun attachListener() {
        val listenerType = methods.listenerMethod.parameterTypes.single()
        val proxy = Proxy.newProxyInstance(listenerType.classLoader, arrayOf(listenerType)) { p, method, args ->
            when (method.name) {
                "onStartTrackingTouch" -> {
                    isTracking = true
                    null
                }
                "onStopTrackingTouch" -> {
                    if (isTracking) {
                        isTracking = false
                        val frac = seek.progress.toFloat() / NATIVE_SEEK_MAX.toFloat()
                        onFractionChanged?.invoke(frac)
                        onSeekFinished?.invoke()
                    }
                    null
                }
                "onProgressChanged" -> {
                    val fromUser = args?.getOrNull(2) == true
                    if (!programmaticUpdate && (fromUser || isTracking)) {
                        val raw = (args?.getOrNull(1) as? Int) ?: seek.progress
                        val frac = raw.toFloat() / NATIVE_SEEK_MAX.toFloat()
                        onFractionChanged?.invoke(frac)
                    }
                    null
                }
                "hashCode" -> System.identityHashCode(p)
                "equals" -> p === args?.getOrNull(0)
                "toString" -> "OFlow native COUIIntentSeekBar listener"
                else -> null
            }
        }
        methods.listenerMethod.invoke(seek, proxy)
    }

    class HostFrameLayout(context: Context, private val seek: View) : FrameLayout(context) {
        private var touchActive = false

        init {
            clipChildren = false
            clipToPadding = false
            addView(
                seek,
                LayoutParams(
                    LayoutParams.MATCH_PARENT,
                    LayoutParams.MATCH_PARENT,
                    Gravity.CENTER_VERTICAL,
                ),
            )
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            var p = parent
            var depth = 0
            while (p is ViewGroup && depth < 3) {
                p.clipChildren = false
                p.clipToPadding = false
                p = p.parent
                depth++
            }
        }

        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            val action = event.actionMasked
            if (action == MotionEvent.ACTION_DOWN && seek.isEnabled) {
                touchActive = true
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            return try {
                super.dispatchTouchEvent(event)
            } finally {
                if (touchActive && (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL)) {
                    touchActive = false
                    parent?.requestDisallowInterceptTouchEvent(false)
                }
            }
        }
    }

    private class SeekBarMethods(val type: Class<*>) {
        val listenerMethod: Method = type.methods.single {
            it.name == "setOnSeekBarChangeListener" &&
                it.parameterCount == 1 &&
                it.parameterTypes[0].name == COUI_SEEKBAR_LISTENER_CLASS
        }
        private val playbackMethod: Method = type.methods.single {
            it.name == "setPlaybackState" && it.parameterCount == 1
        }
        private val statePlaying: Any = playbackMethod.parameterTypes.single().getField("PLAYING").get(null)!!
        private val statePaused: Any = playbackMethod.parameterTypes.single().getField("PAUSED").get(null)!!
        private val getConicColorMethod: Method? = runCatching { type.getMethod("getConicLightColor") }.getOrNull()
        private val setConicColorMethod: Method? = runCatching {
            type.getMethod("setConicLightColor", Int::class.javaPrimitiveType!!)
        }.getOrNull()
        private val progressColorListMethod: Method? = findColorStateListSetter("setProgressColor")
        private val backgroundColorListMethod: Method? = findColorStateListSetter("setSeekBarBackgroundColor")

        private fun findColorStateListSetter(name: String): Method? =
            type.methods.firstOrNull {
                it.name == name && it.parameterCount == 1 &&
                    it.parameterTypes[0] == ColorStateList::class.java
            }

        fun getConicColor(bar: AbsSeekBar): Int =
            runCatching { getConicColorMethod?.invoke(bar) as? Int }.getOrNull() ?: AndroidColor.WHITE

        fun setPlaybackState(bar: AbsSeekBar, playing: Boolean) {
            runCatching { playbackMethod.invoke(bar, if (playing) statePlaying else statePaused) }
        }

        fun clearListener(bar: AbsSeekBar) {
            runCatching { listenerMethod.invoke(bar, null) }
        }

        fun applyPalette(
            bar: AbsSeekBar,
            dark: Boolean,
            defaultConicColor: Int,
            labelPrimaryArgb: Int,
            primaryArgb: Int,
        ) {
            runCatching {
                setConicColorMethod?.invoke(bar, if (dark) defaultConicColor else primaryArgb)
            }
            if (!dark) {
                val trackBg = Color.Black.copy(alpha = 0.14f).toArgb()
                val progressTint = ColorStateList.valueOf(labelPrimaryArgb)
                val bgTint = ColorStateList.valueOf(trackBg)
                runCatching { progressColorListMethod?.invoke(bar, progressTint) }
                runCatching { backgroundColorListMethod?.invoke(bar, bgTint) }
                runCatching { bar.progressTintList = progressTint }
                runCatching { bar.progressBackgroundTintList = bgTint }
            }
        }
    }

    companion object {
        private class SysUiSeekEnv(
            val themed: Context,
            val type: Class<*>,
            val methods: SeekBarMethods,
        )

        private class EnvEntry(val env: SysUiSeekEnv?)

        private val envCache = ConcurrentHashMap<Boolean, EnvEntry>()

        fun isKnownUnavailable(dark: Boolean): Boolean = envCache[dark]?.let { it.env == null } == true

        fun createImmediateIfWarm(appContext: Context, hostContext: Context, dark: Boolean): NativeIntentSeekBarHolder? {
            val env = envCache[dark]?.env ?: return null
            return instantiate(hostContext, dark, env)
        }

        suspend fun createAsync(appContext: Context, hostContext: Context, dark: Boolean): NativeIntentSeekBarHolder? {
            val env = envCache[dark]?.env ?: withContext(Dispatchers.IO) {
                envCache.getOrPut(dark) { EnvEntry(loadSysUiEnv(appContext, dark)) }.env
            } ?: return null
            return instantiate(hostContext, dark, env)
        }

        private fun instantiate(hostContext: Context, dark: Boolean, env: SysUiSeekEnv): NativeIntentSeekBarHolder? {
            return runCatching {
                val bar = createFromMediaLayout(env.themed, env.type)
                    ?: createByStyleConstructor(env.themed, env.type)
                    ?: error("Could not instantiate $COUI_INTENT_SEEKBAR_CLASS")
                configureStockProperties(env.type, bar)
                val container = HostFrameLayout(hostContext, bar)
                NativeIntentSeekBarHolder(container, bar, env.methods)
            }.onFailure { error ->
                Log.w(MEDIA_SEEK_TAG, "Native COUIIntentSeekBar unavailable, using Compose fallback", error)
            }.getOrNull()
        }

        @SuppressLint("DiscouragedApi")
        private fun loadSysUiEnv(appContext: Context, dark: Boolean): SysUiSeekEnv? {
            return runCatching {
                val sysUi = appContext.createPackageContext(
                    SYSTEMUI_PKG,
                    Context.CONTEXT_INCLUDE_CODE or Context.CONTEXT_IGNORE_SECURITY,
                )
                val config = Configuration(sysUi.resources.configuration).apply {
                    uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                        if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
                }
                val cfgSysUi = sysUi.createConfigurationContext(config)
                val res = cfgSysUi.resources
                val themeId = listOf(
                    "Theme.SystemUI",
                    if (dark) "Theme.COUI.Dark" else "Theme.COUI",
                    "Theme.COUI",
                ).firstNotNullOfOrNull { name ->
                    res.getIdentifier(name, "style", SYSTEMUI_PKG).takeIf { it != 0 }
                } ?: sysUi.applicationInfo.theme.takeIf { it != 0 }
                    ?: android.R.style.Theme_DeviceDefault_DayNight

                val themed = ContextThemeWrapper(cfgSysUi, themeId)
                val type = sysUi.classLoader.loadClass(COUI_INTENT_SEEKBAR_CLASS)
                val methods = SeekBarMethods(type)
                Log.i(MEDIA_SEEK_TAG, "Loaded native ColorOS 17 COUIIntentSeekBar env (dark=$dark)")
                SysUiSeekEnv(themed, type, methods)
            }.onFailure { error ->
                Log.w(MEDIA_SEEK_TAG, "Native COUIIntentSeekBar unavailable, using Compose fallback", error)
            }.getOrNull()
        }

        @SuppressLint("DiscouragedApi")
        fun tryCreate(appContext: Context, dark: Boolean): NativeIntentSeekBarHolder? {
            val env = envCache.getOrPut(dark) {
                EnvEntry(loadSysUiEnv(appContext.applicationContext, dark))
            }.env ?: return null
            return instantiate(appContext, dark, env)
        }

        @SuppressLint("DiscouragedApi")
        private fun createFromMediaLayout(themedSysUi: Context, type: Class<*>): AbsSeekBar? {
            val layoutId = themedSysUi.resources.getIdentifier(
                "qs_media_container_dialog_layout",
                "layout",
                SYSTEMUI_PKG,
            )
            if (layoutId == 0) return null
            val ctor = type.getConstructor(Context::class.java, AttributeSet::class.java)
            return themedSysUi.resources.getLayout(layoutId).use { xml ->
                while (xml.next() != XmlPullParser.END_DOCUMENT) {
                    if (xml.eventType == XmlPullParser.START_TAG && xml.name == type.name) {
                        return@use ctor.newInstance(themedSysUi, xml) as AbsSeekBar
                    }
                }
                null
            }
        }

        @SuppressLint("DiscouragedApi")
        private fun createByStyleConstructor(themedSysUi: Context, type: Class<*>): AbsSeekBar? {
            val res = themedSysUi.resources
            val fourArg = type.constructors.firstOrNull {
                it.parameterTypes.contentEquals(
                    arrayOf(Context::class.java, AttributeSet::class.java, Integer.TYPE, Integer.TYPE),
                )
            }
            if (fourArg != null) {
                val attr = res.getIdentifier("couiIntentSeekBarStyle", "attr", SYSTEMUI_PKG)
                val style = res.getIdentifier("COUIIntentSeekBar", "style", SYSTEMUI_PKG)
                return fourArg.newInstance(themedSysUi, null, attr, style) as AbsSeekBar
            }
            val twoArg = type.constructors.firstOrNull {
                it.parameterTypes.contentEquals(arrayOf(Context::class.java, AttributeSet::class.java))
            }
            if (twoArg != null) return twoArg.newInstance(themedSysUi, null) as AbsSeekBar
            val oneArg = type.constructors.firstOrNull {
                it.parameterTypes.contentEquals(arrayOf(Context::class.java))
            }
            return oneArg?.newInstance(themedSysUi) as? AbsSeekBar
        }

        private fun configureStockProperties(type: Class<*>, bar: AbsSeekBar) {
            fun invokeBool(name: String, value: Boolean) {
                runCatching {
                    type.getMethod(name, Boolean::class.javaPrimitiveType!!).invoke(bar, value)
                }
            }
            invokeBool("setFollowSystemTheme", false)
            invokeBool("setFollowThumb", true)
            invokeBool("setConicLightEnabled", true)
            invokeBool("setShowThumb", false)
            invokeBool("setEnableVibrator", false)
            invokeBool("setPhysicalEnabled", false)
            bar.thumbOffset = 0
            bar.splitTrack = false
            bar.max = NATIVE_SEEK_MAX
            bar.isClickable = true
        }
    }
}

@SuppressLint("NewApi")
@Composable
private fun ColorOs17MediaSeekBarFallback(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    playing: Boolean = false,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    onValueChangeFinished: (() -> Unit)? = null,
) {
    val start = valueRange.start
    val span = (valueRange.endInclusive - start).coerceAtLeast(1e-4f)
    val end = start + span

    val colorScheme = COUITheme.colorScheme
    val isDarkPalette = colorScheme.background.luminance() < 0.5f
    val layoutDirection = LocalLayoutDirection.current
    val currentOnValueChange by rememberUpdatedState(onValueChange)
    val currentOnValueChangeFinished by rememberUpdatedState(onValueChangeFinished)
    val currentValue by rememberUpdatedState(value.coerceIn(start, end))
    val scope = rememberCoroutineScope()

    var isDragging by remember { mutableStateOf(false) }
    var isPointerDown by remember { mutableStateOf(false) }
    var horizontalPull by remember { mutableFloatStateOf(0f) }

    val elasticPull by animateFloatAsState(
        targetValue = horizontalPull,
        animationSpec = spring(dampingRatio = 0.76f, stiffness = 360f),
        label = "C17MediaSeekPull",
    )

    val spotLightX = remember { Animatable(0f) }
    val spotLightY = remember { Animatable(0f) }
    var spotTargetX by remember { mutableFloatStateOf(0f) }
    var spotTargetY by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(enabled) {
        if (!enabled) return@LaunchedEffect
        launch {
            snapshotFlow { spotTargetX }.collectLatest { targetX ->
                if (isPointerDown) {
                    spotLightX.animateTo(
                        targetValue = targetX,
                        animationSpec = spring(
                            dampingRatio = MediaFollowDampingRatio,
                            stiffness = MediaFollowStiffness,
                        ),
                    )
                }
            }
        }
        launch {
            snapshotFlow { spotTargetY }.collectLatest { targetY ->
                if (isPointerDown) {
                    spotLightY.animateTo(
                        targetValue = targetY,
                        animationSpec = spring(
                            dampingRatio = MediaFollowDampingRatio,
                            stiffness = MediaFollowStiffness,
                        ),
                    )
                }
            }
        }
    }
    val haloBrush = remember(isDarkPalette, colorScheme.primary) {
        val centerColor = if (isDarkPalette) {
            Color.White.copy(alpha = 0.38f)
        } else {
            colorScheme.primary.copy(alpha = 0.24f)
        }
        val midColor = if (isDarkPalette) {
            Color.White.copy(alpha = 0.14f)
        } else {
            colorScheme.primary.copy(alpha = 0.09f)
        }
        Brush.radialGradient(
            0f to centerColor,
            0.42f to midColor,
            1f to Color.Transparent,
            center = Offset.Zero,
            radius = 100f,
        )
    }
    val spotLightShader = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching { RuntimeShader(ColorOs17SpotlightShader) }.getOrNull()
        } else {
            null
        }
    }
    val spotLightBrush = remember(spotLightShader) {
        spotLightShader?.let(::ShaderBrush)
    }

    val animatedValue by animateFloatAsState(
        targetValue = currentValue,
        animationSpec = spring(
            dampingRatio = 0.96f,
            stiffness = if (isDragging) 1755f else 322f,
        ),
        label = "C17MediaSeekValue",
    )

    val expandFraction by animateFloatAsState(
        targetValue = if (isPointerDown || isDragging) 1f else 0f,
        animationSpec = tween(
            durationMillis = MediaResizeDurationMillis,
            easing = MediaResizeEasing,
        ),
        label = "C17MediaSeekExpand",
    )

    val touchGlow by animateFloatAsState(
        targetValue = when {
            !enabled -> 0f
            isPointerDown || isDragging -> 1f
            playing -> 0.28f
            else -> 0f
        },
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = if (isPointerDown || isDragging) MediaGlowStiffness else MediaExtinguishStiffness,
        ),
        label = "C17MediaSeekGlow",
    )

    val trackBgColor by animateColorAsState(
        targetValue = if (isDarkPalette) DarkMediaTrackBg else LightMediaTrackBg,
        animationSpec = tween(MediaResizeDurationMillis, easing = MediaResizeEasing),
        label = "C17MediaTrackBg",
    )

    val activeBaseColor by animateColorAsState(
        targetValue = when {
            !enabled -> colorScheme.disabledProgress
            isDarkPalette -> Color.White
            else -> colorScheme.labelPrimary
        },
        animationSpec = tween(MediaResizeDurationMillis, easing = MediaResizeEasing),
        label = "C17MediaActiveBg",
    )

    val activeHotColor = if (isDarkPalette) {
        Color.White
    } else {
        lerp(activeBaseColor, colorScheme.primary, 0.45f)
    }

    fun valueAtFraction(fraction: Float): Float =
        start + span * fraction.coerceIn(0f, 1f)

    val semanticsModifier = Modifier.semantics {
        progressBarRangeInfo = ProgressBarRangeInfo(currentValue, start..end, 0)
        if (!enabled) {
            disabled()
        } else {
            setProgress { target ->
                currentOnValueChange(target.coerceIn(start, end))
                true
            }
        }
    }

    Canvas(
        modifier = modifier
            .height(MediaTouchTargetHeight)
            .graphicsLayer {
                clip = false
                scaleX = 1f + abs(elasticPull) / size.width.coerceAtLeast(1f)
                translationX = elasticPull * 0.5f
            }
            .then(semanticsModifier)
            .then(
                if (enabled) {
                    Modifier.pointerInput(start, span, layoutDirection) {
                        val restHalfPx = RestingTrackHeight.toPx() * 0.5f

                        fun fractionAt(x: Float): Float {
                            val usable = (size.width - restHalfPx * 2f).coerceAtLeast(1f)
                            val visual = (x - restHalfPx) / usable
                            return if (layoutDirection == LayoutDirection.Rtl) 1f - visual else visual
                        }

                        awaitEachGesture {
                            val down = awaitFirstDown(
                                requireUnconsumed = false,
                                pass = PointerEventPass.Initial,
                            )
                            scope.launch {
                                spotLightX.snapTo(down.position.x)
                                spotLightY.snapTo(down.position.y)
                            }
                            spotTargetX = down.position.x
                            spotTargetY = down.position.y
                            isPointerDown = true

                            var moved = false
                            var lastPosition = down.position
                            var released = false
                            try {
                                while (true) {
                                    val event = awaitPointerEvent(PointerEventPass.Initial)
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break

                                    if (!change.pressed) {
                                        released = true
                                        if (!moved) {
                                            currentOnValueChange(valueAtFraction(fractionAt(change.position.x)))
                                        }
                                        break
                                    }

                                    lastPosition = change.position
                                    if (event.changes.any { it.id != down.id && (it.pressed || it.previousPressed) }) break
                                    if (!moved &&
                                        abs(lastPosition.y - down.position.y) > viewConfiguration.touchSlop &&
                                        abs(lastPosition.y - down.position.y) > abs(lastPosition.x - down.position.x)
                                    ) {
                                        break
                                    }

                                    spotTargetX = lastPosition.x
                                    spotTargetY = lastPosition.y

                                    if (!moved && abs(lastPosition.x - down.position.x) > viewConfiguration.touchSlop) {
                                        moved = true
                                        isDragging = true
                                    }

                                    if (moved) {
                                        change.consume()
                                        val excess = lastPosition.x - lastPosition.x.coerceIn(restHalfPx, size.width - restHalfPx)
                                        val limit = 10.dp.toPx()
                                        horizontalPull = limit * excess / (limit * 2f + abs(excess))
                                        currentOnValueChange(valueAtFraction(fractionAt(lastPosition.x)))
                                    }
                                }
                            } finally {
                                horizontalPull = 0f
                                isPointerDown = false
                                isDragging = false
                                if (released) currentOnValueChangeFinished?.invoke()
                            }
                        }
                    }
                } else {
                    Modifier
                },
            ),
    ) {
        val restHeightPx = RestingTrackHeight.toPx()
        val expandedHeightPx = ExpandedTrackHeight.toPx()
        val trackHeightPx = restHeightPx + (expandedHeightPx - restHeightPx) * expandFraction
        val halfTrackPx = trackHeightPx * 0.5f
        val centerY = size.height * 0.5f

        val capInset = expandedHeightPx * 0.5f
        val usableWidth = (size.width - capInset * 2f).coerceAtLeast(0f)

        val renderedValue = if (isDragging) currentValue else animatedValue
        val fraction = ((renderedValue - start) / span).coerceIn(0f, 1f)
        val visualFraction = if (layoutDirection == LayoutDirection.Rtl) 1f - fraction else fraction
        val tipX = capInset + visualFraction * usableWidth

        val trackLeft = capInset - halfTrackPx
        val trackRight = capInset + usableWidth + halfTrackPx
        val trackTop = centerY - halfTrackPx
        val trackWidth = (trackRight - trackLeft).coerceAtLeast(trackHeightPx)
        val trackOffset = Offset(trackLeft, trackTop)
        val trackSize = Size(trackWidth, trackHeightPx)
        val trackRadius = CornerRadius(halfTrackPx)

        drawRoundRect(
            color = trackBgColor,
            topLeft = trackOffset,
            size = trackSize,
            cornerRadius = trackRadius,
        )

        val fillLeft = if (layoutDirection == LayoutDirection.Rtl) tipX - halfTrackPx else trackLeft
        val fillRight = if (layoutDirection == LayoutDirection.Rtl) trackRight else tipX + halfTrackPx
        val clampedFillLeft = fillLeft.coerceIn(trackLeft, trackRight - trackHeightPx)
        val clampedFillRight = fillRight.coerceIn(clampedFillLeft + trackHeightPx * fraction.coerceAtLeast(0.08f), trackRight)
        val fillWidth = (clampedFillRight - clampedFillLeft).coerceAtLeast(0f)

        if (fillWidth > 0f && fraction > 0.001f) {
            val fillStart = if (layoutDirection == LayoutDirection.Rtl) clampedFillRight else clampedFillLeft
            val fillEnd = if (layoutDirection == LayoutDirection.Rtl) clampedFillLeft else clampedFillRight
            if (touchGlow > 0.05f) {
                drawRoundRect(
                    brush = Brush.horizontalGradient(
                        colors = listOf(
                            activeBaseColor.copy(alpha = if (isDarkPalette) 0.88f else 0.92f),
                            lerp(activeBaseColor, activeHotColor, touchGlow),
                        ),
                        startX = minOf(fillStart, fillEnd),
                        endX = maxOf(fillStart, fillEnd),
                    ),
                    topLeft = Offset(clampedFillLeft, trackTop),
                    size = Size(fillWidth, trackHeightPx),
                    cornerRadius = trackRadius,
                )
            } else {
                drawRoundRect(
                    color = activeBaseColor,
                    topLeft = Offset(clampedFillLeft, trackTop),
                    size = Size(fillWidth, trackHeightPx),
                    cornerRadius = trackRadius,
                )
            }
        }

        if (touchGlow > 0.005f) {
            val haloCenterX = if (isPointerDown || isDragging) {
                spotLightX.value.coerceIn(trackLeft, trackRight)
            } else {
                tipX
            }
            val verticalRadius = 21.dp.toPx() * (0.65f + 0.35f * touchGlow)
            translate(left = haloCenterX, top = centerY) {
                scale(
                    scaleX = (2.35f * verticalRadius) / 100f,
                    scaleY = verticalRadius / 100f,
                    pivot = Offset.Zero,
                ) {
                    drawCircle(
                        brush = haloBrush,
                        radius = 100f,
                        center = Offset.Zero,
                        alpha = touchGlow,
                    )
                }
            }
        }

        if (enabled && touchGlow > 0.01f && (isPointerDown || isDragging)) {
            val radius3d = MediaSpotStartRadiusPx + (MediaSpotEndRadiusPx - MediaSpotStartRadiusPx) * touchGlow
            val endIntensity = if (isDarkPalette) MediaSpotDarkIntensity else MediaSpotLightIntensity
            val intensity = endIntensity * touchGlow
            val blend = if (isDarkPalette) BlendMode.Plus else BlendMode.Overlay
            val lightX = spotLightX.value.coerceIn(trackLeft, trackRight)
            val lightY = centerY

            if (spotLightBrush != null && spotLightShader != null) {
                spotLightShader.setFloatUniform("resolution", size.width, size.height)
                spotLightShader.setFloatUniform("u_lightPosAndHeight", lightX, lightY, radius3d, intensity)
                spotLightShader.setFloatUniform("u_lightColorAndAmbient", 1f, 1f, 1f, MediaAmbientStrength)
                spotLightShader.setFloatUniform(
                    "u_lightingParams",
                    MediaDiffuseStrength,
                    MediaLightHeightPx,
                    MediaNoise,
                    MediaDither,
                )
                drawRoundRect(
                    brush = spotLightBrush,
                    topLeft = trackOffset,
                    size = trackSize,
                    cornerRadius = trackRadius,
                    blendMode = blend,
                )
            } else if (radius3d > MediaLightHeightPx) {
                val planarRadius = sqrt(radius3d * radius3d - MediaLightHeightPx * MediaLightHeightPx)
                val stops = Array(MediaSpotSampleCount) { idx ->
                    val pf = idx.toFloat() / (MediaSpotSampleCount - 1)
                    val pd = planarRadius * pf
                    val d3 = sqrt(pd * pd + MediaLightHeightPx * MediaLightHeightPx)
                    val inv = (1f - d3 / radius3d).coerceIn(0f, 1f)
                    val att = inv * inv * (3f - 2f * inv)
                    val diff = MediaLightHeightPx / d3
                    val a = ((MediaAmbientStrength + MediaDiffuseStrength * diff) * att * 1.5f * intensity)
                        .coerceIn(0f, 1f)
                    pf to Color.White.copy(alpha = a)
                }
                drawRoundRect(
                    brush = Brush.radialGradient(
                        colorStops = stops,
                        center = Offset(lightX, lightY),
                        radius = planarRadius,
                    ),
                    topLeft = trackOffset,
                    size = trackSize,
                    cornerRadius = trackRadius,
                    blendMode = blend,
                )
            }
        }
    }
}

private val NativeSeekTargetHeight = 34.dp
private val RestingTrackHeight = 4.5.dp
private val ExpandedTrackHeight = 9.dp
private val MediaTouchTargetHeight = 36.dp
private val DarkMediaTrackBg = Color(0x38FFFFFF)
private val LightMediaTrackBg = Color(0x1F000000)

private const val MediaResizeDurationMillis = 183
private val MediaResizeEasing = CubicBezierEasing(0.33f, 0f, 0.67f, 1f)
private const val MediaGlowStiffness = 1755f
private const val MediaExtinguishStiffness = 247f
private const val MediaFollowStiffness = 322f
private const val MediaFollowDampingRatio = 0.85f

private const val MediaSpotStartRadiusPx = 90f
private const val MediaSpotEndRadiusPx = 420f
private const val MediaLightHeightPx = 180f
private const val MediaSpotLightIntensity = 0.6f
private const val MediaSpotDarkIntensity = 0.85f
private const val MediaAmbientStrength = 0.4f
private const val MediaDiffuseStrength = 0.4f
private const val MediaNoise = 0.08f
private const val MediaDither = 0f
private const val MediaSpotSampleCount = 11
