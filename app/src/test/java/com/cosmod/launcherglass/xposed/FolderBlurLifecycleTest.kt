package com.cosmod.launcherglass.xposed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FolderBlurLifecycleTest {
    class LegacyController {
        val events = mutableListOf<String>()
        fun unRegisterBlurTransitionAnim() { events.add("unregister") }
        fun recycle() { events.add("recycle") }
    }

    class UnknownController {
        var recycled = false
        fun recycle() { recycled = true }
    }

    @Test fun folderBlurReleasesLegacySubscriptionBeforeProducer() {
        val controller = LegacyController()
        assertTrue(FolderBlurLifecycle.retire(controller))
        assertEquals(listOf("unregister", "recycle"), controller.events)
    }

    @Test fun unknownControllerKeepsItsProducer() {
        val controller = UnknownController()
        assertFalse(FolderBlurLifecycle.retire(controller))
        assertFalse(controller.recycled)
    }
}
