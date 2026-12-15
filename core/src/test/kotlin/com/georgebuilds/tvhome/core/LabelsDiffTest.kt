package com.georgebuilds.tvhome.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LabelsDiffTest {
    @Test fun computesAddedUpdatedRemovedUnchangedAndUnavailableLabels() {
        val hdmi1 = "input:com.oem/.Hdmi1/HW1"
        val hdmi2 = "input:com.oem/.Hdmi2/HW2"
        val tuner = "input:com.oem/.Tuner/T0"
        val absent = "input:com.oem/.Hdmi4/HW4"
        val oldAbsent = "input:com.oem/.Old/HW9"

        val diff = LabelsDiff.compute(
            currentLabels = mapOf(
                hdmi1 to "Console",
                hdmi2 to "Apple TV",
                tuner to "Broadcast",
                oldAbsent to "Legacy",
            ),
            proposedLabels = mapOf(
                hdmi1 to "PS5",
                hdmi2 to "Apple TV",
                absent to "Retro",
            ),
            availableIds = setOf(hdmi1, hdmi2, tuner),
        )

        assertTrue(diff.changed)
        assertEquals(listOf(LabelChange(absent, null, "Retro", available = false)), diff.added)
        assertEquals(listOf(LabelChange(hdmi1, "Console", "PS5", available = true)), diff.updated)
        assertEquals(
            listOf(
                LabelChange(oldAbsent, "Legacy", null, available = false),
                LabelChange(tuner, "Broadcast", null, available = true),
            ),
            diff.removed,
        )
        assertEquals(listOf(absent), diff.unavailableLabels)
    }

    @Test fun identicalLabelsReportUnchanged() {
        val hdmi1 = "input:com.oem/.Hdmi1/HW1"
        val diff = LabelsDiff.compute(
            currentLabels = mapOf(hdmi1 to "PS5"),
            proposedLabels = mapOf(hdmi1 to "PS5"),
            availableIds = setOf(hdmi1),
        )
        assertFalse(diff.changed)
        assertTrue(diff.added.isEmpty())
        assertTrue(diff.updated.isEmpty())
        assertTrue(diff.removed.isEmpty())
        assertTrue(diff.unavailableLabels.isEmpty())
    }
}
