package com.georgebuilds.tvhome.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ShownAppsDiffTest {
    @Test fun reportsNoOpShowHideSimultaneousSwapAndReset() {
        val installed = setOf("a", "b", "c")

        // No-op regardless of set/list iteration order
        val noOp = ShownAppsDiff.compute(
            currentShown = linkedSetOf("a", "b"),
            proposedShown = linkedSetOf("b", "a"),
            installedIds = installed,
            importedShownOrder = listOf("b", "a"),
        )
        assertFalse(noOp.changed)
        assertEquals(emptyList(), noOp.newlyShownInstalled)
        assertEquals(emptyList(), noOp.newlyShownUnavailable)
        assertEquals(emptyList(), noOp.newlyHiddenInstalled)
        assertEquals(emptyList(), noOp.newlyHiddenUnavailable)
        assertEquals(emptyList(), noOp.unavailableShown)

        // Show installed + show unavailable preserving imported order, while hiding installed + unavailable
        val mixed = ShownAppsDiff.compute(
            currentShown = setOf("a", "oldMissing"),
            proposedShown = setOf("c", "b", "newMissing2", "newMissing1"),
            installedIds = installed,
            importedShownOrder = listOf("c", "newMissing2", "newMissing1"),
        )
        assertTrue(mixed.changed)
        assertEquals(listOf("c", "b"), mixed.newlyShownInstalled)
        assertEquals(listOf("newMissing2", "newMissing1"), mixed.newlyShownUnavailable)
        assertEquals(listOf("a"), mixed.newlyHiddenInstalled)
        assertEquals(listOf("oldMissing"), mixed.newlyHiddenUnavailable)
        assertEquals(listOf("newMissing2", "newMissing1"), mixed.unavailableShown)

        // Simultaneous show + hide keeping same count (2 -> 2) using default importedShownOrder
        val swap = ShownAppsDiff.compute(
            currentShown = setOf("a", "b"),
            proposedShown = setOf("b", "c"),
            installedIds = installed,
        )
        assertTrue(swap.changed)
        assertEquals(listOf("c"), swap.newlyShownInstalled)
        assertEquals(listOf("a"), swap.newlyHiddenInstalled)

        // Reset (3 -> 0)
        val reset = ShownAppsDiff.compute(
            currentShown = setOf("a", "b", "missing"),
            proposedShown = emptySet(),
            installedIds = installed,
        )
        assertTrue(reset.changed)
        assertEquals(emptyList(), reset.newlyShownInstalled)
        assertEquals(listOf("a", "b"), reset.newlyHiddenInstalled)
        assertEquals(listOf("missing"), reset.newlyHiddenUnavailable)
        assertEquals(emptyList(), reset.unavailableShown)
    }
}
