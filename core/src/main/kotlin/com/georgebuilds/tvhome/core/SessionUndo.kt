package com.georgebuilds.tvhome.core

object SessionUndo {
    fun undoTarget(
        sessionStart: HomeProfile,
        sessionUndo: HomeProfile?,
        nextProfile: HomeProfile,
    ): HomeProfile? = if (nextProfile == sessionStart) sessionUndo else sessionStart
}
