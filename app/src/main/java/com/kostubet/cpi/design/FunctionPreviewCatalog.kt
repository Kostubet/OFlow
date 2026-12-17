package com.kostubet.cpi.design

internal enum class FunctionPreviewKind {
    Folder, Widgets, Dock, ShadeNotifications,
    Shade, Lock, Camera, Glass, Banner, Live, Volume,
}

private val functionScenes = mapOf(
    "folders" to FunctionPreviewKind.Folder,
    "widgets" to FunctionPreviewKind.Widgets,
    "dock" to FunctionPreviewKind.Dock,
    "notifications" to FunctionPreviewKind.ShadeNotifications,
    "shade" to FunctionPreviewKind.Shade,
    "flex-grid" to FunctionPreviewKind.Shade,
    "banners" to FunctionPreviewKind.Banner,
    "live" to FunctionPreviewKind.Live,
    "volume" to FunctionPreviewKind.Volume,
    "lock" to FunctionPreviewKind.Lock,
    "glass" to FunctionPreviewKind.Glass,
)

internal fun functionPreviewBase(pageId: String): String =
    pageId.removeSuffix("-colors").removeSuffix("-style")

internal fun functionPreviewKind(pageId: String): FunctionPreviewKind? = functionScenes[functionPreviewBase(pageId)]
