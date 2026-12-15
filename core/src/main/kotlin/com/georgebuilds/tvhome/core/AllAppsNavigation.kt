package com.georgebuilds.tvhome.core

enum class AllAppsColumn { APP, VISIBILITY }

data class AllAppsFocus(val index: Int, val column: AllAppsColumn)

object AllAppsNavigation {
    fun step(focus: AllAppsFocus, direction: HomeDirection, count: Int): AllAppsFocus {
        if (count <= 0) return focus
        val index = focus.index.coerceIn(0, count - 1)
        return when (direction) {
            HomeDirection.UP -> AllAppsFocus((index - 1).coerceAtLeast(0), focus.column)
            HomeDirection.DOWN -> AllAppsFocus((index + 1).coerceAtMost(count - 1), focus.column)
            HomeDirection.LEFT -> AllAppsFocus(index, AllAppsColumn.APP)
            HomeDirection.RIGHT -> AllAppsFocus(index, AllAppsColumn.VISIBILITY)
        }
    }

    fun restore(anchor: FocusAnchor, column: AllAppsColumn, keys: List<String>): AllAppsFocus? {
        val index = anchor.restore(keys) ?: return null
        return AllAppsFocus(index, column)
    }
}
