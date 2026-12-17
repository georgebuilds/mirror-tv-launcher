package com.georgebuilds.tvhome.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EffectiveOrderTest {
    private val installed = listOf("b/B", "a/A", "c/C")
    private val stored = HomeProfile(order = listOf("b/B", "gone/G"))
    private val shown = listOf("b/B", "gone/G", "a/A", "c/C")

    @Test fun theShownOrderIsTheSavedOrderThenTheRestOfTheInstalledItems() {
        assertEquals(shown, stored.effectiveOrder(installed))
        assertEquals(installed, HomeProfile().effectiveOrder(installed))
        // The same sequence the TV writes down when a file asks for no order.
        assertEquals(ProfileImport(emptyList(), null).mergeOrder(stored, installed), stored.effectiveOrder(installed))
    }

    @Test fun writingDownTheShownOrderIsNotAnOrderChange() {
        assertFalse(stored.changesOrder(stored, installed))
        assertFalse(stored.changesOrder(stored.copy(order = shown), installed))
        assertFalse(HomeProfile().changesOrder(HomeProfile(order = installed), installed))

        val sent = ProfileImport(shown, HomeAppearance(theme = HomeTheme.HEARTH)).propose(stored, installed)
        assertFalse(stored.changesOrder(sent, installed))
    }

    @Test fun movingDroppingOrClearingEntriesIsStillAnOrderChange() {
        assertTrue(stored.changesOrder(stored.copy(order = listOf("b/B", "gone/G", "c/C", "a/A")), installed))
        // An entry for an app that is not installed counts too, wherever it moves to.
        assertTrue(stored.changesOrder(stored.copy(order = listOf("gone/G", "b/B", "a/A", "c/C")), installed))
        assertTrue(stored.changesOrder(stored.copy(order = installed), installed))
        assertTrue(stored.changesOrder(HomeProfile(), installed))
    }
}
