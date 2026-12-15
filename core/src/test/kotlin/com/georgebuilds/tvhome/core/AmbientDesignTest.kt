package com.georgebuilds.tvhome.core

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AmbientDesignTest {
    private val readyGuards = AmbientGuards(resumed = true, isMoving = false, isSaving = false, isPreview = false)

    @Test fun ambientConfigValidationLabelsAndStepping() {
        val default = AmbientConfig.DEFAULT
        assertEquals(0, default.idleMinutes)
        assertTrue(default.showClock)
        assertTrue(default.showPanels)
        assertTrue(default.isDefault)
        assertFalse(default.isAutoEnabled)
        assertEquals(0L, default.idleTimeoutMs)
        assertEquals("Off", default.timerLabel)
        assertEquals("Clock & panels", default.displayLabel)
        assertEquals("Off", default.summaryLabel)
        assertFalse(default.isEffectiveBlackout(hasPanels = false))
        assertFalse(default.isEffectiveBlackout(hasPanels = true))

        assertTrue(AmbientConfig.isAllowedIdleMinutes(0))
        assertTrue(AmbientConfig.isAllowedIdleMinutes(5))
        assertTrue(AmbientConfig.isAllowedIdleMinutes(10))
        assertTrue(AmbientConfig.isAllowedIdleMinutes(15))
        assertTrue(AmbientConfig.isAllowedIdleMinutes(30))
        assertFalse(AmbientConfig.isAllowedIdleMinutes(-1))
        assertFalse(AmbientConfig.isAllowedIdleMinutes(7))
        assertFalse(AmbientConfig.isAllowedIdleMinutes(60))

        for (bad in listOf(-1, 7, 60)) {
            assertFailsWith<IllegalArgumentException> { AmbientConfig(idleMinutes = bad) }
        }

        val clockOnlyOff = AmbientConfig(idleMinutes = 0, showClock = true, showPanels = false)
        assertFalse(clockOnlyOff.isDefault)
        assertFalse(clockOnlyOff.isAutoEnabled)
        assertEquals("Off", clockOnlyOff.timerLabel)
        assertEquals("Clock only", clockOnlyOff.displayLabel)
        assertEquals("Off (Clock only)", clockOnlyOff.summaryLabel)
        assertFalse(clockOnlyOff.isEffectiveBlackout(hasPanels = false))
        assertFalse(clockOnlyOff.isEffectiveBlackout(hasPanels = true))

        val panelsOnly = AmbientConfig(idleMinutes = 10, showClock = false, showPanels = true)
        assertTrue(panelsOnly.isAutoEnabled)
        assertEquals(600_000L, panelsOnly.idleTimeoutMs)
        assertEquals("10 min", panelsOnly.timerLabel)
        assertEquals("Panels only", panelsOnly.displayLabel)
        assertEquals("10 min (Panels only)", panelsOnly.summaryLabel)
        assertTrue(panelsOnly.isEffectiveBlackout(hasPanels = false))
        assertFalse(panelsOnly.isEffectiveBlackout(hasPanels = true))

        val blackout = AmbientConfig(idleMinutes = 15, showClock = false, showPanels = false)
        assertEquals("Blackout", blackout.displayLabel)
        assertEquals("15 min (Blackout)", blackout.summaryLabel)
        assertTrue(blackout.isEffectiveBlackout(hasPanels = false))
        assertTrue(blackout.isEffectiveBlackout(hasPanels = true))

        // Idle minutes stepping wraps in both directions.
        assertEquals(5, default.stepIdleMinutes(1).idleMinutes)
        assertEquals(10, default.stepIdleMinutes(2).idleMinutes)
        assertEquals(15, default.stepIdleMinutes(3).idleMinutes)
        assertEquals(30, default.stepIdleMinutes(4).idleMinutes)
        assertEquals(0, default.stepIdleMinutes(5).idleMinutes)
        assertEquals(30, default.stepIdleMinutes(-1).idleMinutes)
        assertEquals(15, AmbientConfig(idleMinutes = 30).stepIdleMinutes(-1).idleMinutes)

        // Display stepping across presets and custom Panels only.
        assertEquals(AmbientConfig(0, showClock = true, showPanels = false), default.stepDisplay(1))
        assertEquals(AmbientConfig(0, showClock = false, showPanels = false), default.stepDisplay(2))
        assertEquals(AmbientConfig(0, showClock = true, showPanels = true), default.stepDisplay(3))
        assertEquals(AmbientConfig(0, showClock = false, showPanels = false), default.stepDisplay(-1))
        assertEquals(AmbientConfig(0, showClock = true, showPanels = true), clockOnlyOff.stepDisplay(-1))
        assertEquals(AmbientConfig(0, showClock = false, showPanels = false), clockOnlyOff.stepDisplay(1))
        assertEquals(AmbientConfig(15, showClock = true, showPanels = true), blackout.stepDisplay(1))
        assertEquals(AmbientConfig(15, showClock = true, showPanels = false), blackout.stepDisplay(-1))

        assertEquals(AmbientConfig(10, showClock = true, showPanels = true), panelsOnly.stepDisplay(1))
        assertEquals(AmbientConfig(10, showClock = true, showPanels = true), panelsOnly.stepDisplay(0))
        assertEquals(AmbientConfig(10, showClock = false, showPanels = false), panelsOnly.stepDisplay(-1))
    }

    @Test fun driftStaysBoundedNeverRepeatsConsecutivelyAndWrapsCleanly() {
        assertEquals(DriftOffset(0, 0), AmbientDrift.offsetForStep(0L))
        assertEquals(AmbientDrift.offsetForStep(0L), AmbientDrift.offsetForStep(AmbientDrift.CYCLE_STEPS.toLong()))
        assertEquals(
            AmbientDrift.offsetForStep((AmbientDrift.CYCLE_STEPS - 1).toLong()),
            AmbientDrift.offsetForStep(-1L),
        )

        val seen = mutableSetOf<DriftOffset>()
        for (step in 0L until AmbientDrift.CYCLE_STEPS.toLong()) {
            val current = AmbientDrift.offsetForStep(step)
            val next = AmbientDrift.offsetForStep(step + 1L)
            seen.add(current)
            assertTrue(current.xDp in -AmbientDrift.MAX_OFFSET_DP..AmbientDrift.MAX_OFFSET_DP)
            assertTrue(current.yDp in -AmbientDrift.MAX_OFFSET_DP..AmbientDrift.MAX_OFFSET_DP)
            assertTrue(current != next, "Step $step repeated position $current")
            assertTrue(abs(next.xDp - current.xDp) <= 6, "Step $step x jump too large")
            assertTrue(abs(next.yDp - current.yDp) <= 4, "Step $step y jump too large")
        }
        assertEquals(357, seen.size)

        assertEquals(60_000L, AmbientDrift.msUntilNextMinute(0L))
        assertEquals(59_999L, AmbientDrift.msUntilNextMinute(1L))
        assertEquals(1L, AmbientDrift.msUntilNextMinute(59_999L))
        assertEquals(60_000L, AmbientDrift.msUntilNextMinute(60_000L))
        assertEquals(1L, AmbientDrift.msUntilNextMinute(119_999L))
    }

    @Test fun keyPolicyPassesHardwareAudioAndPowerOnly() {
        for (code in listOf(24, 25, 26, 91, 164, 177, 223, 224)) {
            assertTrue(AmbientKeyPolicy.isPassThroughKey(code), "Expected pass-through for $code")
        }
        for (code in listOf(3, 4, 19, 20, 21, 22, 23, 66, 82, 165)) {
            assertFalse(AmbientKeyPolicy.isPassThroughKey(code), "Expected wake key for $code")
        }
    }

    @Test fun controllerIdleGuardsManualEntryMinuteTicksAndKeepScreenOn() {
        val controller = AmbientController()
        val off = AmbientConfig.DEFAULT
        val fiveMin = AmbientConfig(idleMinutes = 5)
        val blackout = AmbientConfig(idleMinutes = 5, showClock = false, showPanels = false)
        val panelsOnly = AmbientConfig(idleMinutes = 0, showClock = false, showPanels = true)

        assertFalse(controller.isResting)
        assertEquals(DriftOffset(0, 0), controller.state.drift)
        assertNull(controller.nextIdleDelayMs(off, readyGuards))
        assertEquals(300_000L, controller.nextIdleDelayMs(fiveMin, readyGuards))

        val blockedGuards = listOf(
            AmbientGuards(resumed = false, isMoving = false, isSaving = false, isPreview = false),
            AmbientGuards(resumed = true, isMoving = true, isSaving = false, isPreview = false),
            AmbientGuards(resumed = true, isMoving = false, isSaving = true, isPreview = false),
            AmbientGuards(resumed = true, isMoving = false, isSaving = false, isPreview = true),
        )
        for (guards in blockedGuards) {
            assertFalse(guards.canRest)
            assertNull(controller.nextIdleDelayMs(fiveMin, guards))
            assertFalse(controller.onIdleTimeout(fiveMin, guards, 1_000L))
            assertFalse(controller.enterManual(blackout, hasPanels = false, guards = guards, nowElapsedMs = 1_000L))
        }
        assertFalse(controller.onIdleTimeout(off, readyGuards, 1_000L))
        assertFalse(controller.onMinuteTick(2_000L))
        assertFalse(controller.onKeepScreenOnTimeout(AmbientController.MAX_KEEP_SCREEN_ON_MS))
        assertFalse(controller.dismissBlackoutHint())
        assertFalse(controller.wake())

        // Idle timeout entry.
        assertTrue(controller.onIdleTimeout(fiveMin, readyGuards, 10_000L))
        assertTrue(controller.isResting)
        assertFalse(controller.state.manualEntry)
        assertTrue(controller.state.keepScreenOn)
        assertFalse(controller.state.showBlackoutHint)
        assertNull(controller.nextIdleDelayMs(fiveMin, readyGuards))
        assertFalse(controller.onIdleTimeout(fiveMin, readyGuards, 20_000L))
        assertFalse(controller.enterManual(blackout, hasPanels = false, guards = readyGuards, nowElapsedMs = 20_000L))
        assertFalse(controller.dismissBlackoutHint())

        // Minute ticks advance drift and hold keepScreenOn until 60 minutes.
        assertTrue(controller.onMinuteTick(10_000L + AmbientController.MAX_KEEP_SCREEN_ON_MS - 1L))
        assertEquals(1L, controller.state.driftStep)
        assertEquals(AmbientDrift.offsetForStep(1L), controller.state.drift)
        assertTrue(controller.state.keepScreenOn)

        assertTrue(controller.onMinuteTick(10_000L + AmbientController.MAX_KEEP_SCREEN_ON_MS))
        assertEquals(2L, controller.state.driftStep)
        assertFalse(controller.state.keepScreenOn)
        assertFalse(controller.onKeepScreenOnTimeout(10_000L + AmbientController.MAX_KEEP_SCREEN_ON_MS + 1_000L))

        assertTrue(controller.wake())
        assertFalse(controller.isResting)
        assertFalse(controller.wake())

        // Manual entry in effective blackout shows hint and uses keep-screen-on expiry timer.
        assertTrue(controller.enterManual(panelsOnly, hasPanels = false, guards = readyGuards, nowElapsedMs = 5_000L))
        assertTrue(controller.state.manualEntry)
        assertTrue(controller.state.showBlackoutHint)
        assertTrue(controller.state.keepScreenOn)
        assertTrue(controller.dismissBlackoutHint())
        assertFalse(controller.state.showBlackoutHint)
        assertFalse(controller.dismissBlackoutHint())
        assertFalse(controller.onKeepScreenOnTimeout(5_000L + AmbientController.MAX_KEEP_SCREEN_ON_MS - 1L))
        assertTrue(controller.state.keepScreenOn)
        assertTrue(controller.onKeepScreenOnTimeout(5_000L + AmbientController.MAX_KEEP_SCREEN_ON_MS))
        assertFalse(controller.state.keepScreenOn)
        assertTrue(controller.wake())

        // Manual entry with visible panels does not show blackout hint.
        assertTrue(controller.enterManual(panelsOnly, hasPanels = true, guards = readyGuards, nowElapsedMs = 5_000L))
        assertFalse(controller.state.showBlackoutHint)
        assertTrue(controller.wake())
    }

    @Test fun controllerKeyAndTouchWakeSwallowingAndRecovery() {
        val controller = AmbientController()
        val ok = 23
        val back = 4
        val right = 22
        val volUp = 24

        // Active state: pass-through vs normal keys and touches.
        assertEquals(KeyDisposition.PASS_THROUGH_SYSTEM, controller.onKeyEvent(volUp, KeyAction.DOWN, 0))
        assertEquals(KeyDisposition.PASS_TO_HOME, controller.onKeyEvent(ok, KeyAction.DOWN, 0))
        assertEquals(KeyDisposition.PASS_TO_HOME, controller.onKeyEvent(ok, KeyAction.UP, 0))
        assertEquals(KeyDisposition.PASS_TO_HOME, controller.onKeyEvent(ok, KeyAction.OTHER, 0))
        assertEquals(KeyDisposition.PASS_TO_HOME, controller.onTouchWake(isDown = true, isUpOrCancel = false))
        assertEquals(KeyDisposition.PASS_TO_HOME, controller.onTouchWake(isDown = false, isUpOrCancel = true))

        // Enter rest; verify volume passes through and orphan UP/repeat/OTHER are consumed without waking.
        assertTrue(controller.enterManual(AmbientConfig.DEFAULT, hasPanels = false, guards = readyGuards, nowElapsedMs = 1_000L))
        assertEquals(KeyDisposition.PASS_THROUGH_SYSTEM, controller.onKeyEvent(volUp, KeyAction.DOWN, 0))
        assertEquals(KeyDisposition.PASS_THROUGH_SYSTEM, controller.onKeyEvent(volUp, KeyAction.UP, 0))
        assertTrue(controller.isResting)

        assertEquals(KeyDisposition.CONSUME, controller.onKeyEvent(ok, KeyAction.UP, 0))
        assertEquals(KeyDisposition.CONSUME, controller.onKeyEvent(ok, KeyAction.DOWN, 1))
        assertEquals(KeyDisposition.CONSUME, controller.onKeyEvent(ok, KeyAction.OTHER, 0))
        assertEquals(KeyDisposition.CONSUME, controller.onTouchWake(isDown = false, isUpOrCancel = true))
        assertTrue(controller.isResting)

        // Wake with OK DOWN (repeat 0), swallow repeats and matching UP, then resume normal dispatch.
        assertFalse(controller.isSwallowingKey(ok))
        assertEquals(KeyDisposition.WAKE_AND_CONSUME, controller.onKeyEvent(ok, KeyAction.DOWN, 0))
        assertFalse(controller.isResting)
        assertTrue(controller.isSwallowingKey(ok))
        assertFalse(controller.isSwallowingKey(back))
        assertEquals(KeyDisposition.CONSUME, controller.onKeyEvent(ok, KeyAction.DOWN, 1))
        assertEquals(KeyDisposition.CONSUME, controller.onKeyEvent(ok, KeyAction.OTHER, 0))
        assertEquals(KeyDisposition.CONSUME, controller.onKeyEvent(ok, KeyAction.UP, 0))
        assertFalse(controller.isSwallowingKey(ok))
        assertEquals(KeyDisposition.PASS_TO_HOME, controller.onKeyEvent(ok, KeyAction.UP, 0))
        assertEquals(KeyDisposition.PASS_TO_HOME, controller.onKeyEvent(ok, KeyAction.DOWN, 0))

        // Stale swallowed key recovers immediately on fresh key DOWN (repeat 0) or clearSwallowedInput().
        assertTrue(controller.enterManual(AmbientConfig.DEFAULT, hasPanels = false, guards = readyGuards, nowElapsedMs = 2_000L))
        assertEquals(KeyDisposition.WAKE_AND_CONSUME, controller.onKeyEvent(back, KeyAction.DOWN, 0))
        assertEquals(KeyDisposition.PASS_TO_HOME, controller.onKeyEvent(right, KeyAction.DOWN, 0))
        assertEquals(KeyDisposition.PASS_TO_HOME, controller.onKeyEvent(back, KeyAction.UP, 0))

        assertTrue(controller.enterManual(AmbientConfig.DEFAULT, hasPanels = false, guards = readyGuards, nowElapsedMs = 3_000L))
        assertEquals(KeyDisposition.WAKE_AND_CONSUME, controller.onKeyEvent(back, KeyAction.DOWN, 0))
        controller.clearSwallowedInput()
        assertEquals(KeyDisposition.PASS_TO_HOME, controller.onKeyEvent(back, KeyAction.UP, 0))

        // Touch wake swallows move + up/cancel, and recovers if next down arrives after dropped up.
        assertTrue(controller.enterManual(AmbientConfig.DEFAULT, hasPanels = false, guards = readyGuards, nowElapsedMs = 4_000L))
        assertEquals(KeyDisposition.WAKE_AND_CONSUME, controller.onTouchWake(isDown = true, isUpOrCancel = false))
        assertFalse(controller.isResting)
        assertEquals(KeyDisposition.CONSUME, controller.onTouchWake(isDown = false, isUpOrCancel = false))
        assertEquals(KeyDisposition.CONSUME, controller.onTouchWake(isDown = false, isUpOrCancel = true))
        assertEquals(KeyDisposition.PASS_TO_HOME, controller.onTouchWake(isDown = true, isUpOrCancel = false))

        assertTrue(controller.enterManual(AmbientConfig.DEFAULT, hasPanels = false, guards = readyGuards, nowElapsedMs = 5_000L))
        assertEquals(KeyDisposition.WAKE_AND_CONSUME, controller.onTouchWake(isDown = true, isUpOrCancel = false))
        assertEquals(KeyDisposition.PASS_TO_HOME, controller.onTouchWake(isDown = true, isUpOrCancel = false))
    }

    @Test fun profileImportCarriesAmbientInV3AndResetsInV1AndV2() {
        val active = HomeProfile(
            order = listOf("a", "b"),
            ambient = AmbientConfig(idleMinutes = 15, showClock = false, showPanels = false),
        )
        val v1 = ProfileImport(
            order = listOf("b", "a"),
            appearance = null,
            ambient = AmbientConfig(idleMinutes = 10),
        ).propose(active, listOf("a", "b"))
        assertEquals(AmbientConfig.DEFAULT, v1.ambient)

        val v2Default = ProfileImport(
            order = listOf("a", "b"),
            appearance = HomeAppearance(HomeTheme.HEARTH),
        ).propose(active, listOf("a", "b"))
        assertEquals(AmbientConfig.DEFAULT, v2Default.ambient)

        val customAmbient = AmbientConfig(idleMinutes = 10, showClock = true, showPanels = false)
        val v3 = ProfileImport(
            order = listOf("a", "b"),
            appearance = HomeAppearance(HomeTheme.GLADE),
            ambient = customAmbient,
        ).propose(active, listOf("a", "b"))
        assertEquals(customAmbient, v3.ambient)
    }
}
