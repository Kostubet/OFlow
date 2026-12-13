package com.cosmod.launcherglass.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraDefaultGalleryTest {
    @Test
    fun `detects stock camera gallery launch intents across firmware variants`() {
        assertTrue(
            CameraDefaultGallery.isStockGalleryLaunch(
                action = CameraDefaultGallery.ACTION_REVIEW,
                packageName = "com.coloros.gallery3d",
                mediaFrom = null,
            )
        )
        assertTrue(
            CameraDefaultGallery.isStockGalleryLaunch(
                action = "android.intent.action.VIEW",
                packageName = "com.oplus.gallery.base",
                mediaFrom = "from_camera",
            )
        )
        assertTrue(
            CameraDefaultGallery.isStockGalleryLaunch(
                action = "android.intent.action.VIEW",
                packageName = null,
                mediaFrom = "from_camera",
            )
        )
    }

    @Test
    fun `ignores non-gallery or external view intents`() {
        assertFalse(
            CameraDefaultGallery.isStockGalleryLaunch(
                action = "android.intent.action.VIEW",
                packageName = "com.coloros.gallery3d",
                mediaFrom = null,
            )
        )
        assertFalse(
            CameraDefaultGallery.isStockGalleryLaunch(
                action = "android.intent.action.VIEW",
                packageName = "com.google.android.apps.photos",
                mediaFrom = "from_camera",
            )
        )
        assertFalse(
            CameraDefaultGallery.isStockGalleryLaunch(
                action = "android.intent.action.SEND",
                packageName = "com.coloros.gallery3d",
                mediaFrom = "from_camera",
            )
        )
    }

    @Test
    fun `normalizes or infers media mime type`() {
        assertEquals(
            "image/jpeg",
            CameraDefaultGallery.normalizedMimeType(" image/jpeg ", "content://media/external/images/media/1"),
        )
        assertEquals(
            "video/*",
            CameraDefaultGallery.normalizedMimeType("", "content://media/external/video/media/42"),
        )
        assertEquals(
            "image/*",
            CameraDefaultGallery.normalizedMimeType(null, "content://media/external/images/media/99"),
        )
        assertNull(
            CameraDefaultGallery.normalizedMimeType(null, "content://com.oplus.camera.provider/item/1"),
        )
    }
}
