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
        var attachedListenerCount: Int = 0
            private set
        private var finishCallback: (() -> Unit)? = null

        fun startStock(
            start: Float,
            target: Float,
            stockDuration: Long,
            stockInterpolator: FakeInterpolator?,
            initialAnimated: Any? = start,
        ) {
            if (clearListenersOnStart) {
                finishCallback = null
                attachedListenerCount = 0
            }
            startValue = start
            endValue = target
            durationMs = stockDuration
            interpolator = stockInterpolator
            initialValue = initialAnimated
            isStarted = true
        }

        fun evaluateAt(linearProgress: Double): Double {
            val fraction = interpolator?.eval?.invoke(linearProgress) ?: linearProgress.coerceIn(0.0, 1.0)
            return startValue + (endValue - startValue) * fraction
        }

        fun complete() {
            isStarted = false
            finishCallback?.invoke()
        }

        fun cancel() {
            isStarted = false
            // Android Animator fires both onAnimationCancel and onAnimationEnd on cancel.
            finishCallback?.invoke()
            finishCallback?.invoke()
        }

        override fun attachFinishListener(onFinished: () -> Unit) {
            if (finishCallback == null) attachedListenerCount++
            finishCallback = onFinished
        }

        override fun detachFinishListener() {
            if (finishCallback != null) {
                finishCallback = null
                attachedListenerCount = (attachedListenerCount - 1).coerceAtLeast(0)
            }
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

            handle.complete()
            assertFalse(controller.hasActiveOverride())
            assertEquals(350L, handle.durationMs)
            assertSame(stockInterp, handle.interpolator)
            assertEquals(0, handle.attachedListenerCount)
            assertEquals(listOf(host), restoredHosts)
        }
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
}
