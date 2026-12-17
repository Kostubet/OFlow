package com.cosmod.launcherglass.xposed

import android.graphics.*
import android.os.Build
import androidx.annotation.RequiresApi
import com.cosmod.launcherglass.util.GlassLogger

/** One retained GPU lens per sample. No CPU pixels, extra capture, or blur pass. */
@RequiresApi(33)
internal class LiquidGlassShader private constructor(private val shader:RuntimeShader,private val stateless:Boolean=false) {
    private var image:Bitmap?=null
    private var backdrop:Shader?=null
    private var previousStyle:GlassStyle?=null
    private var previousMask:Shader?=null
    private var previousWidth=0
    private var previousHeight=0
    private var previousRounding=Float.NaN
    private var previousFilter:ColorMatrixColorFilter?=null
    private var filterSet=false
    private var previousMargin = Float.NaN
    private var previousWrapperW = 0
    private var previousWrapperH = 0
    private var previousContourRadii: FloatArray? = null
    private val colorMatrix = ColorMatrix()
    fun update(wallpaper:Bitmap,mask:Shader,source:RectF,width:Int,height:Int,filter:ColorMatrixColorFilter?,rounding:Float,style:GlassStyle=GlassStyle.icons()):Shader {
        if(image!==wallpaper){
            backdrop=GlassGeometry.wallpaperShader(wallpaper)
            shader.setInputShader("backdrop",backdrop!!)
            image=wallpaper
        }else if(stateless)shader.setInputShader("backdrop",backdrop!!)
        if(stateless || previousMask!==mask){shader.setInputShader("mask",mask);previousMask=mask}
        if(previousStyle!=style || previousWidth!=width || previousHeight!=height || previousRounding!=rounding){
            geometry(width,height,rounding,style)
            previousStyle=style;previousWidth=width;previousHeight=height;previousRounding=rounding
        }
        shader.setFloatUniform("crop",source.left,source.top,source.width(),source.height())
        if(!filterSet || previousFilter!==filter){
            colors(filter)
            previousFilter=filter;filterSet=true
        }
        return shader
    }
    /** Lens over a RenderEffect input of [wrapperW]x[wrapperH] whose plate starts at [margin]. */
    fun updateLifted(mask:Shader,width:Int,height:Int,margin:Float,wrapperW:Int,wrapperH:Int,filter:ColorMatrixColorFilter?,rounding:Float,style:GlassStyle,contourRadii:FloatArray?=null):RuntimeShader {
        // A RuntimeShader input is captured with its current uniforms when bound.
        // Rebind it when a new RenderEffect uses updated contour dimensions.
        if (previousMask !== mask || mask is RuntimeShader) {
            shader.setInputShader("mask", mask)
            previousMask = mask
        }
        if(previousStyle!=style || previousWidth!=width || previousHeight!=height || previousRounding!=rounding){
            geometry(width,height,rounding,style)
            previousStyle=style;previousWidth=width;previousHeight=height;previousRounding=rounding
        }
        if(previousMargin!=margin){shader.setFloatUniform("origin",margin,margin);previousMargin=margin}
        if(previousWrapperW!=wrapperW || previousWrapperH!=wrapperH){
            shader.setFloatUniform("limit",wrapperW.toFloat(),wrapperH.toFloat())
            previousWrapperW=wrapperW;previousWrapperH=wrapperH
        }
        val contourChanged = (contourRadii != null) != (previousContourRadii != null) ||
            (contourRadii != null && previousContourRadii?.contentEquals(contourRadii) != true)
        if(contourChanged){
            shader.setFloatUniform("nativeContour",if(contourRadii!=null)1f else 0f)
            if(contourRadii!=null)shader.setFloatUniform("contourRadii",contourRadii)
            previousContourRadii = contourRadii?.copyOf()
        }
        if(!filterSet || previousFilter!==filter){
            colors(filter)
            previousFilter=filter;filterSet=true
        }
        return shader
    }
    private fun geometry(width:Int,height:Int,rounding:Float,style:GlassStyle){
        val edge=minOf(width,height).toFloat()
        val extend=style.folder || style.extendedLens
        shader.setFloatUniform("capPadding",if(extend)(width-edge)*.5f else 0f,if(extend)(height-edge)*.5f else 0f)
        shader.setFloatUniform("capSize",if(extend)edge else width.toFloat(),if(extend)edge else height.toFloat())
        shader.setFloatUniform("size",width.toFloat(),height.toFloat())
        shader.setFloatUniform("rounding",rounding)
        shader.setFloatUniform("bevelWidth",.015f+style.width*.0014f)
        shader.setFloatUniform("lensHeight",style.engineOptics.heightScale)
        shader.setFloatUniform("distortion",if(style.liquid)style.distortion/50f else 0f)
        shader.setFloatUniform("dispersion",if(style.liquid)style.dispersion.coerceIn(0,100)*.01f else 0f)
        shader.setFloatUniform("kyantEngine",if(style.newEngine)1f else 0f)
        val soft = style.engineOptics.softWidth
        shader.setFloatUniform("softOptics", if (style.liquid && soft != null) 1f else 0f, (soft ?: 0) * .01f)
        shader.setFloatUniform("smoothCorners",if(style.surfaceScope==GlassSurface.APP_MENU)1f else 0f)
        shader.setFloatUniform("engineOptics",style.engineOptics.power*.01f,
            style.engineOptics.edgeWidth*.01f,style.engineOptics.edgeLight*.01f)
    }
    private fun colors(filter:ColorMatrixColorFilter?){
        if (filter == null) {
            shader.setFloatUniform("hasColorMatrix", 0f)
            return
        }
        shader.setFloatUniform("hasColorMatrix", 1f)
        colorMatrix.reset()
        filter.getColorMatrix(colorMatrix)
        val m=colorMatrix.array
        shader.setFloatUniform("rowR",m[0],m[1],m[2],m[3])
        shader.setFloatUniform("rowG",m[5],m[6],m[7],m[8])
        shader.setFloatUniform("rowB",m[10],m[11],m[12],m[13])
        shader.setFloatUniform("bias",m[4]/255f,m[9]/255f,m[14]/255f)
    }
    companion object {
        @Volatile private var failed=false
        @Volatile private var liftedFailed=false
        private var sharedLens:LiquidGlassShader?=null
        private var liftedLens:LiquidGlassShader?=null
        fun create():LiquidGlassShader? {
            if(Build.VERSION.SDK_INT<33 || failed)return null
            return try {LiquidGlassShader(RuntimeShader(SOURCE))}catch(t:Throwable){
                failed=true;GlassLogger.e("LiquidGlass","GPU lens unavailable; keeping frosted material",t);null
            }
        }
        /** UI-thread lens for RenderEffect snapshots only, never for a Paint. */
        fun shared():LiquidGlassShader? {
            if(Build.VERSION.SDK_INT<33 || failed)return null
            sharedLens?.let {return it}
            return try {LiquidGlassShader(RuntimeShader(SOURCE),stateless=true).also {sharedLens=it}}catch(t:Throwable){
                failed=true;GlassLogger.e("LiquidGlass","GPU lens unavailable; keeping frosted material",t);null
            }
        }
        /** UI-thread lens for lifted RenderEffects; [updateLifted] re-arms every uniform. */
        fun lifted():LiquidGlassShader? {
            if(Build.VERSION.SDK_INT<33 || failed || liftedFailed)return null
            liftedLens?.let {return it}
            return try {LiquidGlassShader(RuntimeShader(LIFTED_SOURCE),stateless=true).also {liftedLens=it}}catch(t:Throwable){
                liftedFailed=true;GlassLogger.e("LiquidGlass","Lifted GPU lens unavailable; using frosted lifted material",t);null
            }
        }
        // Shared declarations and lens geometry. Both entry points evaluate
        // the same contour-normal refraction; only backdrop addressing differs.
        private const val HEADER="""
            uniform shader backdrop;
            uniform shader mask;
            uniform float2 capPadding;
            uniform float2 capSize;
            uniform float2 size;
            uniform float rounding;
            uniform float bevelWidth;
            uniform float distortion;
            uniform float lensHeight;
            uniform float dispersion;
            uniform float kyantEngine;
            uniform float2 softOptics;
            uniform float3 engineOptics;
            uniform float smoothCorners;
            uniform float hasColorMatrix;
            uniform float4 rowR;
            uniform float4 rowG;
            uniform float4 rowB;
            uniform float3 bias;
        """
        private const val LENS=KyantGlassEngine.AGSL+SoftGlassShader.HEIGHT_PROFILE+"""
            float2 smoothCornerNormal(float2 p,float2 halfSize,float radius) {
                float2 q=abs(p)-halfSize+radius;
                // Blend the normals of both edges near the corner bisector.
                // Picking one side switches the sampling direction in a line.
                float blend=max(1.0,min(radius*.22,min(halfSize.x,halfSize.y)*.07));
                float2 weights=max(q,0.0)+blend*exp(clamp((q-max(q.x,q.y))/blend,-16.0,0.0));
                return normalize(weights)*clamp(p/blend,-1.0,1.0);
            }
            float2 lensNormal(float2 p,float2 halfSize,float radius) {
                return smoothCorners>.5 ? smoothCornerNormal(p,halfSize,radius) : kyantNormal(p,halfSize,radius);
            }
            // Returns (depth, slope, q) from a single pow() using exact (1 - depth)^(1/3.8) == q.
            float3 onbHeightSlope(float inset, float reach) {
                float u = clamp(inset / reach, 0.0, 1.0);
                float r = sqrt(u);
                float t = .5 + .5 * r;
                float smoothHeight = 2.0 * t * t * t * (t * (t * 6.0 - 15.0) + 10.0) - 1.0;
                float q = clamp(1.0 - smoothHeight, 0.0, 1.0);
                float q28 = q > 0.0 ? pow(q, 2.8) : 0.0;
                float depth = 1.0 - q28 * q;
                float omt = 1.0 - t;
                float slope = 57.0 * q28 * t * t * omt * omt / max(r, sqrt(.5 / max(reach, 1.0)));
                return float3(depth, slope, q);
            }
            float2 kyantOffsetWith(float2 p, float2 halfSize, float radius, float d, float2 n2) {
                float edge=min(size.x,size.y);
                if(bevelWidth<=0.0)return float2(0.0);
                float bevel=max(1.0,edge*clamp(bevelWidth*1.9,.035,.45));
                float distance=-d;
                if(distance>=bevel)return float2(0.0);
                float roll=kyantCircularProfile(1.0-max(0.0,distance)/bevel);
                float2 depth=.28*p/max(length(p),.001);
                float strength=.24*distortion*engineOptics.x;
                float shift=strength/(1.0+.85*strength);
                return -normalize(n2+depth+float2(.0001))*roll*edge*shift;
            }
            half4 kyantGlintWith(half4 pixel, float d, float2 n2) {
                if(engineOptics.y<=0.0)return pixel;
                float width=max(.7,min(size.x,size.y)*(.008+.055*engineOptics.y));
                float edge=1.0-smoothstep(0.0,width,-d);
                float glint=kyantDirectionalHighlight(n2,1.36,1.25)*edge*engineOptics.z*.36;
                return half4(min(pixel.rgb+half3(glint)*pixel.a,half3(pixel.a)),pixel.a);
            }
            float softGlassReach(float extent) {
                return extent * .49 * softOptics.y / (1.0 + softOptics.y);
            }
            half4 softGlassGlintWith(half4 pixel, float reflection, float2 n2) {
                if (reflection <= 0.0) return pixel;
                half light = half(kyantDirectionalHighlight(n2, -2.16, 1.55) * reflection * .26);
                return half4(min(pixel.rgb + light * pixel.a, half3(pixel.a)), pixel.a);
            }
            float2 spectrumOffset(float2 p, float r) {
                if(dispersion<=0.0)return float2(0.0);
                float edge=min(size.x,size.y);
                float2 center=p-size*.5;
                float2 q=abs(center)-size*.5+r;
                float2 outside=max(q,0.0);
                float distance=r-length(outside)-min(max(q.x,q.y),0.0);
                float reach=softOptics.x>.5 ? softGlassReach(edge) : edge*.16;
                if(reach<=0.0)return float2(0.0);
                float profile=1.0-smoothstep(0.0,reach,distance);
                if(profile<.01)return float2(0.0);
                float2 normal=smoothCorners>.5 ? smoothCornerNormal(center,size*.5,r) :
                    normalize(outside+float2(q.x>=q.y ? .01 : 0.0,q.y>=q.x ? .01 : 0.0))*sign(center);
                return normal*profile*profile*dispersion*min(edge*.042,7.0);
            }
            float2 lensSample(float2 xy) {
                if(distortion<=0.0)return float2(0.0);
                float edgeSize=min(size.x,size.y);
                float2 center=xy-size*.5;
                // Reuse the icon lens unchanged at each rounded end. The excess
                // length is a straight extrusion of its central cross-section,
                // so wide/tall folders are neither stretched ellipses nor a
                // different contour-normal refraction model.
                center=sign(center)*max(abs(center)-capPadding,float2(0.0));
                float radialDistance=length(center);
                float2 direction=center/max(radialDistance,.001);
                // Intersect a radial ray with a rounded rectangle, instead of
                // selecting the nearest side. The optical cap stays rounded
                // even when the silhouette is deliberately almost square.
                float radius=edgeSize*max(rounding,.20);
                float2 halfSize=capSize*.5;
                float2 absDirection=abs(direction);
                float2 sideDistances=halfSize/max(absDirection,float2(.0001));
                float boundary=min(sideDistances.x,sideDistances.y);
                float2 sidePoint=absDirection*boundary;
                float2 cornerCenter=halfSize-radius;
                if(sidePoint.x>cornerCenter.x && sidePoint.y>cornerCenter.y){
                    float projection=dot(absDirection,cornerCenter);
                    float discriminant=projection*projection-dot(cornerCenter,cornerCenter)+radius*radius;
                    boundary=projection+sqrt(max(discriminant,0.0));
                }
                float radial=clamp(radialDistance/max(boundary,1.0),0.0,1.0);
                float edgeStart=clamp(1.0-bevelWidth*4.0,.25,.96);
                float shoulder=smoothstep(edgeStart,1.0,radial);

                // A curved cap normal changes continuously around the whole
                // lens. Refraction through it magnifies/bends the backdrop;
                // there are no four independent planar side displacements.
                float slope=.18*radial+.95*shoulder/sqrt(max(.15,1.0-.85*shoulder*shoulder));
                float3 normal=normalize(float3(direction*slope,1.0));
                float3 ray=refract(float3(0.0,0.0,-1.0),normal,1.0/1.45);
                return ray.xy/max(-ray.z,.25)*(edgeSize*.22)*distortion;
            }
            float2 softLens(float2 p,float r,float opticalRadius) {
                float2 center=p-size*.5;
                float2 q=abs(center)-size*.5+r;
                float2 outer=max(q,0.0);
                float distance=r-length(outer)-min(max(q.x,q.y),0.0);
                float reach=min(size.x,size.y)*clamp((.085+bevelWidth*1.9)*(.7+rounding),.09,.42);
                float shoulder=1.0-smoothstep(0.0,reach,distance);
                float2 optical=abs(center)-size*.5+opticalRadius;
                float2 weights=max(optical,0.0)+.75*exp(clamp(optical-max(optical.x,optical.y),-16.0,0.0));
                float2 normal=normalize(weights)*clamp(center*2.0,-1.0,1.0);
                return -normal*(reach*.58*distortion/(1.0+distortion)*shoulder);
            }
            half4 shade(half4 sampled,half alpha) {
                if (hasColorMatrix < .5) return half4(half3(sampled.rgb) * alpha, alpha);
                float3 color=clamp(float3(dot(float4(sampled),rowR),dot(float4(sampled),rowG),dot(float4(sampled),rowB))+bias,0.0,1.0);
                return half4(half3(color)*alpha,alpha);
            }
        """
        private const val SOURCE=HEADER+"""
            uniform float4 crop;
        """+LENS+"""
            half4 main(float2 xy) {
                half alpha=mask.eval(xy).a;
                if(alpha<=.001)return half4(0.0);
                float edge=min(size.x,size.y);
                float radius=rounding*edge;
                bool soft = softOptics.x > .5;
                float2 halfSize=size*.5;
                float2 local=xy-halfSize;
                float sdf=0.0;
                float2 n2=float2(0.0);
                float2 shift=float2(0.0);
                float reflection=0.0;
                float2 reflectShift=float2(0.0);
                if (soft) {
                    float reach=softGlassReach(edge);
                    sdf=kyantSd(local,halfSize,radius);
                    float inset=max(0.0,-sdf);
                    if(reach>0.0 && inset<reach){
                        float3 hs=onbHeightSlope(inset,reach);
                        n2=lensNormal(local,halfSize,radius);
                        float3 normal=normalize(float3(n2*hs.y,1.0));
                        float2 transmit=refract(float3(0.0,0.0,-1.0),normal,.25).xy;
                        float magnitude=edge*min(distortion,6.0);
                        shift=transmit*magnitude*mix(.18,.53,hs.x);
                        reflection=.38*hs.z;
                        reflectShift=normal.xy*(2.0*normal.z)*magnitude*.47*(1.0-hs.x);
                    }
                } else if (kyantEngine > .5) {
                    sdf=kyantSd(local,halfSize,radius);
                    float bevel=max(1.0,edge*clamp(bevelWidth*1.9,.035,.45));
                    float glintW=engineOptics.y>0.0 ? max(.7,edge*(.008+.055*engineOptics.y)) : 0.0;
                    if (-sdf < max(bevel, glintW)) {
                        n2=lensNormal(local,halfSize,min(radius*1.5,min(halfSize.x,halfSize.y)));
                        shift=kyantOffsetWith(local,halfSize,radius,sdf,n2);
                    }
                } else {
                    shift=lensSample(xy);
                }
                float2 coord=crop.xy+(xy+lensHeight*shift)*crop.zw/size;
                half4 pixel=backdrop.eval(coord);
                float2 prism=lensHeight*spectrumOffset(xy,radius)*crop.zw/size;
                if(dot(prism,prism)>.0001){
                    pixel.r=backdrop.eval(coord+prism).r;
                    pixel.b=backdrop.eval(coord-prism).b;
                }
                if (soft) {
                    if (reflection > 0.0) {
                        float2 reflected = xy + lensHeight * reflectShift;
                        pixel = mix(pixel, backdrop.eval(crop.xy + reflected * crop.zw / size), reflection);
                    }
                    return softGlassGlintWith(shade(pixel, alpha), reflection, n2);
                }
                half4 resultColor=shade(pixel,alpha);
                return kyantEngine>.5 ? kyantGlintWith(resultColor,sdf,n2) : resultColor;
            }
        """
        // Lifted variant: "backdrop" is the RenderEffect input of a node that
        // extends the plate by [origin] on every side, so refraction may look
        // past the silhouette without sampling beyond the recorded backdrop.
        private const val LIFTED_SOURCE=HEADER+"""
            uniform float2 origin;
            uniform float2 limit;
            uniform float nativeContour;
            uniform float4 contourRadii;
        """+LENS+"""
            float contourRadius(float2 p) {
                float2 center=p-size*.5;
                return center.y<0.0
                    ? (center.x<0.0 ? contourRadii.x : contourRadii.y)
                    : (center.x<0.0 ? contourRadii.w : contourRadii.z);
            }
            half4 main(float2 xy) {
                float2 p=xy-origin;
                if(p.x<0.0 || p.y<0.0 || p.x>size.x || p.y>size.y)return half4(0.0);
                half alpha=mask.eval(p).a;
                if(alpha<=.001)return half4(0.0);
                float extent=min(size.x,size.y);
                // Shape refraction independently of the OEM silhouette mask.
                float opticalRadius=rounding*extent;
                float radius=nativeContour>.5
                    ? clamp(contourRadius(p)+(smoothCorners>.5 ? 0.0 : (rounding-.30)*extent),0.0,.5*extent)
                    : opticalRadius;
                bool soft = softOptics.x > .5;
                float2 halfSize=size*.5;
                float2 local=p-halfSize;
                float sdf=0.0;
                float2 n2=float2(0.0);
                float2 lens=float2(0.0);
                float reflection=0.0;
                float2 reflectShift=float2(0.0);
                if (soft) {
                    float reach=softGlassReach(extent);
                    sdf=kyantSd(local,halfSize,radius);
                    float inset=max(0.0,-sdf);
                    if(reach>0.0 && inset<reach){
                        float3 hs=onbHeightSlope(inset,reach);
                        n2=lensNormal(local,halfSize,radius);
                        float3 normal=normalize(float3(n2*hs.y,1.0));
                        float2 transmit=refract(float3(0.0,0.0,-1.0),normal,.25).xy;
                        float magnitude=extent*min(distortion,6.0);
                        lens=transmit*magnitude*mix(.18,.53,hs.x);
                        reflection=.38*hs.z;
                        reflectShift=normal.xy*(2.0*normal.z)*magnitude*.47*(1.0-hs.x);
                    }
                } else if (kyantEngine > .5) {
                    sdf=kyantSd(local,halfSize,radius);
                    float bevel=max(1.0,extent*clamp(bevelWidth*1.9,.035,.45));
                    float glintW=engineOptics.y>0.0 ? max(.7,extent*(.008+.055*engineOptics.y)) : 0.0;
                    if (-sdf < max(bevel, glintW)) {
                        n2=lensNormal(local,halfSize,min(radius*1.5,min(halfSize.x,halfSize.y)));
                        lens=kyantOffsetWith(local,halfSize,radius,sdf,n2);
                    }
                } else {
                    lens=nativeContour>.5 ? softLens(p,radius,smoothCorners>.5 ? radius : opticalRadius) : lensSample(p);
                }
                float2 q=clamp(xy+lensHeight*lens,float2(.5),limit-float2(.5));
                half4 pixel=backdrop.eval(q);
                if(pixel.a<.999)pixel+=backdrop.eval(xy)*(half(1.0)-pixel.a);
                if(pixel.a<=.001)return half4(0.0);
                half4 color=pixel/pixel.a;
                float2 prism=lensHeight*spectrumOffset(p,radius);
                if(dot(prism,prism)>.0001){
                    half4 red=backdrop.eval(clamp(q+prism,float2(.5),limit-float2(.5)));
                    half4 blue=backdrop.eval(clamp(q-prism,float2(.5),limit-float2(.5)));
                    if(red.a>.01)color.r=red.r/red.a;
                    if(blue.a>.01)color.b=blue.b/blue.a;
                }
                if (soft) {
                    if (reflection > 0.0) {
                        float2 reflected = xy + lensHeight * reflectShift;
                        half4 reflectedSample = backdrop.eval(clamp(reflected, float2(.5), limit - float2(.5)));
                        if (reflectedSample.a > .01) color = mix(color, reflectedSample / reflectedSample.a, reflection * reflectedSample.a);
                    }
                    return softGlassGlintWith(shade(color, alpha) * pixel.a, reflection, n2);
                }
                half4 resultColor=shade(color,alpha)*pixel.a;
                return kyantEngine>.5 ? kyantGlintWith(resultColor,sdf,n2) : resultColor;
            }
        """
    }
}
