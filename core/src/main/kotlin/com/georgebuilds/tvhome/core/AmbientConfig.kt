package com.georgebuilds.tvhome.core

enum class AmbientDisplayPreset(
    val label: String,
    val showClock: Boolean,
    val showPanels: Boolean,
) {
    CLOCK_AND_PANELS("Clock & panels", showClock = true, showPanels = true),
    CLOCK_ONLY("Clock only", showClock = true, showPanels = false),
    BLACKOUT("Blackout", showClock = false, showPanels = false),
}

data class AmbientConfig(
    val idleMinutes: Int = 0,
    val showClock: Boolean = true,
    val showPanels: Boolean = true,
) {
    init {
        require(idleMinutes in ALLOWED_IDLE_MINUTES) { "Unsupported ambient idleMinutes: $idleMinutes" }
    }

    val isDefault: Boolean get() = this == DEFAULT
    val isAutoEnabled: Boolean get() = idleMinutes > 0
    val idleTimeoutMs: Long get() = idleMinutes * 60_000L

    fun isEffectiveBlackout(hasPanels: Boolean): Boolean = !showClock && (!showPanels || !hasPanels)

    val timerLabel: String
        get() = if (idleMinutes == 0) "Off" else "$idleMinutes min"

    val displayLabel: String
        get() = when {
            showClock && showPanels -> AmbientDisplayPreset.CLOCK_AND_PANELS.label
            showClock -> AmbientDisplayPreset.CLOCK_ONLY.label
            showPanels -> "Panels only"
            else -> AmbientDisplayPreset.BLACKOUT.label
        }

    val summaryLabel: String
        get() = when {
            isDefault -> "Off"
            idleMinutes == 0 -> "Off ($displayLabel)"
            else -> "$idleMinutes min ($displayLabel)"
        }

    fun stepIdleMinutes(delta: Int): AmbientConfig {
        val index = ALLOWED_IDLE_MINUTES.indexOf(idleMinutes)
        val next = ALLOWED_IDLE_MINUTES[Math.floorMod(index + delta, ALLOWED_IDLE_MINUTES.size)]
        return copy(idleMinutes = next)
    }

    fun stepDisplay(delta: Int): AmbientConfig {
        val presets = AmbientDisplayPreset.entries
        val currentIndex = when {
            showClock && showPanels -> AmbientDisplayPreset.CLOCK_AND_PANELS.ordinal
            showClock -> AmbientDisplayPreset.CLOCK_ONLY.ordinal
            !showPanels -> AmbientDisplayPreset.BLACKOUT.ordinal
            else -> -1
        }
        val next = when {
            currentIndex >= 0 -> presets[Math.floorMod(currentIndex + delta, presets.size)]
            delta >= 0 -> AmbientDisplayPreset.CLOCK_AND_PANELS
            else -> AmbientDisplayPreset.BLACKOUT
        }
        return copy(showClock = next.showClock, showPanels = next.showPanels)
    }

    companion object {
        val ALLOWED_IDLE_MINUTES: List<Int> = listOf(0, 5, 10, 15, 30)
        val DEFAULT = AmbientConfig()

        fun isAllowedIdleMinutes(minutes: Int): Boolean = minutes in ALLOWED_IDLE_MINUTES
    }
}
