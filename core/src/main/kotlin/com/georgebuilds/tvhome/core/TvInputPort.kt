package com.georgebuilds.tvhome.core

import java.util.Locale

enum class TvInputBadgeKind {
    HDMI,
    TUNER,
    DISPLAY_PORT,
    AV,
}

data class TvInputBadge(
    val kind: TvInputBadgeKind,
    val code: String,
    val sortGroup: Int,
    val portNumber: Int,
)

object TvInputPort {
    const val TYPE_TUNER = 0
    const val TYPE_OTHER = 1000
    const val TYPE_COMPOSITE = 1001
    const val TYPE_SVIDEO = 1002
    const val TYPE_SCART = 1003
    const val TYPE_COMPONENT = 1004
    const val TYPE_VGA = 1005
    const val TYPE_DVI = 1006
    const val TYPE_HDMI = 1007
    const val TYPE_DISPLAY_PORT = 1008

    private val PORT_NUMBER_REGEX = Regex(
        """(?:^|[\s\-_/]|(?:hdmi|dp|displayport|av|comp|component|scart|vga|dvi|svideo|s-video|input|port))([1-9])(?![0-9])""",
        RegexOption.IGNORE_CASE,
    )

    fun fallbackLabel(typeCode: Int): String = when (typeCode) {
        TYPE_HDMI -> "HDMI"
        TYPE_TUNER -> "TV Tuner"
        TYPE_DISPLAY_PORT -> "DisplayPort"
        TYPE_COMPOSITE -> "AV"
        TYPE_COMPONENT -> "Component"
        TYPE_SCART -> "SCART"
        TYPE_SVIDEO -> "S-Video"
        TYPE_DVI -> "DVI"
        TYPE_VGA -> "VGA"
        else -> "TV Input"
    }

    fun extractPortNumber(label: String): Int {
        val match = PORT_NUMBER_REGEX.find(label) ?: return 0
        return match.groupValues[1].toInt()
    }

    fun badgeFor(typeCode: Int, label: String): TvInputBadge {
        val port = extractPortNumber(label)
        return when (typeCode) {
            TYPE_HDMI -> TvInputBadge(
                kind = TvInputBadgeKind.HDMI,
                code = if (port > 0) "HDMI $port" else "HDMI",
                sortGroup = 0,
                portNumber = port,
            )
            TYPE_TUNER -> TvInputBadge(
                kind = TvInputBadgeKind.TUNER,
                code = "TUNER",
                sortGroup = 1,
                portNumber = port,
            )
            TYPE_DISPLAY_PORT -> TvInputBadge(
                kind = TvInputBadgeKind.DISPLAY_PORT,
                code = if (port > 0) "DP $port" else "DP",
                sortGroup = 2,
                portNumber = port,
            )
            TYPE_COMPOSITE -> TvInputBadge(TvInputBadgeKind.AV, "AV", 3, port)
            TYPE_COMPONENT -> TvInputBadge(TvInputBadgeKind.AV, "COMP", 4, port)
            TYPE_SCART -> TvInputBadge(TvInputBadgeKind.AV, "SCART", 5, port)
            TYPE_SVIDEO -> TvInputBadge(TvInputBadgeKind.AV, "S-VID", 6, port)
            TYPE_DVI -> TvInputBadge(TvInputBadgeKind.AV, "DVI", 7, port)
            TYPE_VGA -> TvInputBadge(TvInputBadgeKind.AV, "VGA", 8, port)
            else -> TvInputBadge(TvInputBadgeKind.AV, "INPUT", 9, port)
        }
    }

    fun disambiguateLabels(entries: List<Pair<String, String>>): Map<String, String> {
        val grouped = entries.groupBy { it.second.lowercase(Locale.ROOT) }
        val result = linkedMapOf<String, String>()
        for ((_, group) in grouped) {
            if (group.size == 1) {
                val single = group[0]
                result[single.first] = single.second
            } else {
                val sorted = group.sortedBy { it.first }
                sorted.forEachIndexed { index, (key, label) ->
                    result[key] = "$label ${index + 1}"
                }
            }
        }
        return result
    }
}
