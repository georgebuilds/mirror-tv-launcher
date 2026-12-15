package com.georgebuilds.tvhome.core

enum class KeyAction { DOWN, UP, OTHER }

enum class KeyDisposition {
    PASS_TO_HOME,
    PASS_THROUGH_SYSTEM,
    WAKE_AND_CONSUME,
    CONSUME,
}

data class AmbientGuards(
    val resumed: Boolean,
    val isMoving: Boolean,
    val isSaving: Boolean,
    val isPreview: Boolean,
) {
    val canRest: Boolean get() = resumed && !isMoving && !isSaving && !isPreview
}

data class AmbientState(
    val isResting: Boolean = false,
    val manualEntry: Boolean = false,
    val enteredElapsedMs: Long = 0L,
    val driftStep: Long = 0L,
    val keepScreenOn: Boolean = false,
    val showBlackoutHint: Boolean = false,
) {
    val drift: DriftOffset get() = AmbientDrift.offsetForStep(driftStep)
}

class AmbientController(private val maxKeepScreenOnMs: Long = MAX_KEEP_SCREEN_ON_MS) {
    private var current = AmbientState()
    private val swallowedKeys = mutableSetOf<Int>()
    private var swallowingTouch = false

    val state: AmbientState get() = current
    val isResting: Boolean get() = current.isResting

    fun isSwallowingKey(keyCode: Int): Boolean = keyCode in swallowedKeys

    fun nextIdleDelayMs(config: AmbientConfig, guards: AmbientGuards): Long? {
        if (current.isResting || !config.isAutoEnabled || !guards.canRest) return null
        return config.idleTimeoutMs
    }

    fun onIdleTimeout(config: AmbientConfig, guards: AmbientGuards, nowElapsedMs: Long): Boolean {
        if (current.isResting || !config.isAutoEnabled || !guards.canRest) return false
        clearSwallowedInput()
        current = AmbientState(
            isResting = true,
            manualEntry = false,
            enteredElapsedMs = nowElapsedMs,
            driftStep = 0L,
            keepScreenOn = true,
            showBlackoutHint = false,
        )
        return true
    }

    fun enterManual(
        config: AmbientConfig,
        hasPanels: Boolean,
        guards: AmbientGuards,
        nowElapsedMs: Long,
    ): Boolean {
        if (current.isResting || !guards.canRest) return false
        clearSwallowedInput()
        current = AmbientState(
            isResting = true,
            manualEntry = true,
            enteredElapsedMs = nowElapsedMs,
            driftStep = 0L,
            keepScreenOn = true,
            showBlackoutHint = config.isEffectiveBlackout(hasPanels),
        )
        return true
    }

    fun onMinuteTick(nowElapsedMs: Long): Boolean {
        if (!current.isResting) return false
        val elapsed = (nowElapsedMs - current.enteredElapsedMs).coerceAtLeast(0L)
        current = current.copy(
            driftStep = current.driftStep + 1L,
            keepScreenOn = elapsed < maxKeepScreenOnMs,
        )
        return true
    }

    fun onKeepScreenOnTimeout(nowElapsedMs: Long): Boolean {
        if (!current.isResting || !current.keepScreenOn) return false
        val elapsed = (nowElapsedMs - current.enteredElapsedMs).coerceAtLeast(0L)
        if (elapsed < maxKeepScreenOnMs) return false
        current = current.copy(keepScreenOn = false)
        return true
    }

    fun dismissBlackoutHint(): Boolean {
        if (!current.isResting || !current.showBlackoutHint) return false
        current = current.copy(showBlackoutHint = false)
        return true
    }

    fun onKeyEvent(keyCode: Int, action: KeyAction, repeatCount: Int): KeyDisposition {
        if (AmbientKeyPolicy.isPassThroughKey(keyCode)) {
            return KeyDisposition.PASS_THROUGH_SYSTEM
        }
        if (current.isResting) {
            if (action == KeyAction.DOWN && repeatCount == 0) {
                current = AmbientState()
                swallowingTouch = false
                swallowedKeys.clear()
                swallowedKeys.add(keyCode)
                return KeyDisposition.WAKE_AND_CONSUME
            }
            return KeyDisposition.CONSUME
        }
        if (action == KeyAction.DOWN && repeatCount == 0) {
            swallowedKeys.clear()
            return KeyDisposition.PASS_TO_HOME
        }
        if (keyCode in swallowedKeys) {
            if (action == KeyAction.UP) {
                swallowedKeys.remove(keyCode)
            }
            return KeyDisposition.CONSUME
        }
        return KeyDisposition.PASS_TO_HOME
    }

    fun onTouchWake(isDown: Boolean, isUpOrCancel: Boolean): KeyDisposition {
        if (current.isResting) {
            if (isDown) {
                current = AmbientState()
                swallowedKeys.clear()
                swallowingTouch = true
                return KeyDisposition.WAKE_AND_CONSUME
            }
            return KeyDisposition.CONSUME
        }
        if (swallowingTouch) {
            if (isDown) {
                swallowingTouch = false
                return KeyDisposition.PASS_TO_HOME
            }
            if (isUpOrCancel) {
                swallowingTouch = false
            }
            return KeyDisposition.CONSUME
        }
        return KeyDisposition.PASS_TO_HOME
    }

    fun wake(): Boolean {
        if (!current.isResting) return false
        current = AmbientState()
        clearSwallowedInput()
        return true
    }

    fun clearSwallowedInput() {
        swallowedKeys.clear()
        swallowingTouch = false
    }

    companion object {
        const val MAX_KEEP_SCREEN_ON_MS = 60 * 60_000L
        const val BLACKOUT_HINT_MS = 2_000L
    }
}
