package com.cosmod.launcherglass.xposed

import android.animation.ValueAnimator
import android.app.Activity
import android.app.Application
import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.graphics.RenderEffect
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.VelocityTracker
import android.view.Window
import android.view.WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS
import android.view.WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS
import android.view.WindowManager.LayoutParams.FLAG_BLUR_BEHIND
import android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.animation.doOnEnd
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnLayout
import androidx.core.view.doOnPreDraw
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import androidx.dynamicanimation.animation.FloatValueHolder
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.cosmod.launcherglass.ui.DesktopAppearance
import com.cosmod.launcherglass.ui.DesktopAppearance.ColorSource
import com.cosmod.launcherglass.ui.DesktopAppearance.Mode
import com.cosmod.launcherglass.ui.DesktopAppearance.Theme
import com.cosmod.launcherglass.ui.GlassEngineSettings
import com.cosmod.launcherglass.ui.SettingsDefaults
import com.cosmod.launcherglass.ui.SettingsProvider.Companion as Keys
import com.cosmod.launcherglass.ui.onextbox.ColorOsDialogButtonMotion
import com.cosmod.launcherglass.ui.onextbox.ColorOsPopupMaterialView
import com.cosmod.launcherglass.ui.onextbox.applyOplusPopupBlur
import com.cosmod.launcherglass.util.GlassBlur
import com.cosmod.launcherglass.util.GlassLogger
import com.cosmod.launcherglass.util.IconPalette
import com.cosmod.launcherglass.util.WallpaperHelper
import de.robv.android.xposed.XposedHelpers
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Copy
import io.github.suqi8.coui.kmp.icon.extended.Image
import java.lang.reflect.Proxy
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.sign
import kotlin.math.roundToInt

internal object DesktopAppearancePanel {
    private val writes by lazy { Executors.newSingleThreadExecutor() }
    private val wallpapers by lazy { Executors.newSingleThreadExecutor() }
    private val previewIcons by lazy { Executors.newSingleThreadExecutor() }
    private val enter = PathInterpolator(.25f, .20f, .22f, 1f)
    private val exit = PathInterpolator(.38f, .04f, .34f, 1f)
    private val modeTransition = PathInterpolator(.24f, .06f, .24f, 1f)
    private val controlSpring = PathInterpolator(.28f, .02f, .42f, 1.23f)
    private const val MODE_TRANSITION_MS = 365L
    private const val SLIDER_BLUR_STEPS = 6

    class Contract(loader: ClassLoader) {
        private fun findProgressListener(type: Class<*>): Pair<java.lang.reflect.Method, java.lang.reflect.Method>? {
            val matches = type.methods.mapNotNull { setter ->
                if (setter.name != "setOnSeekBarChangeListener" || setter.returnType != Void.TYPE) return@mapNotNull null
                val listener = setter.parameterTypes.singleOrNull()?.takeIf { it.isInterface } ?: return@mapNotNull null
                val progress = listener.methods.singleOrNull {
                    val args = it.parameterTypes
                    it.returnType == Void.TYPE && args.getOrNull(0)?.isAssignableFrom(type) == true &&
                        args.getOrNull(1) == Int::class.javaPrimitiveType &&
                        (args.size == 2 || args.size == 3 && args[2] == Boolean::class.javaPrimitiveType)
                } ?: return@mapNotNull null
                setter to progress
            }
            return matches.singleOrNull { it.first.declaringClass == type } ?: matches.singleOrNull()
        }

        private val stock = runCatching {
            val type = loader.loadClass("com.coui.appcompat.seekbar.COUISeekBar")
            val constructor = type.getConstructor(Context::class.java)
            findProgressListener(type)?.let { constructor to it }
        }.getOrNull()
        private val seekType = stock?.first?.declaringClass ?: android.widget.SeekBar::class.java
        val seek = seekType.getConstructor(Context::class.java)
        val max = seekType.getMethod("setMax", Int::class.javaPrimitiveType)
        val progress = seekType.getMethod("setProgress", Int::class.javaPrimitiveType)
        val start = runCatching { seekType.getMethod("getProgressStart") }.getOrNull()
        val length = runCatching { seekType.getMethod("getSeekBarLength") }.getOrNull()
        // The system input beneath the color track also supports firmware without the COUI listener adapter.
        private val changeListener = stock?.second ?: checkNotNull(findProgressListener(seekType))
        val listener = changeListener.first
        val listenerType: Class<*> = listener.parameterTypes[0]
        val progressCallback = changeListener.second
        val segments = runCatching { AppearanceSegmentContract(loader) }.getOrNull()
    }

    fun contract(loader: ClassLoader) = Contract(loader)

    fun open(host: Activity, native: Contract): Dialog? {
        val stored = host.contentResolver.call(Keys.CONTENT_URI, Keys.METHOD_GET_ALL, null, null) ?: return null
        if (!stored.getBoolean(Keys.KEY_ENABLED, true)) return null
        var backAction: () -> Unit = {}
        val dialog = object : Dialog(host) {
            @Deprecated("Used by the host dialog to dispatch Back on older firmware.")
            override fun onBackPressed() = backAction()
        }
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val resources = DesktopAppearanceResources(host)
        val systemDark = IconPalette.isSystemDark(host)
        var profile = DesktopAppearance.read(stored, systemDark)
        var darken = stored.getInt(DesktopAppearance.DIM_WALLPAPER) == 1
        var large = stored.getInt(DesktopAppearance.LARGE_ICONS) == 1
        var wallpaper: Bitmap? = null
        var loadingPickerWallpaper = false
        var closing = false
        var wallpaperTone: IconPalette.WallpaperTone? = null
        val handler = Handler(Looper.getMainLooper())
        val pending = Bundle()
        val app = host.applicationContext
        var applying = false
        lateinit var flush: Runnable
        flush = Runnable {
            if (pending.isEmpty || applying) return@Runnable
            val change = Bundle(pending)
            pending.clear()
            applying = true
            DesktopAppearanceTransition.beforeChange(host, change) {
                writes.execute {
                    runCatching {
                        app.contentResolver.call(Keys.CONTENT_URI, Keys.METHOD_SET_DESKTOP_APPEARANCE, null, change)
                    }.onFailure {
                        GlassLogger.limited("DesktopAppearance", "save") { "Could not save appearance: ${it.message}" }
                    }
                    handler.post {
                        applying = false
                        if (!pending.isEmpty && !handler.hasCallbacks(flush)) handler.post(flush)
                    }
                }
            }
        }
        fun save(vararg values: Pair<String, Int>, delay: Long = 72L) {
            for ((key, value) in values) pending.putInt(key, value)
            handler.removeCallbacks(flush)
            handler.postDelayed(flush, delay)
        }

        fun dp(value: Int) = DesktopAppearanceToolbar.dp(host, value)
        val density = host.resources.displayMetrics.density
        val foreground = if (systemDark) Color.WHITE else 0xff17181a.toInt()
        val contrast = ColorUtils.setAlphaComponent(foreground, 190)
        val accent = android.util.TypedValue().let { value ->
            if (host.theme.resolveAttribute(android.R.attr.colorAccent, value, true) && Color.alpha(value.data) > 0)
                value.data else 0xff1677ff.toInt()
        }
        val root = FrameLayout(host).apply { clipChildren = false; clipToPadding = false }
        val cardHost = FrameLayout(host).apply { clipChildren = false }
        val scroll = ScrollView(host).apply {
            clipChildren = false
            clipToPadding = false
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        val radius = 35f
        val material = ColorOsPopupMaterialView(host, systemDark, radius).apply {
            setBackgroundColor(if (systemDark) 0xe624252a.toInt() else 0xebf6f6f9.toInt())
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            doOnPreDraw { applyOplusPopupBlur(this, systemDark, density, radius) }
        }
        var heightMotion: ValueAnimator? = null
        var applyResizeFrame: (() -> Unit)? = null
        var animatedTopInset = 0
        var pickerMotion: ValueAnimator? = null
        var pickerActive = false
        var pull: (Offset, Boolean) -> Unit = { _, _ -> }
        var release: (Float?, Offset) -> Unit = { _, _ -> }
        val horizontalControls = mutableListOf<View>()
        val card = object : FrameLayout(host) {
            private val slop = ViewConfiguration.get(host).scaledTouchSlop
            private var startX = 0f
            private var startY = 0f
            private var pulling = false
            private var verticalPull = false
            private var beganOnHeader = false
            private var beganOnHorizontalControl = false
            private var velocity: VelocityTracker? = null

            override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                if (event.actionMasked == MotionEvent.ACTION_DOWN && event.y < animatedTopInset) return false
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        velocity?.recycle()
                        velocity = VelocityTracker.obtain()
                        material.spotlightDown(event.x, event.y)
                    }
                    MotionEvent.ACTION_MOVE -> material.spotlightMove(event.x, event.y)
                    MotionEvent.ACTION_UP -> material.spotlightUp(event.x, event.y)
                    MotionEvent.ACTION_CANCEL -> material.cancelSpotlight()
                }
                val raw = MotionEvent.obtain(event)
                raw.offsetLocation(event.rawX - event.x, event.rawY - event.y)
                velocity?.addMovement(raw)
                raw.recycle()
                try {
                    return super.dispatchTouchEvent(event)
                } finally {
                    if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                        velocity?.recycle()
                        velocity = null
                    }
                }
            }

            override fun onDetachedFromWindow() {
                velocity?.recycle()
                velocity = null
                super.onDetachedFromWindow()
            }

            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                measureChild(scroll, widthMeasureSpec, heightMeasureSpec)
                setMeasuredDimension(scroll.measuredWidth, scroll.measuredHeight)
                material.measure(MeasureSpec.makeMeasureSpec(measuredWidth, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(measuredHeight, MeasureSpec.EXACTLY))
            }

            override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
                super.onLayout(changed, left, top, right, bottom)
                applyResizeFrame?.invoke()
            }

            private fun pastSlop(delta: Float): Float = delta.sign * (abs(delta) - slop).coerceAtLeast(0f)

            private fun pullAt(event: MotionEvent) {
                pull(Offset(pastSlop(event.rawX - startX), pastSlop(event.rawY - startY)), verticalPull)
            }

            override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        startX = event.rawX
                        startY = event.rawY
                        pulling = false
                        verticalPull = false
                        beganOnHeader = event.y - animatedTopInset <= dp(54)
                        val position = IntArray(2)
                        beganOnHorizontalControl = horizontalControls.any { control ->
                            if (!control.isShown) return@any false
                            control.getLocationOnScreen(position)
                            startX >= position[0] && startX < position[0] + control.width * scaleX &&
                                startY >= position[1] && startY < position[1] + control.height * scaleY
                        }
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = abs(event.rawX - startX)
                        val dy = event.rawY - startY
                        val horizontal = dx >= abs(dy)
                        if (horizontal && beganOnHorizontalControl) return false
                        if (maxOf(dx, abs(dy)) > slop && (horizontal || beganOnHeader ||
                                !scroll.canScrollVertically(if (dy < 0f) 1 else -1))) {
                            pulling = true
                            verticalPull = !horizontal
                            pullAt(event)
                            return true
                        }
                    }
                }
                return super.onInterceptTouchEvent(event)
            }

            override fun onTouchEvent(event: MotionEvent): Boolean {
                if (!pulling) return super.onTouchEvent(event)
                when (event.actionMasked) {
                    MotionEvent.ACTION_MOVE -> pullAt(event)
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        val released = event.actionMasked == MotionEvent.ACTION_UP
                        if (released) velocity?.computeCurrentVelocity(1000)
                        val distance = if (released && verticalPull) pastSlop(event.rawY - startY) else null
                        val speed = if (released) Offset(velocity?.xVelocity ?: 0f, velocity?.yVelocity ?: 0f)
                            else Offset.Zero
                        release(distance, speed)
                        pulling = false
                    }
                }
                return true
            }
        }.apply {
            isClickable = true
            clipChildren = false
            clipToPadding = false
        }
        fun label(text: String, size: Float) = TextView(host).apply {
            this.text = text
            textSize = size
            gravity = Gravity.CENTER
            setTextColor(foreground)
        }
        fun ripple(radius: Int, color: Int) = RippleDrawable(ColorStateList.valueOf(color), null,
            GradientDrawable().apply {
                cornerRadius = dp(radius).toFloat()
                setColor(Color.WHITE)
            })
        val buttonTint = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_selected), intArrayOf()),
            intArrayOf(accent, foreground))
        fun appearanceButton(icon: android.graphics.drawable.Drawable?, title: String, filled: Boolean, action: () -> Unit) =
            AppearanceIconButton(host, systemDark, icon, buttonTint, filled).apply {
                contentDescription = resources.text(title)
                setOnClickListener { action() }
            }
        val body = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(dp(14), dp(7), dp(14), dp(13))
        }
        val header = FrameLayout(host).apply { clipChildren = false; clipToPadding = false }
        val titleLayout = FrameLayout.LayoutParams(-1, -1).apply {
            marginStart = dp(50)
            marginEnd = dp(if (profile.canBlurBackdrop) 98 else 50)
        }
        header.addView(label(resources.text("title"), 16f).apply {
            typeface = Typeface.DEFAULT_BOLD
            isAccessibilityHeading = true
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }, titleLayout)
        lateinit var shadeButton: View
        shadeButton = appearanceButton(resources.icon("ic_nav_light"), "dim_wallpaper", filled = true) {
            darken = !darken
            shadeButton.isSelected = darken
            save(DesktopAppearance.DIM_WALLPAPER to if (darken) 1 else 0)
        }
        shadeButton.isSelected = darken
        header.addView(shadeButton, FrameLayout.LayoutParams(dp(44), dp(44), Gravity.START or Gravity.CENTER_VERTICAL))
        lateinit var sizeButton: View
        sizeButton = appearanceButton(COUIIcons.Copy.asLauncherGlyph(host), "icon_size_toggle", filled = true) {
            large = !large
            sizeButton.isSelected = large
            save(DesktopAppearance.LARGE_ICONS to if (large) 1 else 0, delay = 145L)
        }
        sizeButton.isSelected = large
        header.addView(sizeButton, FrameLayout.LayoutParams(dp(44), dp(44), Gravity.END or Gravity.CENTER_VERTICAL))
        var updateControlLayout: () -> Unit = {}
        lateinit var blurButton: View
        blurButton = appearanceButton(resources.icon("ic_nav_glass"), "icon_blur_toggle", filled = true) {
            profile = profile.copy(frostedBackdrop = !profile.frostedBackdrop)
            blurButton.isSelected = profile.frostedBackdrop
            save(DesktopAppearance.FROSTED_BACKDROP to if (profile.frostedBackdrop) 1 else 0)
            updateControlLayout()
        }
        header.addView(blurButton, FrameLayout.LayoutParams(dp(44), dp(44), Gravity.END or Gravity.CENTER_VERTICAL)
            .apply { marginEnd = dp(50) })
        body.addView(header, LinearLayout.LayoutParams(-1, dp(47)))

        val samples = linkedMapOf<Mode, Choice>()
        val colorControls = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            alpha = 0f
        }
        val colorReveal = FrameLayout(host)
        val darkLogoControls = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            alpha = 0f
        }
        val blurControls = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            alpha = 0f
        }
        val materialRowHeight = dp(18) + dp(34)
        val darkLogoHeight = dp(18) + dp(36) * 2 + dp(5) + materialRowHeight
        val themeControls = FrameLayout(host).apply { alpha = 0f }.also(horizontalControls::add)
        val sliderBlur = arrayOfNulls<RenderEffect>(SLIDER_BLUR_STEPS + 1)
        val sliderBlurLevel = IntArray(3)
        val colorHeight = dp(36) * 3 + dp(18) + dp(54) + dp(5)
        val themeHeight = dp(41) + dp(4)
        lateinit var fullTheme: AppearanceSegment
        lateinit var darkTheme: AppearanceSegment
        var activeTheme: AppearanceSegment? = null
        var themeMotion: ValueAnimator? = null

        fun cancelThemeMotion() {
            themeMotion?.removeAllListeners()
            themeMotion?.cancel()
            themeMotion = null
        }
        var displayHue = profile.hue.toFloat()
        var displaySaturation = profile.saturation / 100f
        var displayDarkLogoHue = profile.darkLogoHue.toFloat()
        var displayDarkLogoSaturation = profile.darkLogoSaturation / 100f
        val initialTransparency = profile.tintTransparency.takeIf { it >= 0 } ?: 48
        var displayTransparency = initialTransparency
        var updateSourceButtons: () -> Unit = {}
        fun updateSamples(only: Mode? = null) {
            for ((mode, choice) in samples) {
                if (only != null && mode != only) continue
                val selected = mode == profile.mode
                if (choice.group.isSelected != selected) choice.group.isSelected = selected
                val textColor = if (selected) foreground else contrast
                if (choice.caption.currentTextColor != textColor) choice.caption.setTextColor(textColor)
                val sample = profile.selectMode(mode)
                val dark = mode == Mode.DARK || sample.iconDark(systemDark)
                val plate = when (mode) {
                    Mode.DARK -> 0xff17181b.toInt()
                    Mode.CLEAR -> if (dark) 0x80322e2c.toInt() else 0x28ffffff
                    Mode.TINTED -> Color.HSVToColor((if (dark) 230 else 200) * (100 - displayTransparency) / 100,
                        floatArrayOf(displayHue, displaySaturation * if (dark) .35f else .5f,
                            if (dark) .18f else .72f))
                    else -> Color.TRANSPARENT
                }
                val glyph = when (mode) {
                    Mode.DARK -> Color.HSVToColor(floatArrayOf(displayDarkLogoHue, displayDarkLogoSaturation,
                        if (sample.iconDark(systemDark)) .92f else 1f))
                    Mode.TINTED -> Color.HSVToColor(floatArrayOf(displayHue,
                        displaySaturation * .42f, if (dark) .86f else 1f))
                    else -> 0xfff7f6f4.toInt()
                }
                choice.sample.setPlate(plate, glyph, selected)
            }
        }
        fun updateTheme(choices: List<Theme>) {
            if (choices.isEmpty()) return
            val incoming = if (choices.size == 2) darkTheme else fullTheme
            incoming.select(choices.indexOf(profile.theme).coerceAtLeast(0))
            if (activeTheme === incoming) return

            val outgoing = activeTheme?.view
            val view = incoming.view
            cancelThemeMotion()
            activeTheme = incoming
            val animate = outgoing != null && themeControls.height > 0 && themeControls.isShown &&
                ValueAnimator.areAnimatorsEnabled()
            outgoing?.isEnabled = false
            outgoing?.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            view.isEnabled = true
            view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
            if (view.visibility != View.VISIBLE && animate) {
                view.alpha = 0f
                view.scaleX = .84f
                view.scaleY = .84f
            }
            view.visibility = View.VISIBLE
            view.bringToFront()

            fun settle() {
                outgoing?.visibility = View.GONE
                outgoing?.alpha = 0f
                view.alpha = 1f
                view.scaleX = 1f
                view.scaleY = 1f
            }
            if (outgoing == null || !animate) {
                settle()
                return
            }

            val incomingAlpha = view.alpha
            val incomingScale = view.scaleX
            val outgoingAlpha = outgoing.alpha
            themeMotion = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 305L
                interpolator = android.view.animation.LinearInterpolator()
                addUpdateListener {
                    val time = it.animatedValue as Float
                    val fraction = modeTransition.getInterpolation(time)
                    view.alpha = incomingAlpha + (1f - incomingAlpha) * fraction
                    outgoing.alpha = outgoingAlpha * (1f - fraction)
                    val scale = incomingScale + (1f - incomingScale) * controlSpring.getInterpolation(time)
                    view.scaleX = scale
                    view.scaleY = scale
                }
                doOnEnd { settle() }
                start()
            }
        }

        val modes = LinearLayout(host).apply {
            isBaselineAligned = false
            setPadding(0, dp(9), 0, 0)
        }
        var displayedColor = 0f
        var displayedTheme = 0f

        fun updateLayout(entering: Boolean = false) {
            heightMotion?.removeAllListeners()
            heightMotion?.cancel()
            val choices = profile.themeChoices
            val blurVisibility = if (profile.canBlurBackdrop) View.VISIBLE else View.GONE
            if (blurButton.visibility != blurVisibility) {
                blurButton.visibility = blurVisibility
                titleLayout.marginEnd = dp(if (profile.canBlurBackdrop) 98 else 50)
                header.requestLayout()
            }
            blurButton.isSelected = profile.frostedBackdrop
            updateTheme(choices)
            val oldColor = displayedColor
            val oldTheme = displayedTheme
            val showColor = profile.hasTintControls
            val showDarkLogo = profile.mode == Mode.DARK
            val baseColorHeight = when {
                showColor -> colorHeight
                showDarkLogo -> darkLogoHeight
                else -> 0
            }
            val showBlur = profile.usesIconBlur
            if (showBlur) {
                val params = blurControls.layoutParams as FrameLayout.LayoutParams
                if (params.topMargin != baseColorHeight) {
                    params.topMargin = baseColorHeight
                    blurControls.layoutParams = params
                }
            }
            val targetColor = baseColorHeight + if (showBlur) materialRowHeight * 2 else 0
            val targetTheme = if (choices.isNotEmpty()) themeHeight else 0
            val targets = listOf(colorControls to showColor, darkLogoControls to showDarkLogo,
                blurControls to showBlur, themeControls to (targetTheme > 0))
            when {
                showColor -> colorControls.bringToFront()
                showDarkLogo -> darkLogoControls.bringToFront()
            }
            if (showBlur) blurControls.bringToFront()
            val opacity = targets.map { (view, _) -> if (entering) 0f else view.alpha }
            val scale = targets.mapIndexed { index, (view, _) -> if (opacity[index] == 0f) .76f else view.scaleX }

            fun setHeight(view: View, height: Int): Boolean {
                if (view.layoutParams.height == height) return false
                view.layoutParams.height = height
                view.forceLayout()
                return true
            }
            fun setHeights(color: Int, theme: Int) {
                val colorChanged = setHeight(colorReveal, color)
                val themeChanged = setHeight(themeControls, theme)
                if (colorChanged || themeChanged) body.requestLayout()
            }

            fun clearResizeFrame() {
                if (applyResizeFrame == null) return
                applyResizeFrame = null
                animatedTopInset = 0
                material.top = 0
                header.translationY = 0f
                modes.translationY = 0f
                colorReveal.translationY = 0f
                themeControls.translationY = 0f
                colorReveal.clipBounds = null
                themeControls.clipBounds = null
                card.resetPivot()
            }

            val reserveColor = maxOf(oldColor.roundToInt(), targetColor)
            val reserveTheme = maxOf(oldTheme.roundToInt(), targetTheme)
            val reservedHeight = body.height + reserveColor + reserveTheme -
                colorReveal.height - themeControls.height
            val bottomMargin = (card.layoutParams as? FrameLayout.LayoutParams)?.bottomMargin ?: 0
            val availableHeight = cardHost.height - cardHost.paddingBottom - bottomMargin
            val dimensionsChange = reserveColor != targetColor || reserveTheme != targetTheme ||
                oldColor != targetColor.toFloat() || oldTheme != targetTheme.toFloat()
            val transformResize = card.isLaidOut && ValueAnimator.areAnimatorsEnabled() && dimensionsChange &&
                scroll.scrollY == 0 && reservedHeight <= availableHeight

            if (transformResize) {
                // Reserve space once so only the material bounds and layer transforms
                // change on each frame. Keep the scrollable layout on compact screens.
                setHeights(reserveColor, reserveTheme)
                applyResizeFrame = {
                    val themeInset = (reserveTheme - displayedTheme).coerceAtLeast(0f)
                    val topInset = (reserveColor - displayedColor).coerceAtLeast(0f) + themeInset
                    animatedTopInset = topInset.roundToInt()
                    material.top = animatedTopInset.coerceAtMost(material.bottom)
                    header.translationY = topInset
                    modes.translationY = topInset
                    colorReveal.translationY = topInset
                    themeControls.translationY = themeInset
                    colorReveal.clipBounds = Rect(0, 0, colorReveal.width, displayedColor.roundToInt())
                    themeControls.clipBounds = Rect(0, 0, themeControls.width, displayedTheme.roundToInt())
                    card.pivotY = (card.height + topInset) / 2f
                }
            } else {
                clearResizeFrame()
            }

            fun position(time: Float) {
                val progress = modeTransition.getInterpolation(time)
                val bounce = controlSpring.getInterpolation(time)
                displayedColor = oldColor + (targetColor - oldColor) * progress
                displayedTheme = oldTheme + (targetTheme - oldTheme) * progress
                if (transformResize) applyResizeFrame?.invoke()
                else setHeights(displayedColor.roundToInt(), displayedTheme.roundToInt())
                targets.forEachIndexed { index, (view, visible) ->
                    val targetAlpha = if (visible) 1f else 0f
                    val targetScale = if (visible) 1f else .76f
                    view.alpha = opacity[index] + (targetAlpha - opacity[index]) * progress
                    val scaleProgress = if (visible && scale[index] < 1f) bounce else progress
                    val amount = scale[index] + (targetScale - scale[index]) * scaleProgress
                    view.scaleX = amount
                    view.scaleY = amount
                    view.visibility = if (visible || view.alpha > 0f) View.VISIBLE else View.INVISIBLE
                    if (index < sliderBlurLevel.size) {
                        val alpha = view.alpha
                        val level = if (root.isHardwareAccelerated && alpha > 0f && alpha < 1f) {
                            ((1f - alpha) * SLIDER_BLUR_STEPS).roundToInt()
                        } else 0
                        if (sliderBlurLevel[index] != level) {
                            val effect = if (level == 0) null else sliderBlur[level]
                                ?: GlassBlur.effect(density * 4f * level / SLIDER_BLUR_STEPS, 100)
                                    .also { sliderBlur[level] = it }
                            view.setRenderEffect(effect)
                            sliderBlurLevel[index] = level
                        }
                    }
                }
            }
            if (!card.isLaidOut || !ValueAnimator.areAnimatorsEnabled()) {
                position(1f)
                return
            }
            position(0f)
            heightMotion = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = MODE_TRANSITION_MS
                interpolator = android.view.animation.LinearInterpolator()
                addUpdateListener { position(it.animatedValue as Float) }
                doOnEnd {
                    clearResizeFrame()
                    setHeights(targetColor, targetTheme)
                }
                start()
            }
        }
        updateControlLayout = { updateLayout() }
        for (mode in listOf(Mode.STOCK, Mode.DARK, Mode.CLEAR, Mode.TINTED)) {
            val sample = AppearanceSample(host, mode)
            val caption = label(resources.text(mode.name.lowercase()), 11.5f).apply {
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            val item = LinearLayout(host).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                this.foreground = ripple(16, ColorUtils.setAlphaComponent(accent, 32))
                contentDescription = caption.text
                isFocusable = true
                setOnClickListener {
                    if (mode != profile.mode) {
                        profile = profile.selectMode(mode)
                        updateLayout()
                        updateSamples()
                        save(DesktopAppearance.MODE to mode.ordinal, DesktopAppearance.THEME to profile.theme.ordinal,
                            DesktopAppearance.FROSTED_BACKDROP to 0,
                            delay = 36L)
                    } else {
                        NativeFluxIconStyle.request(app)
                    }
                }
                addView(sample, LinearLayout.LayoutParams(dp(54), dp(54)))
                addView(caption, LinearLayout.LayoutParams(-1, dp(28)))
            }
            samples[mode] = Choice(item, caption, sample)
            modes.addView(item, LinearLayout.LayoutParams(0, -2, 1f))
        }
        body.addView(modes)

        fun segment(choices: List<Theme>, titles: List<String>): AppearanceSegment {
            val change: (Int) -> Unit = { index ->
                val theme = choices[index]
                if (choices.size == profile.themeChoices.size && theme != profile.theme) {
                    profile = profile.copy(theme = theme)
                    updateSamples()
                    save(DesktopAppearance.THEME to theme.ordinal)
                }
            }
            runCatching { native.segments?.create(host, titles, change) }.getOrNull()?.let { return it }
            val row = LinearLayout(host).apply {
                background = GradientDrawable().apply {
                    cornerRadius = dp(20).toFloat()
                    setColor(ColorUtils.setAlphaComponent(foreground, 18))
                }
                setPadding(dp(3), dp(3), dp(3), dp(3))
            }
            fun highlight(index: Int) {
                for (i in 0 until row.childCount) {
                    val cell = row.getChildAt(i)
                    cell.isSelected = i == index
                    cell.backgroundTintList = ColorStateList.valueOf(
                        if (i == index) ColorUtils.setAlphaComponent(foreground, 44) else Color.TRANSPARENT)
                }
            }
            titles.forEachIndexed { i, title ->
                row.addView(label(title, 13f).apply {
                    isFocusable = true
                    this.foreground = ripple(18, ColorUtils.setAlphaComponent(accent, 28))
                    background = GradientDrawable().apply {
                        cornerRadius = dp(18).toFloat()
                        setColor(Color.WHITE)
                    }
                    setOnClickListener {
                        change(i)
                        highlight(choices.indexOf(profile.theme))
                    }
                }, LinearLayout.LayoutParams(0, -1, 1f))
            }
            return AppearanceSegment(row, ::highlight)
        }
        val themeOrder = listOf(Theme.LIGHT, Theme.DARK, Theme.AUTO)
        fullTheme = segment(themeOrder, themeOrder.map { resources.text(it.name.lowercase()) })
        darkTheme = segment(listOf(Theme.DARK, Theme.AUTO),
            listOf(resources.text("dark_always"), resources.text("auto")))
        for (segment in listOf(fullTheme, darkTheme)) {
            segment.view.visibility = View.GONE
            themeControls.addView(segment.view, FrameLayout.LayoutParams(-1, dp(41)).apply { topMargin = dp(4) })
        }

        fun slider(title: String, range: Int, value: Int, key: String, manualColor: Boolean = true,
            controls: LinearLayout = colorControls, change: (Int) -> Unit): ColorSlider {
            val input = native.seek.newInstance(host) as View
            input.contentDescription = resources.text(title)
            input.alpha = .01f
            native.max.invoke(input, range)
            native.progress.invoke(input, value)
            val track = AppearanceSpectrum(host, range).apply {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                moveTo(value)
            }
            var dragging = false
            var moved = false
            var downX = 0f
            val slop = ViewConfiguration.get(host).scaledTouchSlop
            var dirty = false
            var changedSource = false
            fun saveSliderValue(value: Int) {
                if (changedSource) save(DesktopAppearance.COLOR_SOURCE to ColorSource.MANUAL.ordinal, key to value)
                else save(key to value)
                changedSource = false
            }
            fun finishDrag() {
                if (dirty) saveSliderValue(track.position)
                dirty = false
            }
            val callback = Proxy.newProxyInstance(native.listenerType.classLoader, arrayOf(native.listenerType)) { proxy, method, args ->
                when {
                    method.name == "hashCode" -> System.identityHashCode(proxy)
                    method.name == "equals" -> proxy === args?.getOrNull(0)
                    method.name == "toString" -> "CPI appearance slider listener"
                    method == native.progressCallback && args?.getOrNull(2) != false -> {
                        val next = (args?.get(1) as Int).coerceIn(0, range)
                        if (next != track.position) {
                            if (manualColor && profile.colorSource != ColorSource.MANUAL) {
                                profile = profile.copy(colorSource = ColorSource.MANUAL)
                                changedSource = true
                                updateSourceButtons()
                            }
                            change(next)
                            track.moveTo(next, animate = !dragging || !moved)
                            if (dragging) dirty = true else saveSliderValue(next)
                        }
                        null
                    }
                    else -> null
                }
            }
            native.listener.invoke(input, callback)
            input.setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        dragging = true
                        moved = false
                        downX = event.x
                    }
                    MotionEvent.ACTION_MOVE -> if (!moved && abs(event.x - downX) > slop) {
                        moved = true
                        track.moveTo(track.position)
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        input.post {
                            dragging = false
                            finishDrag()
                        }
                    }
                }
                false
            }
            val holder = FrameLayout(host).also(horizontalControls::add)
            holder.addView(input, FrameLayout.LayoutParams(-1, -1))
            holder.addView(track, FrameLayout.LayoutParams(-1, -1))
            holder.addOnLayoutChangeListener { _, l, _, r, _, oldL, _, oldR, _ ->
                if (r - l != oldR - oldL) input.doOnLayout {
                    val start = runCatching { (native.start?.invoke(input) as? Number)?.toFloat() }.getOrNull()
                    val length = runCatching { (native.length?.invoke(input) as? Number)?.toFloat() }.getOrNull()
                    if (start != null && length != null) track.setInputBounds(start, length)
                }
            }
            controls.addView(holder, LinearLayout.LayoutParams(-1, dp(36)))
            return ColorSlider(input, track)
        }
        lateinit var saturation: ColorSlider
        lateinit var transparency: ColorSlider
        fun saturationColor(strength: Float) = Color.HSVToColor(floatArrayOf(displayHue, strength, 1f))
        fun updateTracks() {
            saturation.track.setHandle(saturationColor(displaySaturation))
            saturation.track.setColors(intArrayOf(Color.WHITE, saturationColor(1f)))
            val tint = saturationColor(displaySaturation)
            transparency.track.setColors(intArrayOf(tint, ColorUtils.setAlphaComponent(tint, 0)))
            transparency.track.setHandle(ColorUtils.setAlphaComponent(tint, 255 * (100 - displayTransparency) / 100))
        }
        var tintUpdatePending = false
        fun updateTintOnFrame() {
            if (tintUpdatePending) return
            tintUpdatePending = true
            card.postOnAnimation {
                tintUpdatePending = false
                updateTracks()
                updateSamples(Mode.TINTED)
            }
        }
        val hue = slider("hue", 360, profile.hue, DesktopAppearance.HUE) {
            profile = profile.copy(hue = it)
        }
        hue.track.onPositionDrawn = {
            displayHue = hue.track.displayedPosition
            updateTintOnFrame()
        }
        val spectrum = intArrayOf(Color.RED, Color.YELLOW, Color.GREEN, Color.CYAN, Color.BLUE, Color.MAGENTA, Color.RED)
        hue.track.setColors(spectrum)
        saturation = slider("saturation", 100, profile.saturation, DesktopAppearance.SATURATION) {
            profile = profile.copy(saturation = it)
        }
        saturation.track.onPositionDrawn = {
            displaySaturation = saturation.track.displayedPosition / 100f
            updateTintOnFrame()
        }
        colorControls.addView(label(resources.text("tint_transparency"), 11f),
            LinearLayout.LayoutParams(-1, dp(18)))
        transparency = slider("tint_transparency", 100, initialTransparency,
            DesktopAppearance.TINT_TRANSPARENCY, manualColor = false) { profile = profile.copy(tintTransparency = it) }
        transparency.track.onPositionDrawn = {
            displayTransparency = transparency.track.displayedPosition.roundToInt().coerceIn(0, 100)
            updateTintOnFrame()
        }
        updateTracks()
        colorReveal.addView(colorControls, FrameLayout.LayoutParams(-1, colorHeight - dp(5)).apply { topMargin = dp(5) })
        body.addView(colorReveal, LinearLayout.LayoutParams(-1, 0))
        darkLogoControls.addView(label(resources.text("dark_logo_color"), 11f),
            LinearLayout.LayoutParams(-1, dp(18)))
        val logoHue = slider("hue", 360, profile.darkLogoHue,
            DesktopAppearance.DARK_LOGO_HUE, manualColor = false, controls = darkLogoControls) {
            profile = profile.copy(darkLogoHue = it)
        }
        val logoSaturation = slider("saturation", 100, profile.darkLogoSaturation,
            DesktopAppearance.DARK_LOGO_SATURATION, manualColor = false, controls = darkLogoControls) {
            profile = profile.copy(darkLogoSaturation = it)
        }
        fun updateLogoTracks() {
            displayDarkLogoHue = logoHue.track.displayedPosition
            displayDarkLogoSaturation = logoSaturation.track.displayedPosition / 100f
            val tint = Color.HSVToColor(floatArrayOf(displayDarkLogoHue, displayDarkLogoSaturation, 1f))
            logoHue.track.setHandle(tint)
            logoSaturation.track.setHandle(tint)
            logoSaturation.track.setColors(intArrayOf(Color.WHITE,
                Color.HSVToColor(floatArrayOf(displayDarkLogoHue, 1f, 1f))))
            updateSamples(Mode.DARK)
        }
        logoHue.track.setColors(spectrum)
        logoHue.track.onPositionDrawn = ::updateLogoTracks
        logoSaturation.track.onPositionDrawn = ::updateLogoTracks
        updateLogoTracks()
        colorReveal.addView(darkLogoControls, FrameLayout.LayoutParams(-1, darkLogoHeight - dp(5)).apply {
            topMargin = dp(5)
        })
        fun materialSlider(controls: LinearLayout, titleKey: String, max: Int, value: Int,
            key: String, change: (Int) -> Unit) {
            val title = resources.text(titleKey)
            controls.addView(label(title, 11f), LinearLayout.LayoutParams(-1, dp(18)))
            val input = native.seek.newInstance(host) as View
            input.contentDescription = title
            native.max.invoke(input, max)
            native.progress.invoke(input, value.coerceIn(0, max))
            val callback = Proxy.newProxyInstance(native.listenerType.classLoader, arrayOf(native.listenerType)) { proxy, method, args ->
                when {
                    method.name == "hashCode" -> System.identityHashCode(proxy)
                    method.name == "equals" -> proxy === args?.getOrNull(0)
                    method.name == "toString" -> "CPI material slider listener"
                    method == native.progressCallback && args?.getOrNull(2) != false -> {
                        val next = (args?.get(1) as Int).coerceIn(0, max)
                        change(next)
                        save(key to next)
                        null
                    }
                    else -> null
                }
            }
            native.listener.invoke(input, callback)
            controls.addView(input, LinearLayout.LayoutParams(-1, dp(34)))
            horizontalControls.add(input)
        }
        materialSlider(darkLogoControls, "dark_backdrop_transparency", 100,
            profile.darkBackdropTransparency, DesktopAppearance.DARK_BACKDROP_TRANSPARENCY) {
            profile = profile.copy(darkBackdropTransparency = it)
        }
        val iconBlurRadius = profile.blurRadius.takeIf { it >= 0 }
            ?: stored.getInt(Keys.KEY_BLUR_RADIUS, SettingsDefaults.integer(Keys.KEY_BLUR_RADIUS))
        val iconBlurTransparency = profile.blurTransparency.takeIf { it >= 0 }
            ?: (100 - GlassEngineSettings.optics(stored, GlassEngineSettings.ICONS).blur.opacity)
        materialSlider(blurControls, "icon_blur_radius", 50, iconBlurRadius, DesktopAppearance.BLUR_RADIUS) {
            profile = profile.copy(blurRadius = it)
        }
        materialSlider(blurControls, "icon_blur_transparency", 100, iconBlurTransparency, DesktopAppearance.BLUR_TRANSPARENCY) {
            profile = profile.copy(blurTransparency = it)
        }
        colorReveal.addView(blurControls, FrameLayout.LayoutParams(-1, materialRowHeight * 2))
        body.addView(themeControls, LinearLayout.LayoutParams(-1, 0))

        fun showColor(hueValue: Int, saturationValue: Int) {
            hue.track.moveTo(hueValue, animate = true)
            saturation.track.moveTo(saturationValue, animate = true)
            native.progress.invoke(hue.input, hueValue)
            native.progress.invoke(saturation.input, saturationValue)
        }
        fun selectColorSource(source: ColorSource, tone: IconPalette.WallpaperTone?) {
            val selectedHue = tone?.hue ?: profile.hue
            val selectedSaturation = tone?.saturation ?: if (source == ColorSource.MONOCHROME) 0 else profile.saturation
            profile = profile.copy(colorSource = source, hue = selectedHue, saturation = selectedSaturation)
            showColor(selectedHue, selectedSaturation)
            updateSourceButtons()
            save(DesktopAppearance.COLOR_SOURCE to source.ordinal,
                DesktopAppearance.HUE to selectedHue, DesktopAppearance.SATURATION to selectedSaturation)
        }
        val monochrome = appearanceButton(resources.icon("ic_desktop_monochrome"), "monochrome", filled = false) {
            selectColorSource(ColorSource.MONOCHROME, null)
        }
        val followWallpaper = appearanceButton(COUIIcons.Image.asLauncherGlyph(host), "wallpaper_colors", filled = false) {
            selectColorSource(ColorSource.WALLPAPER, wallpaperTone)
        }
        updateSourceButtons = {
            monochrome.isSelected = profile.colorSource == ColorSource.MONOCHROME
            followWallpaper.isSelected = profile.colorSource == ColorSource.WALLPAPER
        }
        updateSourceButtons()
        fun openPicker(image: Bitmap) {
            val closeAppearance = backAction
            lateinit var picker: DesktopWallpaperColorPicker
            fun transitionPicker(open: Boolean) {
                pickerMotion?.removeAllListeners()
                pickerMotion?.cancel()
                val initial = picker.alpha
                val target = if (open) 1f else 0f
                fun position(alpha: Float) {
                    picker.alpha = alpha
                    card.alpha = 1f - alpha
                }
                fun finish() {
                    if (open) {
                        card.visibility = View.INVISIBLE
                    } else {
                        root.removeView(picker)
                        pickerActive = false
                        backAction = closeAppearance
                    }
                }
                if (initial == target || !ValueAnimator.areAnimatorsEnabled()) {
                    position(target)
                    finish()
                    return
                }
                pickerMotion = ValueAnimator.ofFloat(initial, target).apply {
                    duration = 290L
                    interpolator = modeTransition
                    addUpdateListener { position(it.animatedValue as Float) }
                    doOnEnd { finish() }
                    start()
                }
            }
            fun hidePicker() {
                if (!picker.isEnabled) return
                picker.isEnabled = false
                card.visibility = View.VISIBLE
                transitionPicker(false)
            }
            picker = DesktopWallpaperColorPicker(host, image,
                resources.text("pick_color")) { color ->
                val hsv = FloatArray(3)
                Color.colorToHSV(color, hsv)
                val pickedHue = if (hsv[1] == 0f) profile.hue else hsv[0].roundToInt().coerceIn(0, 360)
                val pickedSaturation = (hsv[1] * 100f).roundToInt()
                profile = profile.selectMode(Mode.TINTED).copy(
                    hue = pickedHue, saturation = pickedSaturation, colorSource = ColorSource.MANUAL,
                )
                showColor(pickedHue, pickedSaturation)
                updateSourceButtons()
                updateTracks()
                updateSamples()
                updateLayout()
                save(DesktopAppearance.MODE to profile.mode.ordinal, DesktopAppearance.THEME to profile.theme.ordinal,
                    DesktopAppearance.FROSTED_BACKDROP to if (profile.frostedBackdrop) 1 else 0,
                    DesktopAppearance.COLOR_SOURCE to ColorSource.MANUAL.ordinal,
                    DesktopAppearance.HUE to pickedHue, DesktopAppearance.SATURATION to pickedSaturation)
                hidePicker()
            }
            pickerActive = true
            picker.alpha = 0f
            backAction = ::hidePicker
            root.addView(picker, FrameLayout.LayoutParams(-1, -1))
            transitionPicker(true)
        }

        val pickerButton = appearanceButton(resources.icon("ic_wallpaper_sample"),
            "pick_color", filled = false) {
            if (pickerActive || loadingPickerWallpaper || closing) return@appearanceButton
            val image = wallpaper?.takeUnless { it.isRecycled }
            if (image != null) {
                openPicker(image)
            } else {
                loadingPickerWallpaper = true
                wallpapers.execute {
                    val captured = runCatching { WallpaperHelper.getPickerWallpaper(app) }.getOrNull()
                    handler.post {
                        loadingPickerWallpaper = false
                        if (!dialog.isShowing || closing || !profile.hasTintControls) return@post
                        if (captured == null) {
                            Toast.makeText(host, resources.text("wallpaper_unavailable"),
                                Toast.LENGTH_SHORT).show()
                        } else {
                            wallpaper = captured
                            openPicker(captured)
                        }
                    }
                }
            }
        }
        val colorActions = LinearLayout(host).apply {
            clipChildren = false
            clipToPadding = false
            gravity = Gravity.CENTER
            for ((index, control) in listOf(monochrome, followWallpaper, pickerButton).withIndex()) {
                addView(control, LinearLayout.LayoutParams(dp(44), dp(44)).apply {
                    if (index > 0) marginStart = dp(12)
                })
            }
        }
        colorControls.addView(colorActions, LinearLayout.LayoutParams(-1, dp(54)))
        updateLayout()
        updateSamples()
        scroll.addView(body)
        scroll.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            scroll.clipChildren = body.height > scroll.height
        }
        card.addView(material, FrameLayout.LayoutParams(-1, -1))
        card.addView(scroll, FrameLayout.LayoutParams(-1, -2))
        cardHost.addView(card, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            leftMargin = dp(6)
            rightMargin = dp(6)
            bottomMargin = dp(8)
        })
        root.addView(cardHost, FrameLayout.LayoutParams(-1, -1))
        var motion: ValueAnimator? = null
        var swiping = false
        var lowered = false
        var dragOrigin = 0f
        val lowerOffset = dp(46).toFloat()
        val settlePosition = SpringAnimation(FloatValueHolder()).apply {
            spring = SpringForce(0f).apply {
                stiffness = 255f
                dampingRatio = .81f
            }
            minimumVisibleChange = .5f
            addUpdateListener { _, position, _ -> card.translationY = position }
        }
        lateinit var cardMotion: ColorOsDialogButtonMotion
        cardMotion = ColorOsDialogButtonMotion(density, dragRatio = .11f, onFrame = {
            if (!closing) {
                val params = card.layoutParams as FrameLayout.LayoutParams
                val room = minOf(params.leftMargin, params.rightMargin).toFloat()
                val scaleX = cardMotion.scaleX.coerceAtMost(1f + room / card.width.coerceAtLeast(1))
                val expansion = (card.width * (scaleX - 1f) / 2f).coerceAtLeast(0f)
                val travel = (room - expansion).coerceAtLeast(0f)
                card.translationX = cardMotion.translationX.coerceIn(-travel, travel)
                card.scaleX = scaleX
                card.scaleY = cardMotion.scaleY
            }
        })
        fun cancelMotion() {
            motion?.removeAllListeners()
            motion?.cancel()
        }
        fun hiddenOffset() = (card.height + (card.layoutParams as FrameLayout.LayoutParams).bottomMargin).toFloat()
        fun moveCard(open: Boolean) {
            cancelMotion()
            settlePosition.cancel()
            if (!open) cardMotion.dispose()
            val target = if (open) 0f else hiddenOffset()
            if (!ValueAnimator.areAnimatorsEnabled() || !card.isLaidOut) {
                card.translationX = 0f
                card.translationY = target
                if (!open) dialog.dismiss()
                return
            }
            val startX = card.translationX
            val startY = card.translationY
            val startScaleX = card.scaleX
            val startScaleY = card.scaleY
            motion = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = if (open) 465L else 390L
                interpolator = if (open) enter else exit
                addUpdateListener {
                    val fraction = it.animatedValue as Float
                    card.translationX = startX * (1f - fraction)
                    card.translationY = startY + (target - startY) * fraction
                    card.scaleX = startScaleX + (1f - startScaleX) * fraction
                    card.scaleY = startScaleY + (1f - startScaleY) * fraction
                }
                doOnEnd { if (!open) dialog.dismiss() }
                start()
            }
        }
        backAction = {
            if (!closing) {
                closing = true
                moveCard(false)
            }
        }
        pull = { delta, vertical ->
            if (!closing) {
                val animated = ValueAnimator.areAnimatorsEnabled()
                if (!swiping) {
                    cancelMotion()
                    settlePosition.cancel()
                    dragOrigin = card.translationY
                    if (animated) cardMotion.begin()
                    swiping = true
                }
                if (vertical) {
                    val position = dragOrigin + delta.y
                    val limit = dp(16).toFloat()
                    card.translationY = when {
                        position < 0f -> position * limit / (limit * 3f - position)
                        position > lowerOffset -> lowerOffset +
                            (position - lowerOffset) * limit / (limit * 2f + position - lowerOffset)
                        else -> position
                    }
                }
                if (animated) cardMotion.drag(delta, IntSize(card.width, card.height))
            }
        }
        release = { distance, velocity ->
            if (swiping && !closing) {
                val swipeToClose = distance != null &&
                    (distance >= dp(if (lowered) 69 else 112) ||
                        distance >= dp(24) && velocity.y >= dp(930))
                if (swipeToClose) {
                    backAction()
                } else {
                    if (distance != null) {
                        if (distance >= dp(18)) lowered = true
                        if (distance <= -dp(14)) lowered = false
                    }
                    val target = if (lowered) lowerOffset else 0f
                    if (ValueAnimator.areAnimatorsEnabled()) {
                        cardMotion.release(IntSize(card.width, card.height), velocity)
                        val speed = if (distance == null) 0f else velocity.y.coerceIn(-dp(240).toFloat(), dp(240).toFloat())
                        settlePosition.setStartValue(card.translationY).setStartVelocity(speed)
                            .animateToFinalPosition(target)
                    } else card.translationY = target
                }
            }
            swiping = false
        }
        root.setOnClickListener { backAction() }
        root.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        dialog.setContentView(root)
        val window = requireNotNull(dialog.window)
        window.setWindowAnimations(0)
        window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        window.clearFlags(FLAG_BLUR_BEHIND or FLAG_DIM_BEHIND)
        window.setDimAmount(0f)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.addFlags(FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        window.clearFlags(FLAG_TRANSLUCENT_STATUS)
        @Suppress("DEPRECATION")
        window.statusBarColor = Color.TRANSPARENT
        @Suppress("DEPRECATION")
        window.isStatusBarContrastEnforced = false
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.displayCutout())
            val left = bars.left + dp(6)
            val right = bars.right + dp(6)
            if (cardHost.paddingBottom != bars.bottom) cardHost.setPadding(0, 0, 0, bars.bottom)
            val params = card.layoutParams as FrameLayout.LayoutParams
            if (params.leftMargin != left || params.rightMargin != right) {
                params.setMargins(left, params.topMargin, right, params.bottomMargin)
                card.layoutParams = params
            }
            insets
        }
        val hostDecor = host.window.decorView
        val detach = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) { dialog.dismiss() }
        }
        val lifecycle = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) { if (activity === host) dialog.dismiss() }
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        }
        var removeStateListener: (() -> Unit)? = null
        dialog.setOnDismissListener {
            removeStateListener?.invoke()
            host.application.unregisterActivityLifecycleCallbacks(lifecycle)
            hostDecor.removeOnAttachStateChangeListener(detach)
            cancelMotion()
            settlePosition.cancel()
            cardMotion.dispose()
            cancelThemeMotion()
            pickerMotion?.removeAllListeners()
            pickerMotion?.cancel()
            heightMotion?.removeAllListeners()
            heightMotion?.cancel()
            colorControls.setRenderEffect(null)
            darkLogoControls.setRenderEffect(null)
            blurControls.setRenderEffect(null)
            handler.removeCallbacks(flush)
            flush.run()
        }
        dialog.show()
        host.application.registerActivityLifecycleCallbacks(lifecycle)
        hostDecor.addOnAttachStateChangeListener(detach)
        runCatching {
            val manager = XposedHelpers.callMethod(host, "getStateManager") ?: return@runCatching
            val type = host.classLoader.loadClass("com.android.launcher3.statemanager.StateManager\$StateListener")
            val state = host.classLoader.loadClass("com.android.launcher3.LauncherState")
            val normal = XposedHelpers.getStaticObjectField(state, "NORMAL")
            val listener = Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { proxy, method, args ->
                when (method.name) {
                    "hashCode" -> System.identityHashCode(proxy)
                    "equals" -> proxy === args?.getOrNull(0)
                    "toString" -> "CPI appearance launcher state listener"
                    "onStateTransitionStart" -> {
                        if (args?.firstOrNull() !== normal) root.post { dialog.dismiss() }
                        null
                    }
                    else -> null
                }
            }
            XposedHelpers.callMethod(manager, "addStateListener", listener)
            removeStateListener = { runCatching { XposedHelpers.callMethod(manager, "removeStateListener", listener) } }
        }.onFailure { GlassLogger.limited("DesktopAppearance", "stateListener") { "Launcher state listener unavailable: $it" } }
        window.clearFlags(FLAG_BLUR_BEHIND or FLAG_DIM_BEHIND)
        window.setLayout(-1, -1)
        ViewCompat.requestApplyInsets(root)
        card.doOnPreDraw {
            if (!closing) {
                card.translationY = hiddenOffset()
                moveCard(true)
                updateLayout(entering = true)
            }
        }
        previewIcons.execute {
            val icon = AppearanceWeather.load(app)
            if (icon != null) {
                icon.source.prepareToDraw()
                icon.glyph.prepareToDraw()
                handler.post { if (dialog.isShowing) samples.values.forEach { it.sample.setWeather(icon) } }
            }
        }
        wallpapers.execute {
            val tone = IconPalette.wallpaperTone(app)
            handler.post {
                if (!dialog.isShowing) return@post
                wallpaperTone = tone
                if (profile.colorSource == ColorSource.WALLPAPER && tone != null) {
                    profile = profile.copy(hue = tone.hue, saturation = tone.saturation)
                    showColor(tone.hue, tone.saturation)
                }
            }
        }
        GlassLogger.i("DesktopAppearance", "Opened bottom-aligned classic COUI appearance panel")
        return dialog
    }

    private data class Choice(val group: LinearLayout, val caption: TextView, val sample: AppearanceSample)
    private data class ColorSlider(val input: View, val track: AppearanceSpectrum)
}
