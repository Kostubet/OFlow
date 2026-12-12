package com.cosmod.launcherglass.xposed

import kotlin.math.roundToInt

/** Pure-Kotlin policy and class contracts for ColorOS 16/17 PIN glass and bouncer blur clearing. */
internal object LockscreenPinContract {
    const val COUI_PIN_ROOT = "com.oplus.keyguard.security.view.OplusKeyguardPinBaseInputView"
    const val PASSWORD_DIAL_KEY = "com.coui.appcompat.passworddial.key.PasswordDialKeyView"
    const val PASSWORD_DIAL_ICON_KEY = "com.coui.appcompat.passworddial.key.PasswordDialIconKeyView"
    const val NUMERIC_KEYBOARD = "com.coui.appcompat.lockview.COUINumericKeyboard"
    const val NUMERIC_KEYBOARD_CELL = "com.coui.appcompat.lockview.COUINumericKeyboard\$Cell"
    const val NUMERIC_PIN = "com.oplus.keyguard.security.widget.NumericKeyboardWidget"
    const val SCRIM_CONTROLLER_EX = "com.oplus.systemui.statusbar.phone.ScrimControllerExImp"
    const val PIN_ANCESTOR_MAX_DEPTH = 10

    enum class DialKeyKind {
        DIGIT,
        ICON
    }

    fun classifyDialKey(className: String): DialKeyKind? = when (className) {
        PASSWORD_DIAL_KEY -> DialKeyKind.DIGIT
        PASSWORD_DIAL_ICON_KEY -> DialKeyKind.ICON
        else -> null
    }

    fun dialKeyGlassAmount(kind: DialKeyKind, surfaceAmount: Float, backgroundAlpha: Int?): Float {
        val clampedSurface = surfaceAmount.coerceIn(0f, 1f)
        if (clampedSurface <= 0f) return 0f
        return when (kind) {
            DialKeyKind.DIGIT -> clampedSurface
            DialKeyKind.ICON -> {
                if (backgroundAlpha == null || backgroundAlpha <= 2) 0f
                else (backgroundAlpha.coerceIn(0, 255) / 255f) * clampedSurface
            }
        }
    }

    fun nativeBackgroundAlphaScale(kind: DialKeyKind, surfaceAmount: Float, backgroundAlpha: Int?): Float {
        val clampedSurface = surfaceAmount.coerceIn(0f, 1f)
        if (clampedSurface <= 0f) return 1f
        if (kind == DialKeyKind.ICON && (backgroundAlpha == null || backgroundAlpha <= 2)) return 1f
        return (1f - clampedSurface).coerceIn(0f, 1f)
    }

    fun isNumericDigitCell(column: Int, row: Int): Boolean =
        column in 0..2 && row in 0..3 && !(row == 3 && column != 1)

    fun numericKeyScale(pressEffectStyle: Int, buttonScale: Float): Float =
        if (pressEffectStyle == 1 && buttonScale.isFinite() && buttonScale > 0f) buttonScale else 1f

    fun remainingNativeAlpha(stockAlpha: Int, glassAmount: Float): Int =
        (stockAlpha.coerceIn(0, 255) * (1f - glassAmount.coerceIn(0f, 1f))).roundToInt().coerceIn(0, 255)

    fun remainingNativeFactor(stockFactor: Float, glassAmount: Float): Float =
        (stockFactor.coerceIn(0f, 1f) * (1f - glassAmount.coerceIn(0f, 1f))).coerceIn(0f, 1f)

    fun shouldClearBouncerScrim(
        clearBouncer: Boolean,
        scrimStateName: String?,
        primaryBouncerShowing: Boolean,
        enteringBouncer: Boolean
    ): Boolean = clearBouncer && (
        scrimStateName == "BOUNCER" ||
            scrimStateName == "BOUNCER_SCRIMMED" ||
            primaryBouncerShowing ||
            enteringBouncer
        )

    fun shouldClearLegacyBehindScrim(
        clearBouncer: Boolean,
        forBouncer: Boolean,
        scrimStateName: String?,
        primaryBouncerShowing: Boolean,
        enteringBouncer: Boolean
    ): Boolean = forBouncer && shouldClearBouncerScrim(
        clearBouncer = clearBouncer,
        scrimStateName = scrimStateName,
        primaryBouncerShowing = primaryBouncerShowing,
        enteringBouncer = enteringBouncer
    )
}
