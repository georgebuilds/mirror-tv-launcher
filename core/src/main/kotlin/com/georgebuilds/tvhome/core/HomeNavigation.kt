package com.georgebuilds.tvhome.core

enum class HomeDirection { LEFT, RIGHT, UP, DOWN }

class HomeNavigation(private val count: Int, private val layout: HomeLayout, private val rail: RailPosition = RailPosition.LEFT) {
    companion object {
        const val ALL_APPS = -5
        const val SETUP_PRIMARY = -4
        const val SETUP_SKIP = -3
        const val SETTINGS = -2
        const val PROFILE = -1
        const val PAGE_SIZE = 6
    }

    fun step(
        focus: Int,
        lastApp: Int,
        direction: HomeDirection,
        hasSetupCard: Boolean = false,
        cardOrigin: Int = SETTINGS,
    ): Int {
        if (focus == SETUP_PRIMARY || focus == SETUP_SKIP) {
            return when (direction) {
                HomeDirection.LEFT -> SETUP_PRIMARY
                HomeDirection.RIGHT -> SETUP_SKIP
                HomeDirection.UP -> focus
                HomeDirection.DOWN -> restoreOrigin(cardOrigin)
            }
        }
        val towardRail = if (rail == RailPosition.LEFT) HomeDirection.LEFT else HomeDirection.RIGHT
        if (focus < 0) return when (direction) {
            HomeDirection.UP -> when (focus) {
                SETTINGS -> if (hasSetupCard) SETUP_PRIMARY else SETTINGS
                ALL_APPS -> SETTINGS
                else -> ALL_APPS
            }
            HomeDirection.DOWN -> when (focus) {
                SETTINGS -> ALL_APPS
                ALL_APPS -> PROFILE
                else -> PROFILE
            }
            towardRail -> focus
            else -> if (count > 0) lastApp.coerceIn(0, count - 1) else focus
        }
        val next = move(focus, direction)
        return when {
            next == focus && direction == HomeDirection.UP && hasSetupCard -> SETUP_PRIMARY
            next == focus && direction == towardRail -> SETTINGS
            else -> next
        }
    }

    private fun restoreOrigin(cardOrigin: Int): Int = when {
        cardOrigin in 0 until count -> cardOrigin
        cardOrigin == ALL_APPS -> ALL_APPS
        cardOrigin == PROFILE -> PROFILE
        else -> SETTINGS
    }

    fun move(index: Int, direction: HomeDirection): Int {
        if (index !in 0 until count) return index
        val columns = layout.columns
        return when (direction) {
            HomeDirection.LEFT -> if (index % columns > 0) index - 1 else index
            HomeDirection.RIGHT -> if (index % columns < columns - 1 && index + 1 < count) index + 1 else index
            HomeDirection.UP -> if (index >= columns) index - columns else index
            HomeDirection.DOWN -> if (index / columns < (count - 1) / columns) {
                (index + columns).coerceAtMost(count - 1)
            } else index
        }
    }
}
