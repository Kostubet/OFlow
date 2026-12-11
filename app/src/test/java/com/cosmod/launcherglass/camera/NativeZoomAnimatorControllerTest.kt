package com.cosmod.launcherglass.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln

class NativeZoomAnimatorControllerTest {
    private class FakeInterpolator(val name: String, val eval: (Double) -> Double)

    private class FakeZoomAnimatorHandle(
        private val clearListenersOnStart: Boolean = false,
    ) : ZoomAnimatorHandle<FakeInterpolator?> {
        override val key: Any = this
        override var isStarted: Boolean = false
        override var repeatCount: Int = 0
        override var propertyValueCount: Int = 1
        override var initialValue: Any? = null
        override var durationMs: Long = 300L
        override var interpolator: FakeInterpolator? = null

        var startValue: Float = 1f
        var endValue: Float = 1f
        private val listeners = mutableListOf<() -> Unit>()
        private var currentListener: (() -> Unit)? = null

        val attachedListenerCount: Int
            get() = listeners.size

        fun prepareBeforeStart(
            start: Float,
            target: Float,
            stockDuration: Long? = null,
            stockInterpolator: FakeInterpolator? = null,
            resetInterpolator: Boolean = stockInterpolator != null,
            staleInitialAnimated: Any? = initialValue,
        ) {
            if (clearListenersOnStart) {
                listeners.clear()
                currentListener = null
            }
            startValue = start
            endValue = target
            if (stockDuration != null) durationMs = stockDuration
            if (resetInterpolator) interpolator = stockInterpolator
            initialValue = staleInitialAnimated
        }

        fun commitStart() {
            initialValue = startValue
            isStarted = true
        }

        fun startStock(
            start: Float,
            target: Float,
            stockDuration: Long,
            stockInterpolator: FakeInterpolator?,
            initialAnimated: Any? = start,
        ) {
            if (clearListenersOnStart) {
                listeners.clear()
                currentListener = null
            }
            startValue = start
            endValue = target
            durationMs = stockDuration
            interpolator = stockInterpolator
            initialValue = initialAnimated
            isStarted = true
        }

        fun captureListenersSnapshot(): List<() -> Unit> = listeners.toList()

        fun evaluateAt(linearProgress: Double): Double {
            val fraction = interpolator?.eval?.invoke(linearProgress) ?: linearProgress.coerceIn(0.0, 1.0)
            return startValue + (endValue - startValue) * fraction
        }

        fun complete() {
            isStarted = false
            for (listener in captureListenersSnapshot()) listener.invoke()
        }

        fun cancel() {
            isStarted = false
            // Android Animator fires both onAnimationCancel and onAnimationEnd on cancel.
            val snapshot = captureListenersSnapshot()
            for (listener in snapshot) listener.invoke()
            for (listener in snapshot) listener.invoke()
        }

        override fun attachFinishListener(onFinished: () -> Unit) {
            val existing = currentListener
            if (existing != null) listeners.remove(existing)
            currentListener = onFinished
            listeners += onFinished
        }

        override fun detachFinishListener() {
            val existing = currentListener ?: return
            listeners.remove(existing)
            currentListener = null
        }
    }

    private fun newController(
        restoredHosts: MutableList<Any> = mutableListOf(),
    ): NativeZoomAnimatorController<FakeInterpolator?> = NativeZoomAnimatorController(
        isOwnInterpolator = { it?.name == "photo" },
        onRestored = { restoredHosts += it },
    )

    @Test
    fun appliesLogRatioPhotoPhysicsAcrossAllCrossLensDirectionsAndRestoresStockBaseline() {
        val stockInterp = FakeInterpolator("stock") { it }
        val host = Any()
        val directions = listOf(
            3.0f to 1.0f,
            3.0f to 0.6f,
            1.0f to 0.6f,
            0.6f to 1.0f,
            0.6f to 3.0f,
            1.0f to 3.0f,
        )
        for ((start, target) in directions) {
            val restoredHosts = mutableListOf<Any>()
            val controller = newController(restoredHosts)
            val handle = FakeZoomAnimatorHandle()

            controller.restoreBeforeStart(handle)
            handle.startStock(start, target, stockDuration = 350L, stockInterpolator = stockInterp)
            val applied = controller.applyAfterStart(handle, host, start.toDouble(), target.toDouble()) { mode ->
                FakeInterpolator("photo") { t -> mode.evaluate(t) }
            }

            assertTrue("Expected override for $start->$target", applied)
            assertTrue(controller.hasActiveOverrideFor(host))
            assertEquals(photoZoomDurationMs(start.toDouble(), target.toDouble()), handle.durationMs)
            assertEquals(1, handle.attachedListenerCount)

            assertPhotoTrajectory(handle, start, target)

            handle.complete()
            assertFalse(controller.hasActiveOverride())
            assertEquals(350L, handle.durationMs)
            assertSame(stockInterp, handle.interpolator)
            assertEquals(0, handle.attachedListenerCount)
            assertEquals(listOf(host), restoredHosts)
        }
    }

    @Test
    fun applyBeforeStartAppliesPhotoCurveAcrossAllThreeModulesIgnoringStaleAnimatedValue() {
        val stockInterp = FakeInterpolator("stock") { it }
        val host = Any()
        val handle = FakeZoomAnimatorHandle()
        val restoredHosts = mutableListOf<Any>()
        val controller = newController(restoredHosts)

        val directions = listOf(
            3.0f to 1.0f,
            3.0f to 0.6f,
            1.0f to 0.6f,
            0.6f to 1.0f,
            0.6f to 3.0f,
            1.0f to 3.0f,
        )
        for ((index, pair) in directions.withIndex()) {
            val (start, target) = pair
            // Prior run may leave isStarted=false and stale animatedValue from an unrelated ratio.
            handle.isStarted = false
            handle.prepareBeforeStart(
                start = start,
                target = target,
                stockDuration = 340L,
                stockInterpolator = stockInterp,
                staleInitialAnimated = 99.0f,
            )

            val applied = controller.applyBeforeStart(
                handle = handle,
                host = host,
                start = start.toDouble(),
                target = target.toDouble(),
                mode = PhotoInterpolatorMode.LogRatio(start.toDouble(), target.toDouble()),
            ) { mode ->
                FakeInterpolator("photo") { t -> mode.evaluate(t) }
            }

            assertTrue("Expected applyBeforeStart override for $start->$target", applied)
            assertEquals(photoZoomDurationMs(start.toDouble(), target.toDouble()), handle.durationMs)
            assertEquals("photo", handle.interpolator?.name)
            assertEquals(1, handle.attachedListenerCount)

            handle.commitStart()
            assertPhotoTrajectory(handle, start, target)

            handle.complete()
            assertFalse(controller.hasActiveOverride())
            assertEquals(340L, handle.durationMs)
            assertSame(stockInterp, handle.interpolator)
            assertEquals(0, handle.attachedListenerCount)
            assertEquals(index + 1, restoredHosts.size)
        }
    }

    @Test
    fun duplicateTapOrEarlyExitWithoutStartKeepsRunningPhotoCurveIntact() {
        val stockInterp = FakeInterpolator("stock") { it }
        val host = Any()
        val restoredHosts = mutableListOf<Any>()
        val controller = newController(restoredHosts)
        val handle = FakeZoomAnimatorHandle()

        handle.prepareBeforeStart(
            start = 3.0f,
            target = 0.6f,
            stockDuration = 300L,
            stockInterpolator = stockInterp,
        )
        val mode = PhotoInterpolatorMode.LogRatio(3.0, 0.6)
        assertTrue(
            controller.applyBeforeStart(handle, host, 3.0, 0.6, mode) { m ->
                FakeInterpolator("photo") { t -> m.evaluate(t) }
            },
        )
        handle.commitStart()
        val activeInterp = handle.interpolator
        val activeDuration = handle.durationMs

        // Duplicate tap / early exit from f.a never invokes ValueAnimator.start(), so applyBeforeStart
        // is never triggered for a new run — the active curve must remain undisturbed.
        assertTrue(controller.hasActiveOverrideFor(host))
        assertSame(activeInterp, handle.interpolator)
        assertEquals(activeDuration, handle.durationMs)
        assertEquals(1, handle.attachedListenerCount)

        handle.complete()
        assertFalse(controller.hasActiveOverride())
        assertSame(stockInterp, handle.interpolator)
        assertEquals(300L, handle.durationMs)
        assertEquals(1, restoredHosts.size)
    }

    @Test
    fun rapidRetargetAndLateCallbackFromPreviousRunKeepNewRunOwnershipAndRestoreOriginalStock() {
        for (clearOnStart in listOf(false, true)) {
            for (stockResetsInPrepare in listOf(false, true)) {
                val stockInterp = FakeInterpolator("stock") { it }
                val restoredHosts = mutableListOf<Any>()
                val controller = newController(restoredHosts)
                val handle = FakeZoomAnimatorHandle(clearListenersOnStart = clearOnStart)
                val host = Any()

                // Run 1: 3x -> 1x
                handle.prepareBeforeStart(
                    start = 3.0f,
                    target = 1.0f,
                    stockDuration = 320L,
                    stockInterpolator = stockInterp,
                )
                assertTrue(
                    controller.applyBeforeStart(
                        handle,
                        host,
                        3.0,
                        1.0,
                        PhotoInterpolatorMode.LogRatio(3.0, 1.0),
                    ) { m -> FakeInterpolator("photo") { t -> m.evaluate(t) } },
                )
                handle.commitStart()
                val run1Snapshot = handle.captureListenersSnapshot()

                // Run 2 (rapid retarget in flight): 2.2x -> 0.6x
                handle.prepareBeforeStart(
                    start = 2.2f,
                    target = 0.6f,
                    stockDuration = if (stockResetsInPrepare) 320L else null,
                    stockInterpolator = stockInterp,
                    resetInterpolator = stockResetsInPrepare,
                    staleInitialAnimated = 3.0f,
                )
                assertTrue(
                    controller.applyBeforeStart(
                        handle,
                        host,
                        2.2,
                        0.6,
                        PhotoInterpolatorMode.LogRatio(2.2, 0.6),
                    ) { m -> FakeInterpolator("photo") { t -> m.evaluate(t) } },
                )
                handle.commitStart()
                val run2Snapshot = handle.captureListenersSnapshot()

                // Late cancel+end callbacks from Run 1 arrive AFTER Run 2 has started: must be ignored!
                for (late in run1Snapshot) late.invoke()
                for (late in run1Snapshot) late.invoke()
                assertTrue(controller.hasActiveOverrideFor(host))
                assertEquals("photo", handle.interpolator?.name)
                assertEquals(photoZoomDurationMs(2.2, 0.6), handle.durationMs)
                assertTrue(restoredHosts.isEmpty())

                // Run 3 (rapid reversal): 1.1x -> 3.0x
                handle.prepareBeforeStart(
                    start = 1.1f,
                    target = 3.0f,
                    stockDuration = if (stockResetsInPrepare) 320L else null,
                    stockInterpolator = stockInterp,
                    resetInterpolator = stockResetsInPrepare,
                    staleInitialAnimated = 2.2f,
                )
                assertTrue(
                    controller.applyBeforeStart(
                        handle,
                        host,
                        1.1,
                        3.0,
                        PhotoInterpolatorMode.LogRatio(1.1, 3.0),
                    ) { m -> FakeInterpolator("photo") { t -> m.evaluate(t) } },
                )
                handle.commitStart()

                // Late callbacks from Run 2 arrive after Run 3 started: must also be ignored!
                for (late in run2Snapshot) late.invoke()
                assertTrue(controller.hasActiveOverrideFor(host))
                assertEquals("photo", handle.interpolator?.name)
                assertEquals(photoZoomDurationMs(1.1, 3.0), handle.durationMs)
                assertTrue(restoredHosts.isEmpty())

                assertPhotoTrajectory(handle, 1.1f, 3.0f)

                handle.complete()
                assertFalse(controller.hasActiveOverride())
                assertEquals(320L, handle.durationMs)
                assertSame(stockInterp, handle.interpolator)
                assertEquals(0, handle.attachedListenerCount)
                assertEquals(listOf(host), restoredHosts)
            }
        }
    }

    @Test
    fun reentrantEndListenerStartingNextRunIsNotClobberedByStaleCallback() {
        val stockInterp = FakeInterpolator("stock") { it }
        val restoredHosts = mutableListOf<Any>()
        val controller = newController(restoredHosts)
        val handle = FakeZoomAnimatorHandle()
        val host = Any()

        // Run 1 starts.
        handle.prepareBeforeStart(3.0f, 1.0f, stockDuration = 300L, stockInterpolator = stockInterp)
        assertTrue(
            controller.applyBeforeStart(
                handle,
                host,
                3.0,
                1.0,
                PhotoInterpolatorMode.LogRatio(3.0, 1.0),
            ) { m -> FakeInterpolator("photo") { t -> m.evaluate(t) } },
        )
        handle.commitStart()
        val run1Snapshot = handle.captureListenersSnapshot()

        // Simulate Android's cloned mListeners loop on endAnimation():
        // Stock's own end listener runs first and synchronously starts Run 2 (1.0x -> 0.6x)
        // on the same reused animator BEFORE Run 1's CPI listener in the same snapshot executes.
        handle.prepareBeforeStart(1.0f, 0.6f, stockDuration = 300L, stockInterpolator = stockInterp)
        assertTrue(
            controller.applyBeforeStart(
                handle,
                host,
                1.0,
                0.6,
                PhotoInterpolatorMode.LogRatio(1.0, 0.6),
            ) { m -> FakeInterpolator("photo") { t -> m.evaluate(t) } },
        )
        handle.commitStart()

        // Now Run 1's stale listener from the cloned snapshot fires: must NOT clobber Run 2!
        for (stale in run1Snapshot) stale.invoke()

        assertTrue(controller.hasActiveOverrideFor(host))
        assertEquals("photo", handle.interpolator?.name)
        assertEquals(photoZoomDurationMs(1.0, 0.6), handle.durationMs)
        assertTrue(restoredHosts.isEmpty())

        // Run 2 finishes normally and restores original stock baseline.
        handle.complete()
        assertFalse(controller.hasActiveOverride())
        assertSame(stockInterp, handle.interpolator)
        assertEquals(300L, handle.durationMs)
        assertEquals(listOf(host), restoredHosts)
    }

    @Test
    fun restoreBeforeStartAndLifecycleExitsPreserveFreshStockConfigAndIgnoreLateCallbacks() {
        val videoStockInterp = FakeInterpolator("videoStock") { it }
        val photoStockInterp = FakeInterpolator("photoStock") { it }
        val restoredHosts = mutableListOf<Any>()
        val controller = newController(restoredHosts)
        val handle = FakeZoomAnimatorHandle()
        val host = Any()

        // 1. Video transition starts, then user switches to Photo mode where stock configures its own
        // interpolator & duration (even if duration happens to equal our 500ms) before start().
        handle.prepareBeforeStart(3.0f, 1.0f, stockDuration = 300L, stockInterpolator = videoStockInterp)
        assertTrue(
            controller.applyBeforeStart(
                handle,
                host,
                3.0,
                1.0,
                PhotoInterpolatorMode.LogRatio(3.0, 1.0),
            ) { m -> FakeInterpolator("photo") { t -> m.evaluate(t) } },
        )
        handle.commitStart()
        val staleVideoSnapshot = handle.captureListenersSnapshot()

        handle.prepareBeforeStart(
            start = 1.0f,
            target = 3.0f,
            stockDuration = 500L,
            stockInterpolator = photoStockInterp,
        )
        controller.restoreBeforeStart(handle)
        assertFalse(controller.hasActiveOverride())
        assertSame(photoStockInterp, handle.interpolator)
        assertEquals(500L, handle.durationMs)
        assertEquals(0, handle.attachedListenerCount)
        for (stale in staleVideoSnapshot) stale.invoke()
        assertSame(photoStockInterp, handle.interpolator)
        assertTrue(restoredHosts.isEmpty())

        // 2. Rejected applyBeforeStart on an already-active animator restores stock cleanly
        // so the previous override does not leak into the unsupported run.
        handle.prepareBeforeStart(3.0f, 1.0f, stockDuration = 300L, stockInterpolator = videoStockInterp)
        assertTrue(
            controller.applyBeforeStart(
                handle,
                host,
                3.0,
                1.0,
                PhotoInterpolatorMode.LogRatio(3.0, 1.0),
            ) { m -> FakeInterpolator("photo") { t -> m.evaluate(t) } },
        )
        handle.commitStart()
        handle.repeatCount = 1
        assertFalse(
            controller.applyBeforeStart(
                handle,
                host,
                1.0,
                0.6,
                PhotoInterpolatorMode.LogRatio(1.0, 0.6),
            ) { m -> FakeInterpolator("photo") { t -> m.evaluate(t) } },
        )
        assertFalse(controller.hasActiveOverride())
        assertSame(videoStockInterp, handle.interpolator)
        assertEquals(300L, handle.durationMs)
        assertEquals(0, handle.attachedListenerCount)
        handle.repeatCount = 0

        // 3. restoreForHost / restoreAll clear active state and ignore subsequent late callbacks.
        handle.prepareBeforeStart(1.0f, 0.6f, stockDuration = 300L, stockInterpolator = videoStockInterp)
        assertTrue(
            controller.applyBeforeStart(
                handle,
                host,
                1.0,
                0.6,
                PhotoInterpolatorMode.LogRatio(1.0, 0.6),
            ) { m -> FakeInterpolator("photo") { t -> m.evaluate(t) } },
        )
        handle.commitStart()
        val pausedSnapshot = handle.captureListenersSnapshot()
        assertTrue(controller.restoreForHost(host))
        assertFalse(controller.hasActiveOverride())
        assertSame(videoStockInterp, handle.interpolator)
        assertEquals(300L, handle.durationMs)
        for (late in pausedSnapshot) late.invoke()
        assertTrue(restoredHosts.isEmpty())

        handle.prepareBeforeStart(0.6f, 3.0f, stockDuration = 300L, stockInterpolator = videoStockInterp)
        assertTrue(
            controller.applyBeforeStart(
                handle,
                host,
                0.6,
                3.0,
                PhotoInterpolatorMode.LogRatio(0.6, 3.0),
            ) { m -> FakeInterpolator("photo") { t -> m.evaluate(t) } },
        )
        handle.commitStart()
        controller.restoreAll()
        assertFalse(controller.hasActiveOverride())
        assertSame(videoStockInterp, handle.interpolator)
        assertEquals(300L, handle.durationMs)
    }

    @Test
    fun rapidRepeatedSwitchesPreserveOriginalStockBaselineAndAvoidListenerLeaks() {
        for (clearOnStart in listOf(false, true)) {
            val stockInterp = FakeInterpolator("stock") { it }
            val restoredHosts = mutableListOf<Any>()
            val controller = newController(restoredHosts)
            val handle = FakeZoomAnimatorHandle(clearListenersOnStart = clearOnStart)
            val host = Any()

            val sequence = listOf(
                3.0f to 1.0f,
                2.4f to 0.6f,
                1.1f to 3.0f,
                2.2f to 1.0f,
            )
            for ((index, pair) in sequence.withIndex()) {
                val (start, target) = pair
                controller.restoreBeforeStart(handle)
                if (index > 0) {
                    assertSame("Stock baseline must be restored before next start", stockInterp, handle.interpolator)
                    assertEquals(320L, handle.durationMs)
                }

                handle.startStock(start, target, stockDuration = 320L, stockInterpolator = stockInterp)
                assertTrue(
                    controller.applyAfterStart(handle, host, start.toDouble(), target.toDouble()) { mode ->
                        FakeInterpolator("photo") { t -> mode.evaluate(t) }
                    },
                )
                assertEquals(1, handle.attachedListenerCount)
                assertEquals(photoZoomDurationMs(start.toDouble(), target.toDouble()), handle.durationMs)
            }

            handle.complete()
            assertFalse(controller.hasActiveOverride())
            assertEquals(320L, handle.durationMs)
            assertSame(stockInterp, handle.interpolator)
            assertEquals(0, handle.attachedListenerCount)
            assertEquals(listOf(host), restoredHosts)
        }
    }

    @Test
    fun lifecycleCancellationAndHostExitRestoreStockStateIdempotently() {
        val stockInterp = FakeInterpolator("stock") { it }
        val restoredHosts = mutableListOf<Any>()
        val controller = newController(restoredHosts)
        val handle = FakeZoomAnimatorHandle()
        val host = Any()

        // External cancel fires both cancel and end callbacks; restore must happen once cleanly.
        handle.startStock(3.0f, 0.6f, stockDuration = 360L, stockInterpolator = stockInterp)
        assertTrue(
            controller.applyAfterStart(handle, host, 3.0, 0.6) { mode ->
                FakeInterpolator("photo") { t -> mode.evaluate(t) }
            },
        )
        handle.cancel()
        assertFalse(controller.hasActiveOverride())
        assertEquals(360L, handle.durationMs)
        assertSame(stockInterp, handle.interpolator)
        assertEquals(0, handle.attachedListenerCount)
        assertEquals(1, restoredHosts.size)

        // Pause / session termination / settings toggle off via restoreForHost and restoreAll.
        handle.startStock(1.0f, 0.6f, stockDuration = 360L, stockInterpolator = stockInterp)
        assertTrue(
            controller.applyAfterStart(handle, host, 1.0, 0.6) { mode ->
                FakeInterpolator("photo") { t -> mode.evaluate(t) }
            },
        )
        assertTrue(controller.restoreForHost(host))
        assertFalse(controller.restoreForHost(Any()))
        assertFalse(controller.hasActiveOverride())
        assertEquals(360L, handle.durationMs)
        assertSame(stockInterp, handle.interpolator)
        assertEquals(0, handle.attachedListenerCount)

        handle.startStock(0.6f, 3.0f, stockDuration = 360L, stockInterpolator = stockInterp)
        assertTrue(
            controller.applyAfterStart(handle, host, 0.6, 3.0) { mode ->
                FakeInterpolator("photo") { t -> mode.evaluate(t) }
            },
        )
        controller.restoreAll()
        assertFalse(controller.hasActiveOverride())
        assertEquals(360L, handle.durationMs)
        assertSame(stockInterp, handle.interpolator)
        assertEquals(0, handle.attachedListenerCount)
    }

    @Test
    fun unconfirmedContractsLeaveStockAnimatorUntouched() {
        val stockInterp = FakeInterpolator("stock") { it }
        val host = Any()

        fun assertRejected(configure: (FakeZoomAnimatorHandle) -> Unit) {
            val controller = newController()
            val handle = FakeZoomAnimatorHandle()
            handle.startStock(3.0f, 1.0f, stockDuration = 300L, stockInterpolator = stockInterp)
            configure(handle)
            val beforeInterpolator = handle.interpolator
            val applied = controller.applyAfterStart(handle, host, 3.0, 1.0) { mode ->
                FakeInterpolator("photo") { t -> mode.evaluate(t) }
            }
            assertFalse(applied)
            assertFalse(controller.hasActiveOverride())
            assertEquals(0, handle.attachedListenerCount)
            assertSame(beforeInterpolator, handle.interpolator)
        }

        assertRejected { it.isStarted = false }
        assertRejected { it.repeatCount = 1 }
        assertRejected { it.propertyValueCount = 2 }
        assertRejected { it.durationMs = 0L }
        assertRejected { it.durationMs = 10_000L }
        assertRejected { it.initialValue = 123 }
        assertRejected { it.initialValue = 99.0f }
        assertRejected { it.interpolator = FakeInterpolator("photo") { t -> t } }
    }

    @Test
    fun normalizedLogAndDelayedStartAnimatorsUseDirectPhotoBezier() {
        val stockInterp = FakeInterpolator("stock") { it }
        val host = Any()
        for (initial in listOf<Any?>(0.0f, ln(3.0).toFloat(), null)) {
            val controller = newController()
            val handle = FakeZoomAnimatorHandle()
            handle.startStock(3.0f, 0.6f, stockDuration = 300L, stockInterpolator = stockInterp, initialAnimated = initial)
            val applied = controller.applyAfterStart(handle, host, 3.0, 0.6) { mode ->
                FakeInterpolator("photo") { t -> mode.evaluate(t) }
            }
            assertTrue("Expected DirectBezier acceptance for initial=$initial", applied)
            assertEquals(photoZoomEase(0.35), handle.interpolator!!.eval(0.35), 1e-7)
            handle.complete()
            assertSame(stockInterp, handle.interpolator)
        }
    }

    private fun assertPhotoTrajectory(handle: FakeZoomAnimatorHandle, start: Float, target: Float) {
        val direction = if (target > start) 1.0 else -1.0
        var previous = start.toDouble()
        for (step in 1..40) {
            val t = step / 40.0
            val actual = handle.evaluateAt(t)
            val expected = exp(ln(start.toDouble()) + (ln(target.toDouble()) - ln(start.toDouble())) * photoZoomEase(t))
            assertEquals("Continuous trajectory mismatch at $start->$target t=$t", expected, actual, 1e-5)
            assertTrue("Direction reversed at $start->$target t=$t", (actual - previous) * direction >= -1e-6)
            previous = actual
        }

        // Smooth launch & cushioned deceleration before target.
        val startDelta = abs(ln(handle.evaluateAt(0.05) / start)) / abs(ln((target / start).toDouble()))
        val tailRemaining = abs(ln(target / handle.evaluateAt(0.75))) / abs(ln((target / start).toDouble()))
        assertTrue("Expected inertial start at 5% for $start->$target, got $startDelta", startDelta < 0.08)
        assertTrue("Expected visible cushioned settle after 75% for $start->$target, got $tailRemaining", tailRemaining > 0.02)
    }
}
