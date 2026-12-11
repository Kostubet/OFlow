package com.kostubet.cpi.design

internal enum class FunctionPreviewKind {
    Folder, Widgets, Dock, ShadeNotifications,
    Shade, Lock, Camera, Glass,
}

private val functionScenes = mapOf(
    "folders" to FunctionPreviewKind.Folder,
    "widgets" to FunctionPreviewKind.Widgets,
    "dock" to FunctionPreviewKind.Dock,
    "notifications" to FunctionPreviewKind.ShadeNotifications,
    "shade" to FunctionPreviewKind.Shade,
    "flex-grid" to FunctionPreviewKind.Shade,
    "lock" to FunctionPreviewKind.Lock,
    "camera" to FunctionPreviewKind.Camera,
    "glass" to FunctionPreviewKind.Glass,
)

internal fun functionPreviewBase(pageId: String): String =
    pageId.removeSuffix("-colors").removeSuffix("-style")

internal fun functionPreviewKind(pageId: String): FunctionPreviewKind? = functionScenes[functionPreviewBase(pageId)]
