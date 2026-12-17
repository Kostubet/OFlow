package com.kostubet.cpi.design

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FunctionPreviewCatalogTest {
    @Test
    fun visualSectionsMapToDedicatedNativePreviewKinds() {
        assertEquals(FunctionPreviewKind.Folder, functionPreviewKind("folders"))
        assertEquals(FunctionPreviewKind.Folder, functionPreviewKind("folders-style"))
        assertEquals(FunctionPreviewKind.Folder, functionPreviewKind("folders-colors"))
        assertEquals(FunctionPreviewKind.Widgets, functionPreviewKind("widgets"))
        assertEquals(FunctionPreviewKind.Dock, functionPreviewKind("dock"))
        assertEquals(FunctionPreviewKind.Dock, functionPreviewKind("dock-style"))
        assertEquals(FunctionPreviewKind.ShadeNotifications, functionPreviewKind("notifications"))
        assertEquals(FunctionPreviewKind.Shade, functionPreviewKind("shade"))
        assertEquals(FunctionPreviewKind.Shade, functionPreviewKind("flex-grid"))
        assertEquals(FunctionPreviewKind.Lock, functionPreviewKind("lock"))
        assertEquals(FunctionPreviewKind.Banner, functionPreviewKind("banners-style"))
        assertEquals(FunctionPreviewKind.Live, functionPreviewKind("live"))
        assertEquals(FunctionPreviewKind.Volume, functionPreviewKind("volume-colors"))
        assertEquals(FunctionPreviewKind.Glass, functionPreviewKind("glass"))
    }

    @Test
    fun nonVisualSectionsDoNotEmitPlaceholderPreviews() {
        val nonVisual = listOf(
            "drawer-folders",
            "camera",
            "app-menu",
            "light",
            "haptic",
            "motion",
            "classic-motion",
            "status-bar",
            "sidebar",
            "performance",
            "import-config",
            "export-config",
            "presets",
            "community",
            "settings",
            "about",
        )
        for (page in nonVisual) {
            assertNull("Unexpected preview for $page", functionPreviewKind(page))
        }
    }
}
