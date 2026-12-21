package com.georgebuilds.tvhome.core

import com.georgebuilds.tvhome.core.ProfileAppearanceJson.ParsedAppearance
import com.georgebuilds.tvhome.core.ProfileJsonInput.Token
import com.georgebuilds.tvhome.core.ProfileTokenFixtures.Cursor
import com.georgebuilds.tvhome.core.ProfileTokenFixtures.Lexeme
import com.georgebuilds.tvhome.core.ProfileTokenFixtures.bool
import com.georgebuilds.tvhome.core.ProfileTokenFixtures.member
import com.georgebuilds.tvhome.core.ProfileTokenFixtures.tok
import com.georgebuilds.tvhome.core.ProfileTokenFixtures.word
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ProfileAppearanceJsonTest {
    @Test fun readsAppearanceFieldsWithoutFillingDefaults() {
        val cursor = Cursor(obj(
            field("tiles", obj(
                string("shadow", "deep"),
                string("radius", "soft"),
                field("showLabels", bool(false)),
            )),
            string("font", "plex-mono"),
            string("railPosition", "right"),
            string("theme", "hearth"),
            string("panelPlacement", "rail"),
            string("colorMode", "light"),
            string("layout", "list"),
        ) + tok(Token.NAME))
        assertEquals(
            ParsedAppearance(
                theme = HomeTheme.HEARTH,
                colorMode = HomeColorMode.LIGHT,
                layout = HomeLayout.LIST,
                railPosition = RailPosition.RIGHT,
                panelPlacement = PanelPlacement.RAIL,
                font = HomeFont.PLEX_MONO,
                tileRadius = TileCornerRadius.SOFT,
                tileShadow = TileShadow.DEEP,
                tileLabels = false,
            ),
            ProfileAppearanceJson.readAppearance(cursor),
        )
        assertEquals(Token.NAME, cursor.peek())
        assertEquals(ParsedAppearance(), ProfileAppearanceJson.readAppearance(Cursor(obj())))
    }

    @Test fun distinguishesOverlayResetsFromOmissionAndExplicitStyles() {
        val fields = obj(
            field("font", tok(Token.NULL)),
            field("tiles", obj(field("radius", tok(Token.NULL)), field("shadow", tok(Token.NULL)))),
        )
        assertEquals(
            ParsedAppearance(
                font = HomeFont.THEME_DEFAULT,
                tileRadius = TileCornerRadius.THEME_DEFAULT,
                tileShadow = TileShadow.THEME_DEFAULT,
            ),
            ProfileAppearanceJson.readAppearance(Cursor(fields), allowReset = true),
        )
        assertEquals(
            ParsedAppearance(font = HomeFont.LITERATA),
            ProfileAppearanceJson.readAppearance(Cursor(obj(string("font", "literata"))), allowReset = true),
        )
        assertEquals(
            ParsedAppearance(),
            ProfileAppearanceJson.readAppearance(Cursor(obj(field("tiles", obj()))), allowReset = true),
        )
        assertAppearanceRejected("Expected a style name.", fields)
        assertAppearanceRejected("Expected a style name.", obj(field("tiles", obj(field("radius", tok(Token.NULL))))))
        assertAppearanceRejected("Expected a style name.", obj(field("tiles", obj(field("shadow", tok(Token.NULL))))))
    }

    @Test fun rejectsWrongAppearanceTypesAndUnknownNames() {
        data class StringField(val name: String, val typeError: String, val valueError: String)
        val fields = listOf(
            StringField("theme", "Expected a theme name.", "Unknown theme."),
            StringField("colorMode", "Expected a color mode name.", "Unknown color mode."),
            StringField("layout", "Expected a layout name.", "Unknown layout."),
            StringField("railPosition", "Expected a rail position name.", "Unknown rail position."),
            StringField("panelPlacement", "Expected a panel placement name.", "Unknown panel placement."),
            StringField("font", "Expected a style name.", "Unknown font."),
        )
        for ((name, typeError, valueError) in fields) {
            assertAppearanceRejected(typeError, obj(field(name, tok(Token.NULL))))
            assertAppearanceRejected(valueError, obj(string(name, "theme-default")), allowReset = true)
        }
        assertAppearanceRejected("Expected an appearance object.", listOf(tok(Token.NULL)))
        assertAppearanceRejected("Expected a tiles object.", obj(field("tiles", tok(Token.NULL))))
        assertAppearanceRejected(
            "Expected boolean for tiles.showLabels.",
            obj(field("tiles", obj(string("showLabels", "false")))),
        )
        assertAppearanceRejected(
            "Unknown tile radius.",
            obj(field("tiles", obj(string("radius", "theme-default")))),
            allowReset = true,
        )
        assertAppearanceRejected(
            "Unknown tile shadow.",
            obj(field("tiles", obj(string("shadow", "theme-default")))),
            allowReset = true,
        )
    }

    @Test fun reportsAppearanceAndTileMembersInSourceOrder() {
        assertAppearanceRejected(
            "Duplicate appearance field: theme.",
            obj(string("theme", "lumen"), missingValue("theme")),
        )
        assertAppearanceRejected(
            "Duplicate tiles field: radius.",
            obj(field("tiles", obj(string("radius", "soft"), missingValue("radius")))),
        )
        assertAppearanceRejected(
            "Unexpected tiles field: shape.",
            obj(field("tiles", obj(missingValue("shape"))), missingValue("other")),
        )
        assertAppearanceRejected("Unexpected appearance field: other.", obj(missingValue("other")))
    }

    @Test fun readsSchedulesInSourceOrderWithWeekdaysAndSharedScreenRest() {
        val cursor = Cursor(array(
            window(
                id = "night",
                from = "23:00",
                to = "06:00",
                days = array(listOf(word("sun")), listOf(word("mon"))),
                set = obj(
                    string("colorMode", "light"),
                    field("screenRest", obj(field("showPanels", bool(false)))),
                    string("theme", "glade"),
                ),
            ),
            window(id = "day", from = "06:00", to = "12:00"),
        ) + tok(Token.NAME))
        val windows = ProfileAppearanceJson.readSchedule(cursor)
        assertEquals(
            listOf(
                ScheduleWindow(
                    "night", setOf(ScheduleDay.SUN, ScheduleDay.MON), 1380, 360,
                    SchedulePatch(HomeTheme.GLADE, HomeColorMode.LIGHT, ScreenRestPatch(showPanels = false)),
                ),
                ScheduleWindow("day", ScheduleDay.ALL, 360, 720, SchedulePatch(theme = HomeTheme.HEARTH)),
            ),
            windows,
        )
        assertEquals(listOf(ScheduleDay.SUN, ScheduleDay.MON), windows.first().days.toList())
        assertEquals(Token.NAME, cursor.peek())
        assertEquals(emptyList(), ProfileAppearanceJson.readSchedule(Cursor(array())))
    }

    @Test fun requiresScheduleContainersAndLimitsTheNumberOfWindows() {
        assertScheduleRejected("Expected a schedule array.", listOf(tok(Token.NULL)))
        assertScheduleRejected("Expected a schedule window object.", array(listOf(bool(false))))
        val six = (0 until AppearanceSchedule.MAX_WINDOWS).map {
            window(id = "window-$it", from = "0$it:00", to = "0$it:30")
        }
        val windows = ProfileAppearanceJson.readSchedule(Cursor(array(*six.toTypedArray())))
        assertEquals(AppearanceSchedule.MAX_WINDOWS, windows.size)
        assertScheduleRejected(
            "Use at most 6 schedule windows.",
            array(*six.toTypedArray(), listOf(tok(Token.NULL))),
        )
    }

    @Test fun rejectsMalformedScheduleWindowMembers() {
        assertScheduleRejected("Expected a schedule window ID.", array(obj(field("id", tok(Token.NULL)))))
        assertScheduleRejected("Invalid or duplicate schedule window ID.", array(window(id = "A")))
        assertScheduleRejected("Invalid or duplicate schedule window ID.", array(window(), window()))
        assertScheduleRejected("Duplicate schedule field: id.", array(obj(string("id", "night"), missingValue("id"))))
        assertScheduleRejected("Unexpected schedule field: note.", array(obj(missingValue("note"))))
        assertScheduleRejected("Expected a days array.", array(window(days = listOf(word("sun")))))
        assertScheduleRejected("Expected a weekday name.", array(window(days = array(listOf(tok(Token.NULL))))))
        assertScheduleRejected("Unknown weekday name.", array(window(days = array(listOf(word("SUN"))))))
        val repeatedDay = array(listOf(word("sun")), listOf(word("sun")))
        assertScheduleRejected("Duplicate weekday in schedule window.", array(window(days = repeatedDay)))
        assertScheduleRejected("Schedule days must not be empty.", array(window(days = array())))
        assertScheduleRejected("Expected a HH:MM from time.", array(obj(field("from", tok(Token.NULL)))))
        assertScheduleRejected("Expected a HH:MM to time.", array(obj(field("to", bool(false)))))
        assertScheduleRejected("Invalid schedule from time.", array(window(from = "6:00")))
        assertScheduleRejected("Invalid schedule to time.", array(window(to = "24:00")))
    }

    @Test fun validatesScheduleSetsAndRejectsBeforeConsumingLaterMembers() {
        assertScheduleRejected("Expected a schedule set object.", array(window(set = listOf(tok(Token.NULL)))))
        assertScheduleRejected("Schedule set must override at least one field.", array(window(set = obj())))
        assertScheduleRejected("Expected a theme name.", array(window(set = obj(field("theme", tok(Token.NULL))))))
        assertScheduleRejected("Expected a color mode name.", array(window(set = obj(field("colorMode", tok(Token.NULL))))))
        assertScheduleRejected(
            "Schedule screenRest must not be empty.",
            array(window(set = obj(field("screenRest", obj())))),
        )
        assertScheduleRejected(
            "Duplicate schedule set field: theme.",
            array(window(set = obj(string("theme", "hearth"), missingValue("theme")))),
        )
        assertScheduleRejected(
            "Unexpected schedule set field: railPosition.",
            array(window(set = obj(missingValue("railPosition")))),
        )
    }

    @Test fun requiresEachWindowMemberAndRejectsEqualOrOverlappingTimes() {
        val required = listOf(
            string("id", "night"),
            string("from", "18:00"),
            string("to", "19:00"),
            field("set", obj(string("theme", "hearth"))),
        )
        for (missing in required.indices) {
            val incomplete = required.filterIndexed { index, _ -> index != missing }
            assertScheduleRejected("Incomplete schedule window.", array(obj(*incomplete.toTypedArray())))
        }
        assertScheduleRejected(
            "Schedule window start and end times cannot be identical.",
            array(window(from = "10:00", to = "10:00")),
        )
        assertScheduleRejected(
            "Schedule windows cannot overlap.",
            array(window(from = "23:00", to = "05:00"), window(id = "morning", from = "04:00", to = "06:00")),
        )
    }

    private fun assertAppearanceRejected(message: String, tokens: List<Lexeme>, allowReset: Boolean = false) {
        assertEquals(message, assertFailsWith<IllegalArgumentException> {
            ProfileAppearanceJson.readAppearance(Cursor(tokens), allowReset)
        }.message)
    }

    private fun assertScheduleRejected(message: String, tokens: List<Lexeme>) {
        assertEquals(message, assertFailsWith<IllegalArgumentException> {
            ProfileAppearanceJson.readSchedule(Cursor(tokens))
        }.message)
    }

    private fun window(
        id: String = "night",
        from: String = "21:00",
        to: String = "05:00",
        days: List<Lexeme>? = null,
        set: List<Lexeme> = obj(string("theme", "hearth")),
    ): List<Lexeme> = obj(
        string("id", id),
        days?.let { field("days", it) }.orEmpty(),
        string("from", from),
        string("to", to),
        field("set", set),
    )

    private fun obj(vararg fields: List<Lexeme>) =
        listOf(tok(Token.BEGIN_OBJECT)) + fields.flatMap { it } + tok(Token.END_OBJECT)

    private fun array(vararg values: List<Lexeme>) =
        listOf(tok(Token.BEGIN_ARRAY)) + values.flatMap { it } + tok(Token.END_ARRAY)

    private fun field(name: String, value: List<Lexeme>) = listOf(member(name)) + value
    private fun field(name: String, value: Lexeme) = listOf(member(name), value)
    private fun string(name: String, value: String) = field(name, word(value))
    private fun missingValue(name: String) = listOf(member(name))
}
