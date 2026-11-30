package com.cosmod.launcherglass.xposed

import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.ViewTreeObserver
import android.view.animation.PathInterpolator
import android.widget.ProgressBar
import android.widget.SeekBar
import androidx.core.view.doOnLayout
import com.cosmod.launcherglass.ui.DesktopAppearance.Mode
import com.cosmod.launcherglass.util.DarkIconPlate
import com.cosmod.launcherglass.util.PreviewIcons
import java.lang.reflect.Proxy

internal class AppearanceViewFactory(type: Class<*>, private val attribute: String, private val style: String) {
    private val constructor = type.constructors.firstOrNull { it.parameterTypes.contentEquals(arrayOf(Context::class.java)) }
        ?: type.constructors.firstOrNull {
            it.parameterTypes.contentEquals(arrayOf(Context::class.java, AttributeSet::class.java))
        }
        ?: type.getConstructor(Context::class.java, AttributeSet::class.java, Integer.TYPE, Integer.TYPE)

    fun create(context: Context): View = when (constructor.parameterCount) {
        1 -> constructor.newInstance(context) as View
        2 -> constructor.newInstance(context, null) as View
        else -> {
            val attr = context.resources.getIdentifier(attribute, "attr", context.packageName)
            val styleRes = context.resources.getIdentifier(style, "style", context.packageName)
            constructor.newInstance(context, null, attr, styleRes) as View
        }
    }
}

private fun View.observeAppearanceFrame(update: () -> Unit) {
    val observer = ViewTreeObserver.OnPreDrawListener {
        if (isShown && isEnabled) update()
        true
    }
    addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) = view.viewTreeObserver.addOnPreDrawListener(observer)
        override fun onViewDetachedFromWindow(view: View) = view.viewTreeObserver.removeOnPreDrawListener(observer)
    })
    if (isAttachedToWindow) viewTreeObserver.addOnPreDrawListener(observer)
}

internal class AppearanceSeekContract(private val type: Class<*>) {
    private val factory = AppearanceViewFactory(type, "couiSeekBarStyle", "COUISeekBar")
    private val start = type.methods.firstOrNull { it.name == "getProgressStart" && it.parameterCount == 0 }
    private val length = type.methods.firstOrNull { it.name == "getSeekBarLength" && it.parameterCount == 0 }
    private val listenerSetters = type.declaredMethods.filter {
        it.name == "setOnSeekBarChangeListener" && it.parameterTypes.singleOrNull()?.isInterface == true
    }
    private fun progressCallback(setter: java.lang.reflect.Method) = setter.parameterTypes.single().methods.singleOrNull {
        val args = it.parameterTypes
        args.size == 2 && args[0].isAssignableFrom(type) && args[1] == Integer.TYPE && it.returnType == Void.TYPE
    }
    internal val listener = listenerSetters.firstOrNull { progressCallback(it) != null } ?: listenerSetters.firstOrNull()
    internal val callback = listener?.let(::progressCallback)

    fun create(context: Context): AppearanceSeek {
        val view = factory.create(context) as ProgressBar
        return AppearanceSeek(view, { track ->
            val left = (start?.invoke(view) as? Number)?.toFloat()
            val width = (length?.invoke(view) as? Number)?.toFloat()
            if (left != null && width != null) track.setInputBounds(left, width)
        }) { onChange ->
            // Recent launchers inline and strip the listeners. Assigning their marker
            // interface can crash on touch, so read the progress of the actual COUI View.
            if (listener == null || callback == null) {
                view.observeAppearanceFrame { onChange(view.progress) }
            } else {
                val listenerType = listener.parameterTypes.single()
                listener.invoke(view, Proxy.newProxyInstance(listenerType.classLoader, arrayOf(listenerType)) { proxy, method, args ->
                    when (method.name) {
                        "hashCode" -> System.identityHashCode(proxy)
                        "equals" -> proxy === args?.getOrNull(0)
                        "toString" -> "CPI appearance seek listener"
                        else -> {
                            if (method == callback) onChange(args?.getOrNull(1) as Int)
                            null
                        }
                    }
                })
            }
        }
    }
}

internal class AppearanceSeek(
    val view: ProgressBar,
    val syncTrackBounds: (AppearanceSpectrum) -> Unit,
    private val observeProgress: ((Int) -> Unit) -> Unit,
) {
    private var lastProgress = view.progress
    private var updating = false

    fun setProgress(value: Int) {
        updating = true
        try {
            view.progress = value
            lastProgress = view.progress
        } finally {
            updating = false
        }
    }

    fun onProgressChanged(onChange: (Int) -> Unit) {
        observeProgress {
            if (!updating && lastProgress != it) {
                lastProgress = it
                onChange(it)
            }
        }
    }

    companion object {
        fun platform(context: Context): AppearanceSeek {
            val view = SeekBar(context)
            return AppearanceSeek(view, {}) { onChange ->
                view.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onStartTrackingTouch(seekBar: SeekBar) = Unit
                    override fun onStopTrackingTouch(seekBar: SeekBar) = Unit
                    override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                        if (fromUser) onChange(progress)
                    }
                })
            }
        }
    }
}

internal class AppearanceSegmentContract(loader: ClassLoader) {
    private val type = loader.loadClass("com.coui.appcompat.segmentbutton.COUISegmentButtonLayout")
    private val factory = AppearanceViewFactory(type, "couiSegmentButtonStyle", "SegmentButton")
    private val labels = type.getMethod("setSegmentButtons", Array<String>::class.java)
    private val select = type.getMethod("selectSegmentAt", Int::class.javaPrimitiveType)
    private val getSelected = type.getMethod("getSelectedSegmentPosition")
    private val material = type.methods.firstOrNull { it.name == "setMaterialEffectEnabled" && it.parameterCount == 1 }
    private val drawMaterial = type.methods.firstOrNull { it.name == "setIsDrawMaterialEffect" && it.parameterCount == 1 }
    private val innerStroke = type.methods.firstOrNull { it.name == "setInnerShadowStrokeEnabled" && it.parameterCount == 1 }
    fun create(context: Context, options: List<String>, onSelect: (Int) -> Unit): AppearanceSegment {
        val view = factory.create(context)
        labels.invoke(view, options.toTypedArray() as Any)
        // Within the already blurred sheet, COUI draws its own edges and
        // spotlight without an additional compositor blur surface.
        runCatching {
            material?.invoke(view, true)
            drawMaterial?.invoke(view, true)
            innerStroke?.invoke(view, true)
        }
        // The launcher inlines its listener with a concrete cast. Observe the native
        // selection instead, preserving the segment's own drag and spring behavior.
        var previous = -1
        view.observeAppearanceFrame {
            val selected = getSelected.invoke(view) as Int
            if (selected != previous && selected in options.indices) {
                previous = selected
                onSelect(selected)
            }
        }
        return AppearanceSegment(view) { index ->
            previous = index
            view.doOnLayout { if (getSelected.invoke(view) != index) select.invoke(view, index) }
        }
    }
}

internal class AppearanceSegment(val view: View, val select: (Int) -> Unit)

internal class AppearanceSample(context: Context, private val mode: Mode) : View(context) {
    init {
        isForceDarkAllowed = false
    }

    private var weather: AppearanceWeather? = null
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val bounds = RectF()
    private val iconBounds = RectF()
    private val mask = android.graphics.Path()
    private var plate = Color.TRANSPARENT
    private var glyph = Color.WHITE
    private var selected = false
    private var sheen: LinearGradient? = null
    private var rim: LinearGradient? = null
    private var darkGradient: LinearGradient? = null
    private var logoFilter = shadedIconGlyph(glyph, .28f)

    fun setWeather(icon: AppearanceWeather) {
        weather = icon
        invalidate()
    }

    fun setPlate(plate: Int, glyph: Int, selected: Boolean) {
        if (this.plate == plate && this.glyph == glyph && this.selected == selected) return
        if (this.glyph != glyph) logoFilter = shadedIconGlyph(glyph, .28f)
        val opacityChanged = Color.alpha(this.plate) != Color.alpha(plate)
        this.plate = plate
        this.glyph = glyph
        this.selected = selected
        if (opacityChanged) updateDarkGradient()
        invalidate()
    }

    private fun updateDarkGradient() {
        if (mode == Mode.DARK && !bounds.isEmpty && Color.alpha(plate) > 0) {
            darkGradient = LinearGradient(0f, bounds.top, 0f, bounds.bottom,
                DarkIconPlate.gradient(Color.alpha(plate)), null, Shader.TileMode.CLAMP)
        } else darkGradient = null
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val inset = density
        bounds.set(inset, inset, w - inset, h - inset)
        iconBounds.set(bounds)
        iconBounds.inset(density * 1.5f, density * 1.5f)
        NativeIconAppearance.iconOutline(context, mask, bounds)
        updateDarkGradient()
        if (h > 0) {
            sheen = LinearGradient(0f, 0f, w * .65f, h.toFloat(),
                intArrayOf(0x25ffffff, 0x00ffffff, 0x0dffffff), null, Shader.TileMode.CLAMP)
            rim = LinearGradient(0f, 0f, w * .5f, h.toFloat(),
                intArrayOf(0x9affffff.toInt(), 0x16ffffff, 0x69ffffff), null, Shader.TileMode.CLAMP)
        }
    }

    override fun onDraw(canvas: Canvas) {
        val stock = mode == Mode.STOCK
        paint.style = Paint.Style.FILL
        val gradient = darkGradient
        if (gradient != null) {
            paint.color = Color.WHITE
            paint.shader = gradient
            canvas.drawPath(mask, paint)
            paint.shader = null
        } else if (!stock && mode != Mode.DARK && Color.alpha(plate) > 0) {
            paint.color = plate
            canvas.drawPath(mask, paint)
            paint.shader = sheen
            paint.alpha = 255
            canvas.drawPath(mask, paint)
            paint.shader = null
        }
        val image = if (stock) weather?.source else weather?.glyph
        if (image != null) {
            paint.alpha = 255
            paint.colorFilter = if (stock) null else logoFilter
            val layer = canvas.save()
            canvas.clipPath(mask)
            canvas.drawBitmap(image, null, if (stock) bounds else iconBounds, paint)
            canvas.restoreToCount(layer)
            paint.colorFilter = null
        }
        if (selected || (!stock && mode != Mode.DARK && Color.alpha(plate) > 0)) {
            paint.color = Color.WHITE
            paint.shader = if (selected) null else rim
            paint.strokeWidth = density * if (selected) 1.1f else .6f
            paint.style = Paint.Style.STROKE
            canvas.drawPath(mask, paint)
            paint.shader = null
        }
    }
}

/** Load Weather's package resource directly so the currently applied icon pack cannot tint the sample. */
internal class AppearanceWeather(val source: Bitmap, val glyph: Bitmap) {
    companion object {
        fun load(context: Context): AppearanceWeather? {
            val manager = context.packageManager
            for (name in listOf("net.oneplus.weather", "com.coloros.weather2", "com.oplus.weather")) {
                val icon = runCatching {
                    val app = manager.getApplicationInfo(name, 0)
                    val resources = manager.getResourcesForApplication(app)
                    val classicId = resources.getIdentifier("ic_launcher_weather", "drawable", name)
                    if (classicId != 0) {
                        val source = Bitmap.createBitmap(144, 144, Bitmap.Config.ARGB_8888)
                        resources.getDrawable(classicId, null).apply {
                            setBounds(0, 0, source.width, source.height)
                            draw(Canvas(source))
                        }
                        val pixels = IntArray(source.width * source.height)
                        source.getPixels(pixels, 0, source.width, 0, 0, source.width, source.height)
                        val matte = ClassicIconMatte.bounds(pixels, source.width)
                            ?.let { ClassicIconMatte.extract(pixels, source.width, it) } ?: pixels
                        // The ColorOS weather tile also has a blue glow outside the cloud.
                        for (i in matte.indices) {
                            val p = pixels[i]
                            val blue = (Color.blue(p) - Color.red(p) - 14).coerceIn(0, 54)
                            matte[i] = (matte[i] and 0xffffff) or ((Color.alpha(matte[i]) * (54 - blue) / 54) shl 24)
                        }
                        AppearanceWeather(source, Bitmap.createBitmap(matte, source.width, source.height,
                            Bitmap.Config.ARGB_8888))
                    } else {
                        val launch = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(name)
                        val activity = manager.resolveActivity(launch, 0)?.activityInfo
                        val resourceId = activity?.iconResource?.takeIf { it != 0 } ?: app.icon
                        PreviewIcons.fromDrawable(resources.getDrawable(resourceId, null))?.let {
                            AppearanceWeather(it.source, it.layers.glyphBitmap)
                        }
                    }
                }.getOrNull()
                if (icon != null) return icon
            }
            return null
        }
    }
}

internal class AppearanceSpectrum(context: Context, private val range: Int) : View(context) {
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cursorHsv = floatArrayOf(0f, 1f, 1f)
    private var colors = intArrayOf(Color.BLACK, Color.WHITE)
    private var gradient: LinearGradient? = null
    private var handle: Int? = null
    private var start = 0f
    private var end = 0f
    private var inputStart = Float.NaN
    private var inputLength = 0f
    var position = 0
        private set
    var displayedPosition = 0f
        private set
    var onPositionDrawn: (() -> Unit)? = null
    private var motion: ValueAnimator? = null

    fun moveTo(value: Int, animate: Boolean = false) {
        if (position == value && (animate || displayedPosition == value.toFloat())) return
        position = value
        motion?.cancel()
        fun show(progress: Float) {
            displayedPosition = progress
            invalidate()
            onPositionDrawn?.invoke()
        }
        if (!animate || !isAttachedToWindow || !ValueAnimator.areAnimatorsEnabled()) {
            show(value.toFloat())
            return
        }
        motion = ValueAnimator.ofFloat(displayedPosition, value.toFloat()).apply {
            duration = 190L
            interpolator = PathInterpolator(.2f, .65f, .3f, 1f)
            addUpdateListener { show(it.animatedValue as Float) }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        motion?.cancel()
        displayedPosition = position.toFloat()
        super.onDetachedFromWindow()
    }

    fun setColors(value: IntArray) {
        if (colors.contentEquals(value)) return
        colors = value
        updateGradient()
    }

    fun setHandle(color: Int) {
        if (handle == color) return
        handle = color
        invalidate()
    }

    fun setInputBounds(first: Float, length: Float) {
        if (!first.isFinite() || length <= 0f) return
        inputStart = first
        inputLength = length
        updateGradient()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = updateGradient()

    private fun updateGradient() {
        val inset = 12f * density
        if (width <= inset * 2) return
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        val nativeEnd = if (rtl) inputStart - inputLength else inputStart + inputLength
        val left = minOf(nativeEnd, inputStart).coerceAtLeast(inset)
        val right = maxOf(nativeEnd, inputStart).coerceAtMost(width - inset)
        val useNative = right - left > width * .55f
        start = if (useNative) left else inset
        end = if (useNative) right else width - inset
        val samples = if (rtl) colors.reversedArray() else colors
        gradient = LinearGradient(start, 0f, end, 0f, samples, null, Shader.TileMode.CLAMP)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (gradient == null) return
        val y = height / 2f
        val radius = 8f * density
        paint.shader = gradient
        paint.color = Color.WHITE
        canvas.drawRoundRect(start - radius, y - radius, end + radius, y + radius, radius, radius, paint)
        paint.shader = null
        val fraction = displayedPosition / range
        val x = start + (end - start) * if (layoutDirection == LAYOUT_DIRECTION_RTL) 1f - fraction else fraction
        paint.color = 0x59000000
        canvas.drawCircle(x, y + density, 11f * density, paint)
        paint.color = Color.WHITE
        canvas.drawCircle(x, y, 10.5f * density, paint)
        cursorHsv[0] = displayedPosition % 360f
        paint.color = handle ?: Color.HSVToColor(cursorHsv)
        canvas.drawCircle(x, y, radius, paint)
    }
}
