package com.cosmod.launcherglass.camera

/** Helpers for redirecting stock camera thumbnail gallery launches to the system default gallery. */
internal object CameraDefaultGallery {
    const val ACTION_REVIEW = "com.android.camera.action.REVIEW"
    private const val ACTION_VIEW = "android.intent.action.VIEW"
    private const val MEDIA_FROM_CAMERA = "from_camera"
    private val STOCK_GALLERY_PACKAGES = setOf(
        "com.coloros.gallery3d",
        "com.oneplus.gallery",
        "com.oplus.gallery.base",
        "com.oplus.gallery3d",
    )

    fun isStockGalleryLaunch(action: String?, packageName: String?, mediaFrom: String?): Boolean {
        if (action == ACTION_REVIEW) return true
        return action == ACTION_VIEW && mediaFrom == MEDIA_FROM_CAMERA &&
            (packageName == null || packageName in STOCK_GALLERY_PACKAGES)
    }

    fun normalizedMimeType(mimeType: String?, uriString: String?): String? {
        val trimmed = mimeType?.trim()?.takeIf { it.isNotEmpty() }
        if (trimmed != null) return trimmed
        val uri = uriString ?: return null
        return when {
            uri.contains("/video/", ignoreCase = true) -> "video/*"
            uri.contains("/images/", ignoreCase = true) || uri.contains("/image/", ignoreCase = true) -> "image/*"
            else -> null
        }
    }
}
