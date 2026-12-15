package com.georgebuilds.tvhome.core

object AmbientKeyPolicy {
    // Android KeyEvent constants: VOLUME_UP, VOLUME_DOWN, POWER, MUTE, VOLUME_MUTE, TV_POWER, SLEEP, WAKEUP.
    val PASS_THROUGH_KEYCODES: Set<Int> = setOf(24, 25, 26, 91, 164, 177, 223, 224)

    fun isPassThroughKey(keyCode: Int): Boolean = keyCode in PASS_THROUGH_KEYCODES
}
