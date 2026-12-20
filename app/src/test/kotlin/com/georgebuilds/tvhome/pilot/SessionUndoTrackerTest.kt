package com.georgebuilds.tvhome.pilot

import com.georgebuilds.tvhome.core.DeviceIdentity
import com.georgebuilds.tvhome.core.FleetDocument
import com.georgebuilds.tvhome.core.HomeProfile
import com.georgebuilds.tvhome.core.HomeTheme
import com.georgebuilds.tvhome.core.ProfileMeta
import com.georgebuilds.tvhome.core.ProfilePatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SessionUndoTrackerTest {
    private val identity = DeviceIdentity("office", "test")
    private val start = LayoutStore.StoredSlot(
        FleetDocument(meta = ProfileMeta(name = "household"), base = HomeProfile(order = listOf("pkg:com.example.tv"))),
        ProfilePatch(theme = HomeTheme.HEARTH),
    )
    private val priorUndo = LayoutStore.UndoEntry(
        LayoutStore.StoredSlot(FleetDocument()),
        restoreTvName = true,
        previousTvName = "den",
    )

    private fun state(
        slot: LayoutStore.StoredSlot = start,
        undo: LayoutStore.UndoEntry? = priorUndo,
        tv: DeviceIdentity = identity,
    ) = LayoutStore.State(slot.effective(tv), undo?.effective(tv), slot, undo, tv)

    @Test fun ownWritesAndMatchingRefreshesKeepExactSlotsForUndo() {
        val session = SessionUndoTracker(rebaseOnIdentityChange = true)
        val starting = state()
        session.observe(starting)
        val editedSlot = start.copy(override = ProfilePatch(theme = HomeTheme.GLADE))
        val edited = state(editedSlot, LayoutStore.UndoEntry(start))

        assertEquals(SessionUndoTracker.Edit(null, LayoutStore.UndoEntry(start)), session.planEdit(edited.active))
        session.recordSave(edited)
        session.observe(edited.copy())
        assertEquals(edited, session.current)
        assertEquals(starting.active.allKeys, session.startingKeys)
        assertEquals(SessionUndoTracker.Edit(start, priorUndo), session.planEdit(starting.active))
    }

    @Test fun observedExternalChangesAndExplicitConflictsRebaseTheSession() {
        val session = SessionUndoTracker()
        session.observe(state())
        val edited = state(start.copy(override = ProfilePatch(theme = HomeTheme.GLADE)))
        session.observe(edited)
        assertEquals(SessionUndoTracker.Edit(edited.activeSlot, priorUndo), session.planEdit(edited.active))

        val withNewUndo = edited.copy(undo = null, undoEntry = null)
        session.observe(withNewUndo)
        assertEquals(SessionUndoTracker.Edit(edited.activeSlot, null), session.planEdit(edited.active))

        val replacement = edited.activeSlot.copy(document = edited.activeSlot.document.copy(meta = null))
        val sameEffectiveLayout = withNewUndo.copy(activeSlot = replacement)
        session.observe(sameEffectiveLayout)
        assertEquals(SessionUndoTracker.Edit(edited.activeSlot, null), session.planEdit(edited.active))
        session.reset(sameEffectiveLayout)
        assertEquals(SessionUndoTracker.Edit(replacement, null), session.planEdit(edited.active))
    }

    @Test fun onlyLayoutProfileRebasesOnIdentityAlone() {
        val profiles = SessionUndoTracker(rebaseOnIdentityChange = true)
        val allApps = SessionUndoTracker()
        val starting = state()
        val differentTv = state(slot = start.copy(document = start.document.copy(meta = null)), tv = identity.copy(tvName = "den"))
        assertEquals(starting.active, differentTv.active)
        assertEquals(starting.undo, differentTv.undo)
        profiles.observe(starting)
        allApps.observe(starting)
        profiles.observe(differentTv)
        allApps.observe(differentTv)

        assertEquals(SessionUndoTracker.Edit(differentTv.activeSlot, priorUndo), profiles.planEdit(starting.active))
        assertEquals(SessionUndoTracker.Edit(start, priorUndo), allApps.planEdit(starting.active))
        assertEquals(differentTv, allApps.current)
    }

    @Test fun editBeforeFirstSnapshotUsesTheEffectiveProfileAsFallback() {
        val session = SessionUndoTracker()
        val initial = session.current.active
        val edited = initial.copy(order = listOf("pkg:com.example.tv"))
        assertEquals(SessionUndoTracker.Edit(null, null), session.planEdit(initial))
        val expectedUndo = LayoutStore.UndoEntry(LayoutStore.StoredSlot(FleetDocument(base = initial)))
        assertEquals(SessionUndoTracker.Edit(null, expectedUndo), session.planEdit(edited))
        assertNull(session.current.undo)
    }
}
