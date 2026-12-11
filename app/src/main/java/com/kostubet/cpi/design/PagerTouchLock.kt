package com.kostubet.cpi.design

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput

/** The pager yields to COUI's own material touch motion when the gesture starts in the toolbar. */
internal class PagerTouchLock {
    private var touches by mutableIntStateOf(0)

    val locked: Boolean get() = touches > 0

    fun press() { touches++ }
    fun release() { touches-- }
}

internal fun Modifier.lockPagerOnPress(lock: PagerTouchLock): Modifier = pointerInput(lock) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        lock.press()
        try {
            do {
                val event = awaitPointerEvent(PointerEventPass.Final)
            } while (event.changes.any { it.pressed })
        } finally {
            lock.release()
        }
    }
}
