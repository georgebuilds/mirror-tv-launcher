package com.georgebuilds.tvhome.core

enum class HomeDirection { LEFT, RIGHT, UP, DOWN }

class HomeNavigation(private val count: Int, private val layout: HomeLayout) {
    companion object {
        const val SETTINGS = -2
        const val PROFILE = -1
        const val PAGE_SIZE = 6
    }

    fun step(focus: Int, lastApp: Int, direction: HomeDirection): Int {
        if (focus < 0) return when (direction) {
            HomeDirection.UP -> SETTINGS
            HomeDirection.DOWN -> PROFILE
            HomeDirection.RIGHT -> if (count > 0) lastApp.coerceIn(0, count - 1) else focus
            HomeDirection.LEFT -> focus
        }
        return if (direction == HomeDirection.LEFT && focus % layout.columns == 0) SETTINGS
        else move(focus, direction)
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
