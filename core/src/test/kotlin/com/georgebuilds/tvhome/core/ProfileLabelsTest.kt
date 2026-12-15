package com.georgebuilds.tvhome.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProfileLabelsTest {
    @Test fun sanitizesValidLabelsAndTrimsWhitespace() {
        assertEquals("PS5", ProfileLabels.sanitize("  PS5  "))
        assertEquals("Antenna TV", ProfileLabels.sanitize("Antenna TV"))
        assertEquals("Écran 1", ProfileLabels.sanitize(" Écran 1 "))
        assertEquals("A".repeat(ProfileLabels.MAX_LABEL_LENGTH), ProfileLabels.sanitize("A".repeat(ProfileLabels.MAX_LABEL_LENGTH)))
        assertEquals(
            "A".repeat(ProfileLabels.MAX_LABEL_LENGTH),
            ProfileLabels.sanitize("  " + "A".repeat(ProfileLabels.MAX_LABEL_LENGTH) + "  "),
        )
        assertTrue(ProfileLabels.isPlainUnicode("PS5 (HDMI 1)"))
    }

    @Test fun rejectsBlankOverlongControlAndFormatCharacters() {
        assertNull(ProfileLabels.sanitize(""))
        assertNull(ProfileLabels.sanitize("   "))
        assertNull(ProfileLabels.sanitize("A".repeat(ProfileLabels.MAX_LABEL_LENGTH + 1)))
        assertNull(ProfileLabels.sanitize("PS5\nX"))
        assertNull(ProfileLabels.sanitize("PS5\rX"))
        assertNull(ProfileLabels.sanitize("PS5\tX"))
        assertNull(ProfileLabels.sanitize("PS5\u0000"))
        assertNull(ProfileLabels.sanitize("PS5\u202E"))
        assertNull(ProfileLabels.sanitize("PS5\u200D"))
        assertNull(ProfileLabels.sanitize("PS5\u2028X"))
        assertNull(ProfileLabels.sanitize("PS5\u2029X"))
        assertNull(ProfileLabels.sanitize("PS5\uD800"))

        assertFalse(ProfileLabels.isPlainUnicode("bad\u0007"))
        assertFalse(ProfileLabels.isPlainUnicode("bad\u202E"))
        assertFalse(ProfileLabels.isPlainUnicode("bad\uD800"))
        assertFalse(ProfileLabels.isPlainUnicode("bad\u2028"))
        assertFalse(ProfileLabels.isPlainUnicode("bad\u2029"))
    }
}
