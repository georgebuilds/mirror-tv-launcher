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
    fun lookOptionsMatchTheSharedTable() {
        val options = HomeTheme.entries.map { listOf("theme", it.value, it.label) } +
            HomeColorMode.entries.map { listOf("colorMode", it.value, it.label) } +
            HomeLayout.entries.map { listOf("layout", it.value, it.label) } +
            RailPosition.entries.map { listOf("railPosition", it.value, it.label) } +
            PanelPlacement.entries.map { listOf("panelPlacement", it.value, it.label) }
        assertEquals(rows("look.tsv"), options)
        // The browser fills a left-out field with these, as the TV does.
        val defaults = HomeAppearance()
        assertEquals(
            listOf("lumen", "dark", "grid", "left", "top"),
            listOf(
                defaults.theme.value,
                defaults.colorMode.value,
                defaults.layout.value,
                defaults.railPosition.value,
                defaults.panelPlacement.value,
            ),
        )
    }

    @Test
    fun screenRestLabelsMatchTheSharedTable() {
        val table = rows("rest.tsv")
        for (row in table) {
            val config = AmbientConfig(row[0].toInt(), showClock = row[1] == "1", showPanels = row[2] == "1")
            assertEquals(row[3], config.timerLabel, row.toString())
            assertEquals(row[4], config.displayLabel, row.toString())
        }
        assertEquals(AmbientConfig.ALLOWED_IDLE_MINUTES, table.map { it[0].toInt() })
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

    @Test
    fun packageTargetRulesMatchTheSharedTable() {
        for (row in rows("pkg-targets.tsv")) {
            val id = unescape(row[0])
            assertEquals(row[1] == "1", TargetId.isPackageTarget(id), row.toString())
        }
        assertTrue(TargetId.isPackageTarget("pkg:" + "a".repeat(251)))
        assertEquals(false, TargetId.isPackageTarget("pkg:" + "a".repeat(252)))
    }

    @Test
    fun newAppsPolicyMatchesTheSharedTable() {
        for (row in rows("new-apps.tsv")) {
            val policy = NewAppsPolicy(
                tv = NewAppVisibility.entries.first { it.value == row[0] },
                standard = NewAppVisibility.entries.first { it.value == row[1] },
                position = NewAppPosition.entries.first { it.value == row[2] },
            )
            val profile = HomeProfile(newApps = policy)
            assertEquals(row[3] == "1", policy.isDefault, row.toString())
            assertEquals(row[4] == "1", profile.defaultHidden(AppKind.LEANBACK), row.toString())
            assertEquals(row[5] == "1", profile.defaultHidden(AppKind.STANDARD), row.toString())
        }
    }
}
