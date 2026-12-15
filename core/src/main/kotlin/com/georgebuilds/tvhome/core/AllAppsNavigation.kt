package com.georgebuilds.tvhome.core

enum class AllAppsColumn { APP, VISIBILITY, APP_INFO }

data class AllAppsFocus(val index: Int, val column: AllAppsColumn)

object AllAppsNavigation {
    fun step(
        focus: AllAppsFocus,
        direction: HomeDirection,
        count: Int,
        rowHasAppInfo: (Int) -> Boolean = { true },
    ): AllAppsFocus {
        if (count <= 0) return focus
        val index = focus.index.coerceIn(0, count - 1)
        val column = clampColumn(focus.column, rowHasAppInfo(index))
        return when (direction) {
            HomeDirection.UP -> {
                val nextIndex = (index - 1).coerceAtLeast(0)
                AllAppsFocus(nextIndex, clampColumn(column, rowHasAppInfo(nextIndex)))
            }
            HomeDirection.DOWN -> {
                val nextIndex = (index + 1).coerceAtMost(count - 1)
                AllAppsFocus(nextIndex, clampColumn(column, rowHasAppInfo(nextIndex)))
            }
            HomeDirection.LEFT -> when (column) {
                AllAppsColumn.APP -> AllAppsFocus(index, AllAppsColumn.APP)
                AllAppsColumn.VISIBILITY -> AllAppsFocus(index, AllAppsColumn.APP)
                AllAppsColumn.APP_INFO -> AllAppsFocus(index, AllAppsColumn.VISIBILITY)
            }
            HomeDirection.RIGHT -> when (column) {
                AllAppsColumn.APP -> AllAppsFocus(index, AllAppsColumn.VISIBILITY)
                AllAppsColumn.VISIBILITY -> if (rowHasAppInfo(index)) {
                    AllAppsFocus(index, AllAppsColumn.APP_INFO)
                } else {
                    AllAppsFocus(index, AllAppsColumn.VISIBILITY)
                }
                AllAppsColumn.APP_INFO -> AllAppsFocus(index, AllAppsColumn.APP_INFO)
            }
        }
    }

    fun restore(
        anchor: FocusAnchor,
        column: AllAppsColumn,
        keys: List<String>,
        rowHasAppInfo: (Int) -> Boolean = { true },
    ): AllAppsFocus? {
        val index = anchor.restore(keys) ?: return null
        return AllAppsFocus(index, clampColumn(column, rowHasAppInfo(index)))
    }

    private fun clampColumn(column: AllAppsColumn, hasAppInfo: Boolean): AllAppsColumn =
        if (column == AllAppsColumn.APP_INFO && !hasAppInfo) AllAppsColumn.VISIBILITY else column
}
