package com.georgebuilds.tvhome.pilot

import com.georgebuilds.tvhome.core.DeviceIdentity
import com.georgebuilds.tvhome.core.FleetDocument
import com.georgebuilds.tvhome.core.HomeProfile
import com.georgebuilds.tvhome.core.SessionUndo

/** Tracks a screen's couch edits, retaining the exact stored slots for Undo. */
internal class SessionUndoTracker(
    initialIdentity: DeviceIdentity = DeviceIdentity(null, ""),
    private val rebaseOnIdentityChange: Boolean = false,
) {
    data class Edit(val restoreSlot: LayoutStore.StoredSlot?, val undoEntry: LayoutStore.UndoEntry?)

    var current = LayoutStore.State(HomeProfile(), null, identity = initialIdentity)
        private set
    private var start: LayoutStore.State? = null

    val startingKeys get() = start?.active?.allKeys.orEmpty()

    fun observe(state: LayoutStore.State) {
        if (start == null || state.active != current.active || state.undo != current.undo ||
            (rebaseOnIdentityChange && state.identity != current.identity)
        ) {
            start = state
        }
        current = state
    }

    fun recordSave(state: LayoutStore.State) {
        current = state
    }

    fun reset(state: LayoutStore.State) {
        start = state
        current = state
    }

    fun planEdit(next: HomeProfile): Edit {
        val starting = start
        if (starting == null) {
            val undo = SessionUndo.undoTarget(current.active, null, next)?.let {
                LayoutStore.UndoEntry(LayoutStore.StoredSlot(FleetDocument(base = it)))
            }
            return Edit(null, undo)
        }
        return if (next == starting.active) {
            Edit(starting.activeSlot, starting.undoEntry)
        } else {
            Edit(null, LayoutStore.UndoEntry(starting.activeSlot))
        }
    }
}
