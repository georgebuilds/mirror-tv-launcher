package com.georgebuilds.tvhome.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HiddenAppsDiffTest {
    @Test fun reportsNoOpHideShowSimultaneousSwapAndReset() {
        val installed = setOf("a", "b", "c")

        // No-op regardless of set/list iteration order
        val noOp = HiddenAppsDiff.compute(
            currentHidden = linkedSetOf("a", "b"),
            proposedHidden = linkedSetOf("b", "a"),
            installedIds = installed,
            importedHiddenOrder = listOf("b", "a"),
        )
        assertFalse(noOp.changed)
        assertEquals(emptyList(), noOp.newlyHiddenInstalled)
        assertEquals(emptyList(), noOp.newlyHiddenUnavailable)
        assertEquals(emptyList(), noOp.newlyShownInstalled)
        assertEquals(emptyList(), noOp.newlyShownUnavailable)
        assertEquals(emptyList(), noOp.unavailableHidden)

        // Hide installed + hide unavailable preserving imported order, while showing installed + unavailable
        val mixed = HiddenAppsDiff.compute(
            currentHidden = setOf("a", "oldMissing"),
            proposedHidden = setOf("c", "b", "newMissing2", "newMissing1"),
            installedIds = installed,
            importedHiddenOrder = listOf("c", "newMissing2", "newMissing1"),
        )
        assertTrue(mixed.changed)
        assertEquals(listOf("c", "b"), mixed.newlyHiddenInstalled)
        assertEquals(listOf("newMissing2", "newMissing1"), mixed.newlyHiddenUnavailable)
        assertEquals(listOf("a"), mixed.newlyShownInstalled)
        assertEquals(listOf("oldMissing"), mixed.newlyShownUnavailable)
        assertEquals(listOf("newMissing2", "newMissing1"), mixed.unavailableHidden)

        // Simultaneous hide + show keeping same count (2 -> 2)
        val swap = HiddenAppsDiff.compute(
            currentHidden = setOf("a", "b"),
            proposedHidden = setOf("b", "c"),
            installedIds = installed,
        )
        assertTrue(swap.changed)
        assertEquals(listOf("c"), swap.newlyHiddenInstalled)
        assertEquals(listOf("a"), swap.newlyShownInstalled)

        // Reset (3 -> 0)
        val reset = HiddenAppsDiff.compute(
            currentHidden = setOf("a", "b", "missing"),
            proposedHidden = emptySet(),
            installedIds = installed,
        )
        assertTrue(reset.changed)
        assertEquals(emptyList(), reset.newlyHiddenInstalled)
        assertEquals(listOf("a", "b"), reset.newlyShownInstalled)
        assertEquals(listOf("missing"), reset.newlyShownUnavailable)
        assertEquals(emptyList(), reset.unavailableHidden)
    }
}
