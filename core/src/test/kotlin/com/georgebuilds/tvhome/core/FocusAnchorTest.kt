package com.georgebuilds.tvhome.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class FocusAnchorTest {
    @Test fun selectionFollowsTheAppAcrossReordering() {
        assertEquals(2, FocusAnchor("player", 0).restore(listOf("settings", "music", "player")))
    }

    @Test fun removalUsesTheNearestRemainingPosition() {
        val remaining = listOf("settings", "music", "photos")
        assertEquals(1, FocusAnchor("player", 1).restore(remaining))
        assertEquals(2, FocusAnchor("player", 4).restore(remaining))
    }

    @Test fun firstVisitSelectsTheFirstAvailableAction() {
        assertEquals(0, FocusAnchor(null, -1).restore(listOf("settings")))
    }

    @Test fun emptyCatalogHasNoSelection() {
        assertNull(FocusAnchor("music", 2).restore(emptyList()))
    }
}
