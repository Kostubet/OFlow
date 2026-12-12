package com.cosmod.launcherglass.xposed

import com.cosmod.launcherglass.xposed.LockscreenPinContract.DialKeyKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LockscreenPinContractTest {
    @Test
    fun dialKeyClassificationMatchesColorOs17PasswordDialViewsOnly() {
        assertEquals(DialKeyKind.DIGIT, LockscreenPinContract.classifyDialKey(LockscreenPinContract.PASSWORD_DIAL_KEY))
        assertEquals(DialKeyKind.ICON, LockscreenPinContract.classifyDialKey(LockscreenPinContract.PASSWORD_DIAL_ICON_KEY))
        assertNull(LockscreenPinContract.classifyDialKey("android.widget.TextView"))
        assertNull(LockscreenPinContract.classifyDialKey("android.widget.ImageView"))
        assertNull(LockscreenPinContract.classifyDialKey(LockscreenPinContract.NUMERIC_PIN))
    }

    @Test
    fun deleteIconKeySkipsGlassAtRestAndTracksPressAlpha() {
        assertEquals(0f, LockscreenPinContract.dialKeyGlassAmount(DialKeyKind.ICON, 1f, null), 0f)
        assertEquals(0f, LockscreenPinContract.dialKeyGlassAmount(DialKeyKind.ICON, 1f, 0), 0f)
        assertEquals(0f, LockscreenPinContract.dialKeyGlassAmount(DialKeyKind.ICON, 1f, 2), 0f)
        assertEquals(1f, LockscreenPinContract.nativeBackgroundAlphaScale(DialKeyKind.ICON, 1f, 0), 0f)
        assertEquals(1f, LockscreenPinContract.nativeBackgroundAlphaScale(DialKeyKind.ICON, 1f, 2), 0f)

        val halfPressed = LockscreenPinContract.dialKeyGlassAmount(DialKeyKind.ICON, 1f, 128)
        assertEquals(128f / 255f, halfPressed, 0.001f)
        assertEquals(1f, LockscreenPinContract.dialKeyGlassAmount(DialKeyKind.ICON, 1f, 255), 0.001f)
        assertEquals(0.5f, LockscreenPinContract.dialKeyGlassAmount(DialKeyKind.ICON, 0.5f, 255), 0.001f)
        assertEquals(0f, LockscreenPinContract.nativeBackgroundAlphaScale(DialKeyKind.ICON, 1f, 255), 0f)
        assertEquals(0.5f, LockscreenPinContract.nativeBackgroundAlphaScale(DialKeyKind.ICON, 0.5f, 255), 0f)
    }

    @Test
    fun digitDialKeySuppressesNativeBlurDrawableAccordingToSurfaceAmount() {
        assertEquals(0f, LockscreenPinContract.dialKeyGlassAmount(DialKeyKind.DIGIT, 0f, 255), 0f)
        assertEquals(0.4f, LockscreenPinContract.dialKeyGlassAmount(DialKeyKind.DIGIT, 0.4f, 0), 0f)
        assertEquals(1f, LockscreenPinContract.dialKeyGlassAmount(DialKeyKind.DIGIT, 1f, null), 0f)

        assertEquals(1f, LockscreenPinContract.nativeBackgroundAlphaScale(DialKeyKind.DIGIT, 0f, 255), 0f)
        assertEquals(0.5f, LockscreenPinContract.nativeBackgroundAlphaScale(DialKeyKind.DIGIT, 0.5f, 255), 0f)
        assertEquals(0f, LockscreenPinContract.nativeBackgroundAlphaScale(DialKeyKind.DIGIT, 1f, 255), 0f)
    }

    @Test
    fun numericKeyboardCellSelectionScaleAndNativeSuppressionMatchColorOsContract() {
        for (row in 0..2) {
            for (column in 0..2) {
                assertTrue(LockscreenPinContract.isNumericDigitCell(column, row))
            }
        }
        assertFalse(LockscreenPinContract.isNumericDigitCell(0, 3))
        assertTrue(LockscreenPinContract.isNumericDigitCell(1, 3))
        assertFalse(LockscreenPinContract.isNumericDigitCell(2, 3))
        assertFalse(LockscreenPinContract.isNumericDigitCell(-1, 0))
        assertFalse(LockscreenPinContract.isNumericDigitCell(3, 0))
        assertFalse(LockscreenPinContract.isNumericDigitCell(1, 4))

        assertEquals(1f, LockscreenPinContract.numericKeyScale(0, 0.88f), 0f)
        assertEquals(0.88f, LockscreenPinContract.numericKeyScale(1, 0.88f), 0f)
        assertEquals(1f, LockscreenPinContract.numericKeyScale(1, Float.NaN), 0f)
        assertEquals(1f, LockscreenPinContract.numericKeyScale(1, 0f), 0f)

        assertEquals(0, LockscreenPinContract.remainingNativeAlpha(200, 1f))
        assertEquals(100, LockscreenPinContract.remainingNativeAlpha(200, 0.5f))
        assertEquals(200, LockscreenPinContract.remainingNativeAlpha(200, 0f))

        assertEquals(0f, LockscreenPinContract.remainingNativeFactor(0.9f, 1f), 0f)
        assertEquals(0.45f, LockscreenPinContract.remainingNativeFactor(0.9f, 0.5f), 0.001f)
        assertEquals(0.9f, LockscreenPinContract.remainingNativeFactor(0.9f, 0f), 0.001f)
    }

    @Test
    fun bouncerBlurClearingMatchesColorOs16And17StatesWithoutTouchingShade() {
        assertTrue(LockscreenPinContract.shouldClearBouncerScrim(true, "BOUNCER", false, false))
        assertTrue(LockscreenPinContract.shouldClearBouncerScrim(true, "BOUNCER_SCRIMMED", false, false))
        assertTrue(LockscreenPinContract.shouldClearBouncerScrim(true, "KEYGUARD", primaryBouncerShowing = true, enteringBouncer = false))
        assertTrue(LockscreenPinContract.shouldClearBouncerScrim(true, "KEYGUARD", primaryBouncerShowing = false, enteringBouncer = true))

        assertFalse(LockscreenPinContract.shouldClearBouncerScrim(false, "BOUNCER", true, true))
        assertFalse(LockscreenPinContract.shouldClearBouncerScrim(true, "KEYGUARD", false, false))
        assertFalse(LockscreenPinContract.shouldClearBouncerScrim(true, "UNLOCKED", false, false))
        assertFalse(LockscreenPinContract.shouldClearBouncerScrim(true, "SHADE_LOCKED", false, false))

        assertTrue(LockscreenPinContract.shouldClearLegacyBehindScrim(true, forBouncer = true, "BOUNCER", false, false))
        assertFalse(LockscreenPinContract.shouldClearLegacyBehindScrim(true, forBouncer = false, "BOUNCER", true, true))
        assertFalse(LockscreenPinContract.shouldClearLegacyBehindScrim(false, forBouncer = true, "BOUNCER", true, true))
    }

    @Test
    fun pinAncestorDepthCoversColorOs17PasswordDialAndSimPinLayouts() {
        assertTrue(LockscreenPinContract.PIN_ANCESTOR_MAX_DEPTH >= 8)
    }
}
