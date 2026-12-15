package com.georgebuilds.tvhome.core

import com.georgebuilds.tvhome.core.AllAppsColumn.APP
import com.georgebuilds.tvhome.core.AllAppsColumn.VISIBILITY
import com.georgebuilds.tvhome.core.HomeDirection.DOWN
import com.georgebuilds.tvhome.core.HomeDirection.LEFT
import com.georgebuilds.tvhome.core.HomeDirection.RIGHT
import com.georgebuilds.tvhome.core.HomeDirection.UP
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AllAppsNavigationTest {
    @Test fun stepClampsVerticallyAndSwitchesColumnsAcrossCounts() {
        val zero = AllAppsFocus(0, APP)
        assertEquals(zero, AllAppsNavigation.step(zero, DOWN, 0))
        assertEquals(zero, AllAppsNavigation.step(zero, RIGHT, -1))

        val oneApp = AllAppsFocus(0, APP)
        assertEquals(AllAppsFocus(0, APP), AllAppsNavigation.step(oneApp, UP, 1))
        assertEquals(AllAppsFocus(0, APP), AllAppsNavigation.step(oneApp, DOWN, 1))
        assertEquals(AllAppsFocus(0, APP), AllAppsNavigation.step(oneApp, LEFT, 1))
        assertEquals(AllAppsFocus(0, VISIBILITY), AllAppsNavigation.step(oneApp, RIGHT, 1))

        val oneVis = AllAppsFocus(0, VISIBILITY)
        assertEquals(AllAppsFocus(0, VISIBILITY), AllAppsNavigation.step(oneVis, UP, 1))
        assertEquals(AllAppsFocus(0, VISIBILITY), AllAppsNavigation.step(oneVis, DOWN, 1))
        assertEquals(AllAppsFocus(0, APP), AllAppsNavigation.step(oneVis, LEFT, 1))
        assertEquals(AllAppsFocus(0, VISIBILITY), AllAppsNavigation.step(oneVis, RIGHT, 1))

        // count = 2
        assertEquals(AllAppsFocus(1, APP), AllAppsNavigation.step(AllAppsFocus(0, APP), DOWN, 2))
        assertEquals(AllAppsFocus(1, APP), AllAppsNavigation.step(AllAppsFocus(1, APP), DOWN, 2))
        assertEquals(AllAppsFocus(0, VISIBILITY), AllAppsNavigation.step(AllAppsFocus(1, VISIBILITY), UP, 2))

        // count = 10, including out-of-range starting index clamping
        assertEquals(AllAppsFocus(4, VISIBILITY), AllAppsNavigation.step(AllAppsFocus(3, VISIBILITY), DOWN, 10))
        assertEquals(AllAppsFocus(2, VISIBILITY), AllAppsNavigation.step(AllAppsFocus(3, VISIBILITY), UP, 10))
        assertEquals(AllAppsFocus(9, APP), AllAppsNavigation.step(AllAppsFocus(25, APP), DOWN, 10))
        assertEquals(AllAppsFocus(0, APP), AllAppsNavigation.step(AllAppsFocus(-5, APP), UP, 10))
    }

    @Test fun restoreTracksKeyMovementFallbackAndEmptyCatalog() {
        val keys = listOf("a", "b", "c")
        assertEquals(AllAppsFocus(1, APP), AllAppsNavigation.restore(FocusAnchor("b", 0), APP, keys))
        assertEquals(AllAppsFocus(2, VISIBILITY), AllAppsNavigation.restore(FocusAnchor("c", 0), VISIBILITY, keys))
        assertEquals(AllAppsFocus(2, VISIBILITY), AllAppsNavigation.restore(FocusAnchor("gone", 5), VISIBILITY, keys))
        assertEquals(AllAppsFocus(1, APP), AllAppsNavigation.restore(FocusAnchor("gone", 1), APP, keys))
        assertNull(AllAppsNavigation.restore(FocusAnchor("a", 0), APP, emptyList()))
    }
}
