package com.georgebuilds.tvhome.core

import kotlin.test.Test
import kotlin.test.assertEquals

class TvInputPortTest {
    @Test fun classifiesAllPortTypesAndExtractsVisiblePortNumbers() {
        assertEquals(
            TvInputBadge(TvInputBadgeKind.HDMI, "HDMI 1", 0, 1),
            TvInputPort.badgeFor(TvInputPort.TYPE_HDMI, "HDMI 1"),
        )
        assertEquals(
            TvInputBadge(TvInputBadgeKind.HDMI, "HDMI 2", 0, 2),
            TvInputPort.badgeFor(TvInputPort.TYPE_HDMI, "HDMI2"),
        )
        assertEquals(
            TvInputBadge(TvInputBadgeKind.HDMI, "HDMI 3", 0, 3),
            TvInputPort.badgeFor(TvInputPort.TYPE_HDMI, "HDMI 3 (eARC)"),
        )
        assertEquals(
            TvInputBadge(TvInputBadgeKind.HDMI, "HDMI", 0, 0),
            TvInputPort.badgeFor(TvInputPort.TYPE_HDMI, "HDMI"),
        )
        assertEquals(
            TvInputBadge(TvInputBadgeKind.TUNER, "TUNER", 1, 0),
            TvInputPort.badgeFor(TvInputPort.TYPE_TUNER, "TV Tuner"),
        )
        assertEquals(
            TvInputBadge(TvInputBadgeKind.DISPLAY_PORT, "DP 1", 2, 1),
            TvInputPort.badgeFor(TvInputPort.TYPE_DISPLAY_PORT, "DisplayPort 1"),
        )
        assertEquals(
            TvInputBadge(TvInputBadgeKind.DISPLAY_PORT, "DP", 2, 0),
            TvInputPort.badgeFor(TvInputPort.TYPE_DISPLAY_PORT, "DisplayPort"),
        )
        assertEquals(
            TvInputBadge(TvInputBadgeKind.AV, "AV", 3, 2),
            TvInputPort.badgeFor(TvInputPort.TYPE_COMPOSITE, "AV 2"),
        )
        assertEquals(
            TvInputBadge(TvInputBadgeKind.AV, "COMP", 4, 0),
            TvInputPort.badgeFor(TvInputPort.TYPE_COMPONENT, "Component"),
        )
        assertEquals(
            TvInputBadge(TvInputBadgeKind.AV, "SCART", 5, 0),
            TvInputPort.badgeFor(TvInputPort.TYPE_SCART, "SCART"),
        )
        assertEquals(
            TvInputBadge(TvInputBadgeKind.AV, "S-VID", 6, 0),
            TvInputPort.badgeFor(TvInputPort.TYPE_SVIDEO, "S-Video"),
        )
        assertEquals(
            TvInputBadge(TvInputBadgeKind.AV, "DVI", 7, 0),
            TvInputPort.badgeFor(TvInputPort.TYPE_DVI, "DVI"),
        )
        assertEquals(
            TvInputBadge(TvInputBadgeKind.AV, "VGA", 8, 0),
            TvInputPort.badgeFor(TvInputPort.TYPE_VGA, "VGA"),
        )
        assertEquals(
            TvInputBadge(TvInputBadgeKind.AV, "INPUT", 9, 0),
            TvInputPort.badgeFor(TvInputPort.TYPE_OTHER, "Other"),
        )
        assertEquals(
            TvInputBadge(TvInputBadgeKind.AV, "INPUT", 9, 0),
            TvInputPort.badgeFor(9999, "OEM Custom"),
        )
    }

    @Test fun fallbackLabelsCoverAllKnownAndUnknownTypes() {
        assertEquals("HDMI", TvInputPort.fallbackLabel(TvInputPort.TYPE_HDMI))
        assertEquals("TV Tuner", TvInputPort.fallbackLabel(TvInputPort.TYPE_TUNER))
        assertEquals("DisplayPort", TvInputPort.fallbackLabel(TvInputPort.TYPE_DISPLAY_PORT))
        assertEquals("AV", TvInputPort.fallbackLabel(TvInputPort.TYPE_COMPOSITE))
        assertEquals("Component", TvInputPort.fallbackLabel(TvInputPort.TYPE_COMPONENT))
        assertEquals("SCART", TvInputPort.fallbackLabel(TvInputPort.TYPE_SCART))
        assertEquals("S-Video", TvInputPort.fallbackLabel(TvInputPort.TYPE_SVIDEO))
        assertEquals("DVI", TvInputPort.fallbackLabel(TvInputPort.TYPE_DVI))
        assertEquals("VGA", TvInputPort.fallbackLabel(TvInputPort.TYPE_VGA))
        assertEquals("TV Input", TvInputPort.fallbackLabel(TvInputPort.TYPE_OTHER))
        assertEquals("TV Input", TvInputPort.fallbackLabel(42))
    }

    @Test fun portNumberExtractionIgnoresMultiDigitAndHardwareSuffixes() {
        assertEquals(0, TvInputPort.extractPortNumber("HDMI 12"))
        assertEquals(0, TvInputPort.extractPortNumber("HW5"))
        assertEquals(4, TvInputPort.extractPortNumber("HDMI 4"))
    }

    @Test fun disambiguatesDuplicateOemLabelsDeterministicallyWithoutTouchingDistinctLabels() {
        val mixed = TvInputPort.disambiguateLabels(
            listOf(
                "input:com.oem/.HdmiB/HW6" to "HDMI",
                "input:com.oem/.HdmiA/HW5" to "hdmi",
                "input:com.oem/.Hdmi3/HW7" to "HDMI 3 (eARC)",
                "input:com.oem/.Tuner/T0" to "TV Tuner",
            ),
        )
        assertEquals("hdmi 1", mixed["input:com.oem/.HdmiA/HW5"])
        assertEquals("HDMI 2", mixed["input:com.oem/.HdmiB/HW6"])
        assertEquals("HDMI 3 (eARC)", mixed["input:com.oem/.Hdmi3/HW7"])
        assertEquals("TV Tuner", mixed["input:com.oem/.Tuner/T0"])
    }
}
