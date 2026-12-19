package com.georgebuilds.tvhome.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TargetIdTest {
    @Test fun inputKeyPrefixesRawId() {
        assertEquals("input:com.oem/.Hdmi1/HW5", TargetId.inputKey("com.oem/.Hdmi1/HW5"))
    }

    @Test fun validatesHardwareInputIdsAndRejectsMalformedValues() {
        val valid = listOf(
            "input:com.droidlogic.tvinput/.services.Hdmi1InputService/HW5",
            "input:com.oem.tv/.Tuner_0\$Inner:1@host+port-a",
            "input:A",
            "input:" + "a".repeat(TargetId.MAX_INPUT_RAW_LENGTH),
        )
        for (id in valid) {
            assertTrue(TargetId.isInputId(id), id)
            assertFalse(TargetId.isComponent(id), id)
            assertTrue(TargetId.isValidTarget(id), id)
        }

        val invalid = listOf(
            "",
            "com.example/com.example.App",
            "input:",
            "input:" + "a".repeat(TargetId.MAX_INPUT_RAW_LENGTH + 1),
            "input:com.oem/bad space",
            "input:com.oem/bad\nline",
            "input:com.oem/bad?query",
            "input:com.oem/bad#frag",
            "input:com.oem/bad*star",
            "input:com.oem/bad~tilde",
        )
        for (id in invalid) {
            assertFalse(TargetId.isInputId(id), id)
        }
    }

    @Test fun validatesAndroidComponentIdsAndSectionRefs() {
        val valid = listOf(
            "com.example/com.example.Main",
            "com.example/com.example.Écran\$Entry",
            "a/b",
        )
        for (id in valid) {
            assertTrue(TargetId.isComponent(id), id)
            assertFalse(TargetId.isInputId(id), id)
            assertTrue(TargetId.isValidTarget(id), id)
        }

        val invalid = listOf(
            "",
            "single",
            "a/b/c",
            "/com.example.Main",
            "com.example/",
            "com..example/com.example.Main",
            "com.example/3Player",
            "com.example/com.example.Bad-Name",
            "com.example/com.example.Ignorable\u0001Char",
            "settings",
            "all_apps",
            "profile",
        )
        for (id in invalid) {
            assertFalse(TargetId.isComponent(id), id)
            assertFalse(TargetId.isValidTarget(id), id)
        }

        assertEquals("section:watch", TargetId.sectionRef("watch"))
        assertEquals("watch", TargetId.sectionIdOf("section:watch"))
        assertTrue(TargetId.isSectionRef("section:watch-2"))
        assertNull(TargetId.sectionIdOf("watch"))
        assertNull(TargetId.sectionIdOf("section:"))
        assertNull(TargetId.sectionIdOf("section:Watch"))
        assertFalse(TargetId.isSectionRef("section:Bad_Id"))
    }
}
