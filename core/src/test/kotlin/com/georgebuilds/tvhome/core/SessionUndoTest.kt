package com.georgebuilds.tvhome.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SessionUndoTest {
    @Test fun collapsesSessionEditsAndRestoresPriorUndoOnReturnToStart() {
        val priorUndo = HomeProfile(order = listOf("a"))
        val start = HomeProfile(order = listOf("a", "b"), hidden = setOf("a"))
        val editOne = start.copy(hidden = setOf("a", "b"))
        val editTwo = start.copy(hidden = setOf("b"))

        // With no prior undo
        assertEquals(start, SessionUndo.undoTarget(start, null, editOne))
        assertEquals(start, SessionUndo.undoTarget(start, null, editTwo))
        assertNull(SessionUndo.undoTarget(start, null, start))

        // With an existing prior undo
        assertEquals(start, SessionUndo.undoTarget(start, priorUndo, editOne))
        assertEquals(start, SessionUndo.undoTarget(start, priorUndo, editTwo))
        assertEquals(priorUndo, SessionUndo.undoTarget(start, priorUndo, start))
    }
}
