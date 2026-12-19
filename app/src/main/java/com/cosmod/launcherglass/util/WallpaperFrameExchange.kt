package com.cosmod.launcherglass.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.hardware.HardwareBuffer
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.os.Parcel
import android.os.SystemClock
import com.cosmod.launcherglass.ui.SettingsProvider
import java.util.concurrent.Executors

/** Publishes a live workspace wallpaper buffer to the module in SystemUI. */
internal object WallpaperFrameExchange {
    const val REGISTER = "registerWorkspaceWallpaper"
    const val LOOKUP = "lookupWorkspaceWallpaper"
    const val LAUNCHER = "com.android.launcher"
    const val SYSTEM_UI = "com.android.systemui"
    const val BINDER = "workspace_wallpaper"
    private const val DESCRIPTOR = "com.kostubet.cpi.WorkspaceWallpaper"
    private const val TRANSACTION = IBinder.FIRST_CALL_TRANSACTION
    private const val MAX_AGE_MS = 75L
    private const val ACTIVE_HOLD_MS = 175L
    private const val LOOKUP_RETRY_MS = 250L

    // This field lives in SettingsProvider's process. It carries a binder, never pixels.
    @Volatile var registeredSource: IBinder? = null

    data class SourceFrame(
        val bitmap: Bitmap,
        val width: Int,
        val height: Int,
        val rotation: Int,
        val timestamp: Long = SystemClock.uptimeMillis(),
        val serial: Long = System.nanoTime(),
    )

    class Source(
        private val context: Context,
        private val idle: () -> Boolean,
        private val visible: () -> Boolean,
    ) : Binder() {
        @Volatile var latest: SourceFrame? = null
        private val systemUiUid = runCatching { context.packageManager.getPackageUid(SYSTEM_UI, 0) }.getOrNull()

        private var announceAt = 0L

        fun offer(frame: SourceFrame) {
            latest = frame
            if (frame.timestamp < announceAt) return
            announceAt = frame.timestamp + 5000L
            registration.execute {
                runCatching {
                    context.contentResolver.call(SettingsProvider.CONTENT_URI, REGISTER, null, Bundle().apply {
                        putBinder(BINDER, this@Source)
                    })
                    GlassLogger.limited("WallpaperExchange", "registered") { "Launcher wallpaper source registered" }
                }.onFailure { error ->
                    GlassLogger.limited("WallpaperExchange", "registration-failed") { "Wallpaper registration failed: ${error.message}" }
                }
            }
        }

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != TRANSACTION || reply == null) return super.onTransact(code, data, reply, flags)
            data.enforceInterface(DESCRIPTOR)
            val caller = Binder.getCallingUid()
            if (caller != systemUiUid && context.packageManager.getPackagesForUid(caller)?.contains(SYSTEM_UI) != true) {
                throw SecurityException("SystemUI wallpaper reader required")
            }
            val rotation = data.readInt()
            val previousSerial = data.readLong()
            val frame = latest?.takeIf { it.rotation == rotation && visible() }
            val now = SystemClock.uptimeMillis()
            val fresh = frame?.takeIf { isFresh(now, it.timestamp, it.rotation, rotation, idle()) }
            val keep = frame != null && canHold(now, frame.timestamp, frame.serial, previousSerial)
            val buffer = fresh?.takeIf { previousSerial != it.serial }?.let {
                runCatching { it.bitmap.hardwareBuffer }.getOrNull()
            }
            buffer.use {
                when {
                    keep -> reply.writeInt(1)
                    fresh == null -> reply.writeInt(0)
                    buffer == null -> reply.writeInt(0)
                    else -> {
                        reply.writeInt(2)
                        reply.writeInt(fresh.width)
                        reply.writeInt(fresh.height)
                        reply.writeLong(fresh.timestamp)
                        reply.writeLong(fresh.serial)
                        reply.writeInt(fresh.bitmap.colorSpace?.id ?: -1)
                        reply.writeTypedObject(buffer, 0)
                    }
                }
            }
            return true
        }
    }

    sealed interface Sample {
        data object Unavailable : Sample
        data object Unchanged : Sample
        data class Ready(val frame: SourceFrame) : Sample
    }

    class Reader {
        private var source: IBinder? = null
        private var retryAt = 0L

        /** Called on the alert capture worker. Only SystemUI can resolve the source. */
        fun read(context: Context, rotation: Int, previousSerial: Long): Sample {
            val now = SystemClock.uptimeMillis()
            val remote = source ?: run {
                if (now < retryAt) return Sample.Unavailable
                retryAt = now + LOOKUP_RETRY_MS
                runCatching {
                    context.contentResolver.call(SettingsProvider.CONTENT_URI, LOOKUP, null, null)?.getBinder(BINDER)
                }.onFailure { error ->
                    GlassLogger.limited("WallpaperExchange", "lookup-failed") { "Wallpaper lookup failed: ${error.message}" }
                }.getOrNull()?.also { source = it } ?: run {
                    GlassLogger.limited("WallpaperExchange", "no-source") { "Launcher wallpaper source not yet available" }
                    return Sample.Unavailable
                }
            }
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            return try {
                data.writeInterfaceToken(DESCRIPTOR)
                data.writeInt(rotation)
                data.writeLong(previousSerial)
                if (!remote.transact(TRANSACTION, data, reply, 0)) return Sample.Unavailable
                when (reply.readInt()) {
                    1 -> Sample.Unchanged
                    2 -> {
                        val width = reply.readInt()
                        val height = reply.readInt()
                        val timestamp = reply.readLong()
                        val serial = reply.readLong()
                        val colorId = reply.readInt()
                        val buffer = reply.readTypedObject(HardwareBuffer.CREATOR) ?: return Sample.Unavailable
                        val bitmap = buffer.use { Bitmap.wrapHardwareBuffer(it, colors[colorId]) }
                            ?: return Sample.Unavailable
                        Sample.Ready(SourceFrame(bitmap, width, height, rotation, timestamp, serial))
                    }
                    else -> {
                        if (now >= retryAt) source = null
                        Sample.Unavailable
                    }
                }
            } catch (error: Exception) {
                GlassLogger.limited("WallpaperExchange", "read-failed") { "Wallpaper buffer read failed: ${error.message}" }
                source = null
                Sample.Unavailable
            } finally {
                reply.recycle()
                data.recycle()
            }
        }
    }

    internal fun isFresh(
        now: Long, timestamp: Long, rotation: Int, expectedRotation: Int, idle: Boolean = false,
    ): Boolean {
        val maxAge = if (idle) WallpaperMirrorCapture.IDLE_INTERVAL_MS + 55L else MAX_AGE_MS
        return rotation == expectedRotation && now - timestamp in 0..maxAge
    }

    // Keep a frame already on the screen through a brief gap. A stale frame
    // must not start a new wallpaper stream, or survive a visibility change.
    internal fun canHold(now: Long, timestamp: Long, serial: Long, previousSerial: Long): Boolean =
        serial == previousSerial && previousSerial != 0L && now - timestamp in 0..ACTIVE_HOLD_MS

    private val colors by lazy {
        ColorSpace.Named.values().mapNotNull { name ->
            runCatching { ColorSpace.get(name) }.getOrNull()?.let { it.id to it }
        }.toMap()
    }
    private val registration = Executors.newSingleThreadExecutor()
}
