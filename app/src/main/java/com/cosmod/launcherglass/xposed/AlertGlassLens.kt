package com.cosmod.launcherglass.xposed

import android.content.res.Configuration
import android.graphics.*
import android.os.Bundle
import android.view.View
import java.util.WeakHashMap
import kotlin.math.*

/** The same GPU lens as icons/folders, with a live app image as its input. */
@android.annotation.TargetApi(33)
internal object AlertGlassLens {
    private const val MASK_SOURCE = """uniform float2 size;uniform float radius;
        half4 main(float2 p){float2 q=abs(p-size*.5)-(size*.5-radius);
        float d=length(max(q,0.0))+min(max(q.x,q.y),0.0)-radius;
        return half4(1.0)*half(1.0-smoothstep(-.7,.7,d));}"""

    private class Plate {
        val node=RenderNode("CPI.liveAlertLens")
        val mask = RuntimeShader(MASK_SOURCE)
        var hasKey=false
        var kw=0;var kh=0;var kmargin=0;var kcorner=0f;var klensWidth=0;var kdistortion=0;var kblur=0
        var krounding=0f;var kFrosted=false;var keconomy=false;var kShapeRev=-1;var khue=0;var kscope=0
        var kNewEngine=false;var kEngineOptics:com.cosmod.launcherglass.ui.GlassEngineSettings.Optics?=null
        var kMenuStyle:GlassStyle?=null
        fun matchesKey(w:Int,h:Int,margin:Int,corner:Float,lensWidth:Int,distortion:Int,blur:Int,
            rounding:Float,frosted:Boolean,economy:Boolean,shapeRev:Int,hue:Int,scope:Int,
            newEngine:Boolean,engineOptics:com.cosmod.launcherglass.ui.GlassEngineSettings.Optics,menuStyle:GlassStyle?):Boolean =
            hasKey && kw==w && kh==h && kmargin==margin && kcorner==corner && klensWidth==lensWidth &&
                kdistortion==distortion && kblur==blur && krounding==rounding && kFrosted==frosted &&
                keconomy==economy && kShapeRev==shapeRev && khue==hue && kscope==scope &&
                kNewEngine==newEngine && kEngineOptics==engineOptics && kMenuStyle==menuStyle
        fun saveKey(w:Int,h:Int,margin:Int,corner:Float,lensWidth:Int,distortion:Int,blur:Int,
            rounding:Float,frosted:Boolean,economy:Boolean,shapeRev:Int,hue:Int,scope:Int,
            newEngine:Boolean,engineOptics:com.cosmod.launcherglass.ui.GlassEngineSettings.Optics,menuStyle:GlassStyle?){
            hasKey=true;kw=w;kh=h;kmargin=margin;kcorner=corner;klensWidth=lensWidth;kdistortion=distortion
            kblur=blur;krounding=rounding;kFrosted=frosted;keconomy=economy;kShapeRev=shapeRev
            khue=hue;kscope=scope;kNewEngine=newEngine;kEngineOptics=engineOptics;kMenuStyle=menuStyle
        }
        var generation=Long.MIN_VALUE
        var image:Bitmap?=null
        val sourceRect=RectF()
        var recordedWidth=0
        var recordedHeight=0
        val paint=Paint(Paint.FILTER_BITMAP_FLAG)
        val clip=Path()
        val sourceMatrix=Matrix()
        var sourceShader:BitmapShader?=null
        val screenMatrix=Matrix()
        val screenAxes=FloatArray(4)
        val screenOrigin=FloatArray(2)
        val workspaceCrop = RectF()
        val workspaceMask by lazy { RuntimeShader(MASK_SOURCE) }
        val position=IntArray(2)
        var shapeMask:Shader?=null
        val cornerRadii=FloatArray(4)
        var shapeVersion=-1
        var shapeSize=0L
    }
    private val plates=WeakHashMap<View,Plate>()
    fun forget(view:View){
        plates.remove(view)
    }
    fun draw(canvas:Canvas,view:View,prefs:Bundle,shape:AlertContour.Shape,opacity:Int):Boolean{
        if(!canvas.isHardwareAccelerated)return false
        val frame=AlertBackdrop.frame(view) ?: return false
        // The live alert uses a uniform corner radius. No bitmap mask is needed.
        return renderInternal(canvas,view,prefs,frame.bitmap,frame.area,shape.bounds,shape.radius,opacity,null,frame.generation)
    }
    fun render(canvas:Canvas,view:View,prefs:Bundle,image:Bitmap,area:Rect,bounds:RectF,corner:Float,opacity:Int):Boolean=
        renderInternal(canvas,view,prefs,image,area,bounds,corner,opacity,null,image.generationId.toLong(),scope=GlassSurface.VOLUME)
    fun renderShape(canvas:Canvas,view:View,prefs:Bundle,image:Bitmap,area:Rect,shape:AlertContour.Shape,opacity:Int):Boolean=
        renderInternal(canvas,view,prefs,image,area,shape.bounds,shape.radius,opacity,shape,image.generationId.toLong())
    fun renderBanner(canvas: Canvas, view: View, prefs: Bundle, frame: AlertBackdrop.Frame, bounds: RectF, corner: Float): Boolean {
        if (frame.workspaceSerial != 0L && prefs.getInt("island_glass_style", 1) != 0 &&
            android.os.Build.VERSION.SDK_INT >= 33 && drawWorkspaceBanner(canvas, view, prefs, frame, bounds, corner)
        ) return true
        return renderInternal(canvas, view, prefs, frame.bitmap, frame.area, bounds, corner, 255, null, frame.generation, true)
    }

    @androidx.annotation.RequiresApi(33)
    private fun drawWorkspaceBanner(
        canvas: Canvas, view: View, prefs: Bundle, frame: AlertBackdrop.Frame, bounds: RectF, corner: Float,
    ): Boolean {
        if (!canvas.isHardwareAccelerated || bounds.isEmpty || frame.area.isEmpty) return false
        val lens = LiquidGlassShader.shared() ?: return false
        val plate = plates.getOrPut(view) { Plate() }
        val world = plate.screenMatrix
        world.reset()
        view.transformMatrixToGlobal(world)
        val axes = plate.screenAxes
        axes[0] = 1f
        axes[1] = 0f
        axes[2] = 0f
        axes[3] = 1f
        world.mapVectors(axes)
        if (axes[0] <= 0f || axes[3] <= 0f || abs(axes[1]) > .001f || abs(axes[2]) > .001f) return false
        val origin = plate.screenOrigin
        origin.fill(0f)
        world.mapPoints(origin)
        val position = plate.position
        view.getLocationOnScreen(position)
        val screenX = position[0] + (origin[0] - origin[0].roundToInt())
        val screenY = position[1] + (origin[1] - origin[1].roundToInt())
        val xScale = frame.bitmap.width.toFloat() / frame.area.width()
        val yScale = frame.bitmap.height.toFloat() / frame.area.height()
        val crop = plate.workspaceCrop
        crop.set(
            (screenX + bounds.left * axes[0] - frame.area.left) * xScale,
            (screenY + bounds.top * axes[3] - frame.area.top) * yScale,
            (screenX + bounds.right * axes[0] - frame.area.left) * xScale,
            (screenY + bounds.bottom * axes[3] - frame.area.top) * yScale,
        )
        val width = bounds.width().roundToInt().coerceAtLeast(1)
        val height = bounds.height().roundToInt().coerceAtLeast(1)
        val optics = KyantGlassEngine.optics(GlassSurface.BANNERS)
        val style = GlassStyle(
            liquid = true,
            width = prefs.getInt("island_glass_width", 40),
            distortion = prefs.getInt("island_glass_distortion", 80),
            radius = 0,
            opacity = 0,
            filter = null,
            extendedLens = true,
            dispersion = com.cosmod.launcherglass.ui.GlassDispersionSettings.strength(
                prefs, com.cosmod.launcherglass.ui.GlassDispersionSettings.ALERTS,
            ),
            surfaceScope = GlassSurface.BANNERS,
            engineOptics = optics,
            newEngine = KyantGlassEngine.enabled(GlassSurface.BANNERS),
        )
        val density = view.resources.displayMetrics.density
        val requested = prefs.getInt("island_glass_blur", 12).coerceIn(0, 50) * density * .6f
        val blurPx = optics.blur.radius(requested) * yScale
        val mask = plate.workspaceMask
        mask.setFloatUniform("size", width.toFloat(), height.toFloat())
        mask.setFloatUniform("radius", corner)
        val paint = plate.paint
        paint.shader = lens.update(
            frame.bitmap, mask, crop, width, height, style.backdropFilter,
            corner / minOf(width, height), style, blurPx = blurPx, nativeMix = optics.blur.opacity / 100f,
        )
        paint.alpha = prefs.getInt("island_glass_mix", 100).coerceIn(0, 100) * 255 / 100
        val save = canvas.save()
        try {
            canvas.translate(bounds.left, bounds.top)
            canvas.drawRect(0f, 0f, bounds.width(), bounds.height(), paint)
        } finally {
            paint.shader = null
            paint.alpha = 255
            canvas.restoreToCount(save)
        }
        return true
    }

    private val menuPrefs = Bundle.EMPTY

    fun renderMenu(canvas: Canvas, view: View, image: Bitmap, area: Rect, contour: AlertContour.Shape,
        opacity: Int, style: GlassStyle): Boolean =
        renderInternal(canvas, view, menuPrefs, image, area, contour.bounds, contour.radius, opacity,
            contour, image.generationId.toLong(), menuStyle = style)


    internal fun computeLensMargin(
        edge: Int,
        distortion: Int,
        heightScale: Float,
        radius: Float,
        scale: Float,
        density: Float,
        frosted: Boolean,
    ): Int {
        val rawStrength = 0.22f * distortion.coerceIn(0, 300) / 50f
        val effectiveShift = rawStrength / (1f + 0.5f * rawStrength)
        val warpReach = if (frosted) 0f else minOf(
            edge * 0.36f,
            edge * effectiveShift * maxOf(1f, heightScale),
        )
        return ceil(warpReach + 2.25f * radius + maxOf(4f, 2f * scale * density)).toInt()
    }

    private fun renderInternal(canvas:Canvas,view:View,prefs:Bundle,image:Bitmap,area:Rect,bounds:RectF,corner:Float,opacity:Int,
        shape:AlertContour.Shape?,generation:Long,transformed:Boolean=false,
        scope:Int=if(transformed)GlassSurface.BANNERS else GlassSurface.LIVE, menuStyle:GlassStyle?=null):Boolean{
        if(!canvas.isHardwareAccelerated || bounds.isEmpty)return false
        val plate=plates.getOrPut(view){Plate()}
        val limit=image.width
        val engine=(menuStyle?.engineOptics ?: KyantGlassEngine.optics(scope)).blur
        val resolution=when(engine.taps){0->.68f;1->.86f;else->1f}
        val scale=minOf(1f,limit/bounds.width())*resolution
        val w=max(1,(bounds.width()*scale).roundToInt());val h=max(1,(bounds.height()*scale).roundToInt())
        val position=plate.position;view.getLocationOnScreen(position)
        val lensWidth=menuStyle?.width ?: prefs.getInt("island_glass_width",40)
        val distortion=menuStyle?.distortion ?: prefs.getInt("island_glass_distortion",80)
        val blur=menuStyle?.radius ?: prefs.getInt("island_glass_blur",12)
        val opticsStyle=menuStyle ?: GlassStyle(true,0,0,0,0,null,surfaceScope=scope)
        val economy=com.cosmod.launcherglass.util.PerformancePolicy.economy
        val rounding = if (menuStyle != null || scope == GlassSurface.LIVE || scope == GlassSurface.BANNERS)
            corner / minOf(bounds.width(), bounds.height())
        else prefs.getInt("island_glass_corner", 30).coerceIn(0, 50) / 100f
        val edge=min(w,h)
        val density=view.resources.displayMetrics.density
        val requested=if(menuStyle!=null)blur*scale*density else blur.coerceIn(0,50)*scale*density*.6f
        val radius=engine.radius(requested)
        val hue=menuStyle?.dispersion ?: com.cosmod.launcherglass.ui.GlassDispersionSettings.strength(prefs,com.cosmod.launcherglass.ui.GlassDispersionSettings.ALERTS)
        val frosted = if (menuStyle != null) !menuStyle.liquid else
            (scope == GlassSurface.LIVE || scope == GlassSurface.BANNERS) && prefs.getInt("island_glass_style", 1) == 0
        val margin = computeLensMargin(
            edge = edge,
            distortion = distortion,
            heightScale = opticsStyle.engineOptics.heightScale,
            radius = radius,
            scale = scale,
            density = density,
            frosted = frosted,
        )
        val wrapperW=w+margin*2;val wrapperH=h+margin*2
        val shapeRev=shape?.revision ?: -1
        if(!plate.matchesKey(w,h,margin,corner,lensWidth,distortion,blur,rounding,frosted,economy,
                shapeRev,hue,scope,opticsStyle.newEngine,opticsStyle.engineOptics,menuStyle)){
            plate.mask.setFloatUniform("size",w.toFloat(),h.toFloat());plate.mask.setFloatUniform("radius",corner*scale)
            val style=menuStyle ?: GlassStyle(true,lensWidth,distortion,0,0,null,extendedLens=true,dispersion=hue,
                surfaceScope=scope,newEngine=opticsStyle.newEngine,engineOptics=opticsStyle.engineOptics)
            val mask=if(shape==null || frosted)plate.mask else {
                val size=(w.toLong() shl 32) or h.toLong()
                if(plate.shapeVersion!=shape.revision || plate.shapeSize!=size){
                    val bitmap=Bitmap.createBitmap(w*2,h*2,Bitmap.Config.ALPHA_8)
                    val c=Canvas(bitmap);c.scale(2f*w/bounds.width(),2f*h/bounds.height());c.translate(-bounds.left,-bounds.top)
                    c.drawPath(shape.path,Paint(Paint.ANTI_ALIAS_FLAG).apply {color=Color.WHITE})
                    for(cornerIndex in plate.cornerRadii.indices){
                        val right=cornerIndex==1 || cornerIndex==2
                        val bottom=cornerIndex>=2
                        var low=0
                        var high=min(w,h)-1
                        while(low<high){
                            val mid=(low+high)/2
                            val x=if(right)bitmap.width-1-mid else mid
                            val y=if(bottom)bitmap.height-1-mid else mid
                            if(Color.alpha(bitmap.getPixel(x,y))>=128)high=mid else low=mid+1
                        }
                        plate.cornerRadii[cornerIndex]=(low*1.7071068f).coerceAtMost(min(w,h)*.5f)
                    }
                    plate.shapeMask=BitmapShader(bitmap,Shader.TileMode.CLAMP,Shader.TileMode.CLAMP).apply {
                        setFilterMode(BitmapShader.FILTER_MODE_LINEAR);setLocalMatrix(Matrix().apply {setScale(.5f,.5f)})
                    }
                    plate.shapeVersion=shape.revision;plate.shapeSize=size
                }
                plate.shapeMask!!
            }
            val sourceEffect = com.cosmod.launcherglass.util.GlassBlur.effect(radius, engine.opacity)
            val opticalEffect=if(frosted){
                style.backdropFilter?.let(RenderEffect::createColorFilterEffect)
            }else{
                val shader=LiquidGlassShader.lifted()?.updateLifted(mask,w,h,margin.toFloat(),wrapperW,wrapperH,
                    style.backdropFilter,rounding,style,contourRadii=plate.cornerRadii.takeIf {shape!=null},
                    blurPx=0f)
                    ?: return false
                RenderEffect.createRuntimeShaderEffect(shader,"backdrop")
            }
            val effect=if(opticalEffect!=null && sourceEffect!=null)
                RenderEffect.createChainEffect(opticalEffect,sourceEffect) else opticalEffect ?: sourceEffect
            plate.node.setRenderEffect(effect);plate.node.setPosition(0,0,wrapperW,wrapperH)
            plate.saveKey(w,h,margin,corner,lensWidth,distortion,blur,rounding,frosted,economy,
                shapeRev,hue,scope,opticsStyle.newEngine,opticsStyle.engineOptics,menuStyle)
        }
        plate.screenMatrix.reset()
        view.transformMatrixToGlobal(plate.screenMatrix)
        val axes=plate.screenAxes
        axes[0]=1f;axes[1]=0f;axes[2]=0f;axes[3]=1f
        plate.screenMatrix.mapVectors(axes)
        if(axes[0]<=0f || axes[3]<=0f || abs(axes[1])>.001f || abs(axes[2])>.001f)return false
        val origin=plate.screenOrigin
        origin.fill(0f)
        plate.screenMatrix.mapPoints(origin)
        // getLocationOnScreen includes the window offset, but rounds to whole pixels.
        val screenX=position[0]+(origin[0]-origin[0].roundToInt())
        val screenY=position[1]+(origin[1]-origin[1].roundToInt())
        val left=margin+((area.left-screenX)/axes[0]-bounds.left)*scale
        val top=margin+((area.top-screenY)/axes[3]-bounds.top)*scale
        val right=left+area.width()*scale/axes[0]
        val bottom=top+area.height()*scale/axes[3]
        val source=plate.sourceRect
        if(plate.generation!=generation || plate.image!==image || plate.recordedWidth!=wrapperW ||
            plate.recordedHeight!=wrapperH || source.left!=left || source.top!=top ||
            source.right!=right || source.bottom!=bottom || !plate.node.hasDisplayList()){
            source.set(left,top,right,bottom)
            if(plate.image!==image || plate.sourceShader==null){
                plate.sourceShader=BitmapShader(image,Shader.TileMode.CLAMP,Shader.TileMode.CLAMP).apply {
                    setFilterMode(BitmapShader.FILTER_MODE_LINEAR)
                }
            }
            plate.sourceMatrix.setScale(source.width()/image.width,source.height()/image.height)
            plate.sourceMatrix.postTranslate(source.left,source.top)
            plate.sourceShader?.setLocalMatrix(plate.sourceMatrix)
            val recording=plate.node.beginRecording(wrapperW,wrapperH)
            try {
                plate.paint.shader=plate.sourceShader
                recording.drawRect(0f,0f,wrapperW.toFloat(),wrapperH.toFloat(),plate.paint)
            }finally {
                plate.paint.shader=null
                plate.node.endRecording()
            }
            plate.generation=generation
            plate.image=image
            plate.recordedWidth=wrapperW
            plate.recordedHeight=wrapperH
        }
        plate.node.alpha=opacity/255f*prefs.getInt("island_glass_mix",100).coerceIn(0,100)/100f
        val save=canvas.save()
        try {
            if(frosted){
                if(shape!=null)canvas.clipPath(shape.path)
                else {
                    plate.clip.rewind()
                    plate.clip.addRoundRect(bounds,corner,corner,Path.Direction.CW)
                    canvas.clipPath(plate.clip)
                }
            }
            canvas.translate(bounds.left,bounds.top)
            canvas.scale(bounds.width()/w,bounds.height()/h)
            canvas.translate(-margin.toFloat(),-margin.toFloat())
            canvas.drawRenderNode(plate.node)
        }finally {canvas.restoreToCount(save)}
        return true
    }
}
