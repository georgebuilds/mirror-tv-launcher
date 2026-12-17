package com.georgebuilds.tvhome.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The phone editor repeats these rules in editor-model.js. Its Node tests read the same tables, so a
 * change on one side fails the other.
 */
class EditorParityTest {
    private fun rows(name: String): List<List<String>> {
        val stream = checkNotNull(javaClass.getResourceAsStream("/editor-parity/$name"))
        val rows = stream.bufferedReader().readLines()
            .filterNot { it.startsWith("#") }
            .map { it.split('\t') }
        assertTrue(rows.isNotEmpty(), name)
        return rows
    }

    private fun list(value: String): List<String> = if (value == "-") emptyList() else value.split(',')

    private fun unescape(value: String): String =
        Regex("\\\\u([0-9a-f]{4})").replace(value) { it.groupValues[1].toInt(16).toChar().toString() }

    @Test
    fun visibilityToggleMatchesTheSharedTable() {
        for (row in rows("visibility.tsv")) {
            val (standard, hidden, shown, id) = row
            val next = HomeProfile(hidden = list(hidden).toSet(), shown = list(shown).toSet())
                .toggleVisibility(id, standard == "1")
            assertEquals(list(row[4]).toSet(), next.hidden, row.toString())
            assertEquals(list(row[5]).toSet(), next.shown, row.toString())
        }
    }

    @Test
    fun reorderMatchesTheSharedTable() {
        for (row in rows("reorder.tsv")) {
            val (order, visible, expected) = row
            val moved = list(visible)
            assertEquals(
                list(expected),
                ProfileImport(moved, null).mergeOrder(HomeProfile(order = list(order)), moved),
                row.toString(),
            )
        }
    }

    @Test
    fun labelRulesMatchTheSharedTable() {
        for (row in rows("labels.tsv")) {
            val typed = unescape(row[0])
            val status = when {
                !ProfileLabels.isPlainUnicode(typed) -> "char"
                typed.trim().isEmpty() -> "empty"
                typed.trim().length > ProfileLabels.MAX_LABEL_LENGTH -> "long"
                else -> "ok"
            }
            assertEquals(row[1], status, row.toString())
            assertEquals(unescape(row[2]).ifEmpty { null }, ProfileLabels.sanitize(typed), row.toString())
        }
    }
}
