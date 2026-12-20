package com.georgebuilds.tvhome.pilot

import android.view.KeyEvent
import com.georgebuilds.tvhome.core.HomeDirection

internal fun homeDpadDirection(keyCode: Int): HomeDirection? = when (keyCode) {
    KeyEvent.KEYCODE_DPAD_LEFT -> HomeDirection.LEFT
    KeyEvent.KEYCODE_DPAD_RIGHT -> HomeDirection.RIGHT
    KeyEvent.KEYCODE_DPAD_UP -> HomeDirection.UP
    KeyEvent.KEYCODE_DPAD_DOWN -> HomeDirection.DOWN
    else -> null
}
