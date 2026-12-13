package com.georgebuilds.tvhome.core

enum class HomeDirection { LEFT, RIGHT, UP, DOWN }

class HomeNavigation(private val count: Int, private val layout: HomeLayout, private val rail: RailPosition = RailPosition.LEFT) {
    companion object {
        const val SETTINGS = -2
        const val PROFILE = -1
        const val PAGE_SIZE = 6
    }

    fun step(focus: Int, lastApp: Int, direction: HomeDirection): Int {
        val towardRail = if (rail == RailPosition.LEFT) HomeDirection.LEFT else HomeDirection.RIGHT
        if (focus < 0) return when (direction) {
            HomeDirection.UP -> SETTINGS
            HomeDirection.DOWN -> PROFILE
            towardRail -> focus
            else -> if (count > 0) lastApp.coerceIn(0, count - 1) else focus
        }
        val next = move(focus, direction)
        return if (next == focus && direction == towardRail) SETTINGS else next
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
