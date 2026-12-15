package com.georgebuilds.tvhome.core

import com.georgebuilds.tvhome.core.AllAppsColumn.APP
import com.georgebuilds.tvhome.core.AllAppsColumn.APP_INFO
import com.georgebuilds.tvhome.core.AllAppsColumn.VISIBILITY
import com.georgebuilds.tvhome.core.HomeDirection.DOWN
import com.georgebuilds.tvhome.core.HomeDirection.LEFT
import com.georgebuilds.tvhome.core.HomeDirection.RIGHT
import com.georgebuilds.tvhome.core.HomeDirection.UP
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AllAppsNavigationTest {
    @Test fun stepClampsVerticallyAndSwitchesThreeColumnsAcrossCounts() {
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
        assertEquals(AllAppsFocus(0, APP_INFO), AllAppsNavigation.step(oneVis, RIGHT, 1))

        val oneInfo = AllAppsFocus(0, APP_INFO)
        assertEquals(AllAppsFocus(0, APP_INFO), AllAppsNavigation.step(oneInfo, UP, 1))
        assertEquals(AllAppsFocus(0, APP_INFO), AllAppsNavigation.step(oneInfo, DOWN, 1))
        assertEquals(AllAppsFocus(0, VISIBILITY), AllAppsNavigation.step(oneInfo, LEFT, 1))
        assertEquals(AllAppsFocus(0, APP_INFO), AllAppsNavigation.step(oneInfo, RIGHT, 1))

        // count = 2
        assertEquals(AllAppsFocus(1, APP), AllAppsNavigation.step(AllAppsFocus(0, APP), DOWN, 2))
        assertEquals(AllAppsFocus(1, APP), AllAppsNavigation.step(AllAppsFocus(1, APP), DOWN, 2))
        assertEquals(AllAppsFocus(0, VISIBILITY), AllAppsNavigation.step(AllAppsFocus(1, VISIBILITY), UP, 2))
        assertEquals(AllAppsFocus(1, APP_INFO), AllAppsNavigation.step(AllAppsFocus(0, APP_INFO), DOWN, 2))
        assertEquals(AllAppsFocus(0, APP_INFO), AllAppsNavigation.step(AllAppsFocus(1, APP_INFO), UP, 2))

        // count = 10, including out-of-range starting index clamping
        assertEquals(AllAppsFocus(4, VISIBILITY), AllAppsNavigation.step(AllAppsFocus(3, VISIBILITY), DOWN, 10))
        assertEquals(AllAppsFocus(2, VISIBILITY), AllAppsNavigation.step(AllAppsFocus(3, VISIBILITY), UP, 10))
        assertEquals(AllAppsFocus(4, APP_INFO), AllAppsNavigation.step(AllAppsFocus(3, APP_INFO), DOWN, 10))
        assertEquals(AllAppsFocus(2, APP_INFO), AllAppsNavigation.step(AllAppsFocus(3, APP_INFO), UP, 10))
        assertEquals(AllAppsFocus(9, APP), AllAppsNavigation.step(AllAppsFocus(25, APP), DOWN, 10))
        assertEquals(AllAppsFocus(0, APP), AllAppsNavigation.step(AllAppsFocus(-5, APP), UP, 10))
    }

    @Test fun stepAndRestoreClampAppInfoOnNonAppRows() {
        // Row 1 has no App info (e.g. hardware input row)
        val hasInfo: (Int) -> Boolean = { it != 1 }

        // RIGHT from VISIBILITY stops on VISIBILITY when row lacks App info
        assertEquals(AllAppsFocus(1, VISIBILITY), AllAppsNavigation.step(AllAppsFocus(1, VISIBILITY), RIGHT, 3, hasInfo))
        // RIGHT from VISIBILITY enters APP_INFO when row has App info
        assertEquals(AllAppsFocus(0, APP_INFO), AllAppsNavigation.step(AllAppsFocus(0, VISIBILITY), RIGHT, 3, hasInfo))
        // Starting on APP_INFO on a row without App info clamps before moving
        assertEquals(AllAppsFocus(1, APP), AllAppsNavigation.step(AllAppsFocus(1, APP_INFO), LEFT, 3, hasInfo))
        // Stepping DOWN from APP_INFO onto a non-app row clamps to VISIBILITY
        assertEquals(AllAppsFocus(1, VISIBILITY), AllAppsNavigation.step(AllAppsFocus(0, APP_INFO), DOWN, 3, hasInfo))
        // Stepping UP from APP_INFO onto a non-app row clamps to VISIBILITY
        assertEquals(AllAppsFocus(1, VISIBILITY), AllAppsNavigation.step(AllAppsFocus(2, APP_INFO), UP, 3, hasInfo))
        // Stepping UP/DOWN in APP column on a non-app row stays APP
        assertEquals(AllAppsFocus(1, APP), AllAppsNavigation.step(AllAppsFocus(0, APP), DOWN, 3, hasInfo))

        val keys = listOf("appA", "input1", "appB")
        assertEquals(AllAppsFocus(0, APP_INFO), AllAppsNavigation.restore(FocusAnchor("appA", 0), APP_INFO, keys, hasInfo))
        assertEquals(AllAppsFocus(1, VISIBILITY), AllAppsNavigation.restore(FocusAnchor("input1", 1), APP_INFO, keys, hasInfo))
        assertEquals(AllAppsFocus(1, APP), AllAppsNavigation.restore(FocusAnchor("input1", 1), APP, keys, hasInfo))
    }

    @Test fun restoreTracksKeyMovementFallbackAndEmptyCatalog() {
        val keys = listOf("a", "b", "c")
        assertEquals(AllAppsFocus(1, APP), AllAppsNavigation.restore(FocusAnchor("b", 0), APP, keys))
        assertEquals(AllAppsFocus(2, VISIBILITY), AllAppsNavigation.restore(FocusAnchor("c", 0), VISIBILITY, keys))
        assertEquals(AllAppsFocus(2, APP_INFO), AllAppsNavigation.restore(FocusAnchor("c", 0), APP_INFO, keys))
        assertEquals(AllAppsFocus(2, APP_INFO), AllAppsNavigation.restore(FocusAnchor("gone", 5), APP_INFO, keys))
        assertEquals(AllAppsFocus(1, APP), AllAppsNavigation.restore(FocusAnchor("gone", 1), APP, keys))
        assertNull(AllAppsNavigation.restore(FocusAnchor("a", 0), APP, emptyList()))
    }
}
