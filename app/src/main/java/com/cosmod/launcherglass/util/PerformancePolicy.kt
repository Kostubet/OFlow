package com.cosmod.launcherglass.util

import android.app.ActivityManager
import android.content.*
import android.hardware.display.DisplayManager
import android.os.*
import android.view.Display
import androidx.core.content.ContextCompat

/** Limits background sampling, leaving native geometry/touch animations at display rate. */
object PerformancePolicy {
    private data class Settings(val profile:Int=0,val lightDrawer:Boolean=false,val transitionGlass:Boolean=false,
        val highRefreshPacing:Boolean=false, val idlePacing:Boolean=true)
    @Volatile private var settings=Settings()
    @Volatile private var saver=false
    @Volatile private var thermal=0
    @Volatile private var batteryWarm = false
    @Volatile private var small=false
    private var bound=false
    private var displayManager:DisplayManager?=null
    private var watchingDisplay=false
    @Volatile private var displayHz=0f
    val capturePacingHz get()=if(settings.highRefreshPacing)displayHz else 0f
    // Native 120 Hz callbacks are already paced even when optional display-step rounding is off.
    internal val wallpaperPacingHz: Float
        get() {
            val hz = displayHz
            return if (hz in 119f..121f || settings.highRefreshPacing) hz else 0f
        }
    private val displayListener=object:DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId:Int){if(displayId==Display.DEFAULT_DISPLAY)readRefreshRate()}
        override fun onDisplayRemoved(displayId:Int){if(displayId==Display.DEFAULT_DISPLAY)displayHz=0f}
        override fun onDisplayChanged(displayId:Int){if(displayId==Display.DEFAULT_DISPLAY)readRefreshRate()}
    }

    private fun readRefreshRate(){
        val rate=displayManager?.getDisplay(Display.DEFAULT_DISPLAY)?.refreshRate ?: 0f
        displayHz=rate.takeIf {it in 1f..240f} ?: 0f
    }

    private fun updateDisplayTracking(context:Context){
        if(watchingDisplay)return

        val manager=context.getSystemService(DisplayManager::class.java) ?: return
        displayManager=manager
        manager.registerDisplayListener(displayListener,Handler(Looper.getMainLooper()))
        watchingDisplay=true
        readRefreshRate()
    }
    private data class CaptureBudget(val economy:Boolean,val source:Int,val alert:Int,val drawer:Boolean)
    private fun budget()=CaptureBudget(economy,sourceHeight,alertWidth,lightDrawer)
    val economy get()=settings.profile==2 || saver || thermal>=PowerManager.THERMAL_STATUS_SEVERE || (settings.profile==0 && small)
    private val balanced get()=settings.profile==3 || batteryWarm || (settings.profile==0 && thermal>=PowerManager.THERMAL_STATUS_MODERATE)
    internal val isBalanced get() = balanced
    private val quality get()=settings.profile==1 && !economy && !batteryWarm
    internal val wallpaperHighResolution get() = quality
    val lightDrawer get()=settings.lightDrawer || economy
    val transitionGlass get()=settings.transitionGlass && !economy && !batteryWarm && thermal<PowerManager.THERMAL_STATUS_MODERATE
    val sourceHeight get()=(when { economy->720; balanced->1000; quality->1800; else->1440 })
    fun wallpaperHeightLimit(live: Boolean, radius: Int): Int =
        if (live) minOf(sourceHeight, liveTargetHeightLimit(radius)) else sourceHeight
    fun liveTargetHeightLimit(radius: Int, eco: Boolean = economy, bal: Boolean = balanced): Int = when {
        radius >= 8 -> if (eco) 300 else if (bal) 360 else 420
        radius >= 1 -> if (eco) 360 else if (bal) 480 else 540
        else -> if (eco) 480 else if (bal) 600 else 720
    }
    val alertWidth get()=(when { economy->384; balanced->640; quality->1080; else->840 })
    val alertFps:Int get()=captureFps()
    val sensorMicros get()=if(economy || balanced)50000 else 33333
    private fun refreshLimit()=if(displayHz>0f)kotlin.math.round(displayHz).toInt().coerceAtLeast(1) else 120
    fun fps(requested:Int)=minOf(requested,when {economy->30;balanced->45;else->120},refreshLimit()).coerceAtLeast(1)
    fun glassFps()=minOf(120,refreshLimit())
    fun panelCaptureFps(moving: Boolean): Int {
        val limit = captureFps()
        if (!economy && !balanced && (quality || settings.highRefreshPacing)) return limit
        if (moving) return minOf(limit, if (economy) 30 else if (balanced) 45 else 60)
        if (settings.idlePacing) return minOf(limit, if (economy) 24 else if (balanced) 36 else 48)
        return minOf(limit, if (economy) 30 else if (balanced) 45 else 60)
    }
    // A live wallpaper can wake a 120 Hz panel currently idling at 60 Hz.
    // Request the target independently of the current rate, then pace at the active rate.
    fun wallpaperTargetFps(): Int = when {
        economy -> 30
        quality -> 120
        settings.profile == 1 && batteryWarm -> 60
        else -> WallpaperCadence.target(economy, balanced, thermal >= PowerManager.THERMAL_STATUS_MODERATE)
    }
    fun wallpaperCaptureFps() = minOf(glassFps(), wallpaperTargetFps())
    // Limit copied backdrop frames separately. Compositor-driven glass and
    // position/shape animation still follow the display refresh rate.
    fun captureFps()=minOf(glassFps(),when {
        economy->30
        thermal>=PowerManager.THERMAL_STATUS_MODERATE || balanced->45
        settings.highRefreshPacing->120
        quality->90
        else->60
    })
    fun describe()="profile=${settings.profile}, economy=$economy, saver=$saver, thermal=$thermal, sourceHeight=$sourceHeight, alert=${alertWidth}px/$alertFps FPS, lightDrawer=$lightDrawer"
    fun update(context:Context,values:Bundle):Boolean {
        val previous=budget()
        settings=Settings(values.getInt("performance_profile",0).coerceIn(0,3),
            values.getBoolean("performance_light_drawer",false),values.getBoolean("performance_live_transition_glass",false),
            values.getBoolean("performance_high_refresh_pacing",false), values.getBoolean("performance_ltpo_idle",true))
        updateDisplayTracking(context)
        if(!bound){
            bound=true
            val c=context.applicationContext ?: context
            val power=c.getSystemService(Context.POWER_SERVICE) as? PowerManager
            saver=power?.isPowerSaveMode ?: false;thermal=power?.currentThermalStatus ?: 0
            val manager=c.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            val info=ActivityManager.MemoryInfo();manager?.getMemoryInfo(info)
            small=manager?.isLowRamDevice==true || info.totalMem in 1..(6L*1024*1024*1024)
            ContextCompat.registerReceiver(c,object:BroadcastReceiver(){
                override fun onReceive(context:Context?,intent:Intent?){
                    val old=budget()
                    saver=power?.isPowerSaveMode ?: false
                    refresh(old)
                }
            },IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED),ContextCompat.RECEIVER_NOT_EXPORTED)
            ContextCompat.registerReceiver(c, object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    val temperature = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) ?: return
                    if (temperature !in 0..800) return
                    // Some firmware reports thermal status NONE while the battery is warm.
                    val next = if (batteryWarm) temperature >= 390 else temperature >= 420
                    if (next == batteryWarm) return
                    val old = budget()
                    batteryWarm = next
                    refresh(old)
                }
            }, IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
            power?.addThermalStatusListener(c.mainExecutor){next->
                if(thermal!=next){
                    val old=budget()
                    thermal=next
                    refresh(old)
                }
            }
        }
        val next=budget()
        if(WallpaperHelper.appContext!=null && previous.economy!=next.economy)
            com.cosmod.launcherglass.xposed.IconMaterialRenderer.updateCacheBudget(next.economy)
        return previous!=next
    }
    private fun refresh(previous:CaptureBudget){
        val next=budget()
        if(previous==next)return
        if(WallpaperHelper.appContext!=null){
            if(previous.economy!=next.economy)
                com.cosmod.launcherglass.xposed.IconMaterialRenderer.updateCacheBudget(next.economy)
            WallpaperHelper.invalidate()
            com.cosmod.launcherglass.xposed.IconGlassHook.invalidateShaders()
            com.cosmod.launcherglass.xposed.IconGlassHook.invalidateActiveIcons()
        }
    }
}
