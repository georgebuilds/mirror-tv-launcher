package com.georgebuilds.tvhome.core

import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

data class DriftOffset(val xDp: Int, val yDp: Int)

object AmbientDrift {
    const val MAX_OFFSET_DP = 16
    const val PERIOD_X = 17
    const val PERIOD_Y = 23
    const val CYCLE_STEPS = PERIOD_X * PERIOD_Y

    fun offsetForStep(step: Long): DriftOffset {
        val tx = Math.floorMod(step, PERIOD_X.toLong())
        val ty = Math.floorMod(step, PERIOD_Y.toLong())
        val x = (MAX_OFFSET_DP * sin(2.0 * PI * tx / PERIOD_X)).roundToInt()
        val y = (MAX_OFFSET_DP * sin(2.0 * PI * ty / PERIOD_Y)).roundToInt()
        return DriftOffset(x, y)
    }

    fun msUntilNextMinute(nowWallMs: Long): Long = 60_000L - Math.floorMod(nowWallMs, 60_000L)
}
