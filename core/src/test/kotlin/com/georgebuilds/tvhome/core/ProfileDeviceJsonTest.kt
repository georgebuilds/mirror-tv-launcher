package com.georgebuilds.tvhome.core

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
import kotlin.test.assertFalse

class ProfileDeviceJsonTest {
    @Test fun decodedOverlaysUseFirstMatchAndRequireBothIdentityFieldsWhenPresent() {
        val overlays = read(
            overlay("by-codename", obj(text("deviceCodename", "Emulator-1")), theme("hearth")),
            overlay("specific", obj(text("tvName", "den"), text("deviceCodename", "Emulator-1")), theme("glade")),
            overlay("by-name", obj(text("tvName", "den")), theme("filament")),
        )
        assertEquals(listOf("by-codename", "specific", "by-name"), overlays.map { it.id })
        val document = FleetDocument(devices = overlays)
        val den = DeviceIdentity("den", "Emulator-1")
        val nameAndCodename = overlays[1].match
        assertFalse(nameAndCodename.matches(den.copy(tvName = null)))
        assertFalse(nameAndCodename.matches(den.copy(tvName = "office")))
        assertEquals(HomeTheme.HEARTH, FleetProfile.resolve(document, den).appearance.theme)
        assertEquals(HomeTheme.GLADE, FleetProfile.resolve(document.copy(devices = overlays.drop(1)), den).appearance.theme)
        assertEquals(HomeTheme.FILAMENT, FleetProfile.resolve(document, den.copy(deviceCodename = "Other")).appearance.theme)
        assertEquals(HomeTheme.HEARTH, FleetProfile.resolve(document, den.copy(tvName = null)).appearance.theme)
        assertEquals(document.base, FleetProfile.resolve(document, DeviceIdentity("office", "Other")))
        val withLocalOverride =
            FleetProfile.apply(FleetProfile.resolve(document, den), ProfilePatch(colorMode = HomeColorMode.LIGHT))
        assertEquals(HomeTheme.HEARTH, withLocalOverride.appearance.theme)
        assertEquals(HomeColorMode.LIGHT, withLocalOverride.appearance.colorMode)
    }

    @Test fun preservesGroupedPatchValuesAndLeavesTheNextMember() {
        val tokens = array(obj(
            field("set", obj(
                field("schedule", array()),
                field("home", obj(
                    field("startFocus", NIL),
                    field("header", obj(field("title", NIL), field("showTitle", bool(false)))),
                    field("order", array(listOf(word(APP)))),
                    field("hidden", array(listOf(word(APP)))),
                    field("shown", array()),
                    field("newApps", obj()),
                )),
                field("panels", array()),
                field("items", obj(field(APP, NIL))),
                field("appearance", obj(
                    text("theme", "glade"), text("colorMode", "light"), text("layout", "list"),
                    text("railPosition", "right"), text("panelPlacement", "rail"), field("font", NIL),
                    field("tiles", obj(field("radius", NIL), field("shadow", NIL), field("showLabels", bool(false)))),
                )),
                field("screenRest", obj(field("showClock", bool(false)))),
            )),
            field("match", obj(text("deviceCodename", "Emulator-1"), text("tvName", "den"))),
            text("id", "den"),
        )) + member("meta")
        val cursor = Cursor(tokens)
        assertEquals(
            listOf(DeviceOverlay(
                "den",
                DeviceMatch("den", "Emulator-1"),
                ProfilePatch(
                    order = listOf(APP),
                    startFocus = FieldPatch.Clear,
                    header = HomeHeaderPatch(title = FieldPatch.Clear, showTitle = false),
                    hidden = setOf(APP),
                    shown = emptySet(),
                    newApps = NewAppsPolicy(),
                    items = mapOf(APP to ItemPatch.CLEAR_ALL),
                    theme = HomeTheme.GLADE,
                    colorMode = HomeColorMode.LIGHT,
                    layout = HomeLayout.LIST,
                    railPosition = RailPosition.RIGHT,
                    panelPlacement = PanelPlacement.RAIL,
                    font = HomeFont.THEME_DEFAULT,
                    tileRadius = TileCornerRadius.THEME_DEFAULT,
                    tileShadow = TileShadow.THEME_DEFAULT,
                    tileLabels = false,
                    panels = emptyList(),
                    screenRest = ScreenRestPatch(showClock = false),
                    schedule = emptyList(),
                ),
            )),
            ProfileDeviceJson.readDevices(cursor),
        )
        assertEquals("meta", cursor.nextName())
    }

    @Test fun distinguishesAbsentAndEmptyGroupsFromExplicitListReplacements() {
        assertEquals(emptyList(), read())
        assertEquals(ProfilePatch(), read(overlay()).single().set)
        assertEquals(
            ProfilePatch(items = emptyMap(), panels = emptyList(), schedule = emptyList()),
            read(overlay(set = obj(
                field("home", obj(field("header", obj()))),
                field("items", obj()),
                field("appearance", obj()),
                field("panels", array()),
                field("screenRest", obj()),
                field("schedule", array()),
            ))).single().set,
        )
        val section = obj(
            text("id", "favorites"),
            text("title", "Favorites"),
            field("items", array(listOf(word(APP)))),
        )
        val sectionPatch = obj(field("home", obj(field("sections", array(section)))))
        assertEquals(
            ProfilePatch(sections = listOf(HomeSection("favorites", "Favorites", listOf(APP)))),
            read(overlay(set = sectionPatch)).single().set,
        )
    }

    @Test fun rejectsInvalidOverlayShapesAndPrioritizesCountAndIdentityAtTheirOriginalPositions() {
        reject("Expected a devices array.", listOf(NIL))
        reject("Expected a device overlay object.", array(listOf(NIL)))
        reject("Incomplete device overlay.", array(obj()))
        reject("Incomplete device overlay.", array(obj(text("id", "den"))))
        reject("Incomplete device overlay.", array(obj(text("id", "den"), field("match", namedMatch()))))
        reject("Expected a device overlay ID.", array(obj(field("id", NIL))))
        reject("Invalid or duplicate device overlay ID.", array(obj(text("id", "Den"), field("match", NIL))))
        reject("Invalid or duplicate device overlay ID.", array(overlay(), obj(text("id", "den"), field("match", NIL))))
        reject("Duplicate device overlay field: id.", array(obj(text("id", "den"), missingValue("id"))))
        reject("Unexpected device overlay field: other.", array(obj(missingValue("other"))))
        reject("Credential fields are not allowed in profile files.", array(obj(missingValue("Authorization"))))
        val maximum = List(FleetProfile.MAX_OVERLAYS) { overlay("tv-$it") }
        assertEquals(FleetProfile.MAX_OVERLAYS, read(*maximum.toTypedArray()).size)
        reject("Use at most ${FleetProfile.MAX_OVERLAYS} device overlays.", array(*maximum.toTypedArray(), listOf(NIL)))
    }

    @Test fun validatesNestedMatchAndSetBeforeReadingLaterSiblings() {
        val matches = listOf(
            "Expected a device match object." to listOf(NIL),
            "Device match requires tvName or deviceCodename." to obj(),
            "Expected a device tvName string." to obj(field("tvName", bool(true))),
            "Invalid device tvName." to obj(text("tvName", "Den")),
            "Expected a device codename string." to obj(field("deviceCodename", bool(false))),
            "Invalid device codename." to obj(text("deviceCodename", " untrimmed")),
            "Unexpected device match field: other." to obj(missingValue("other")),
            "Duplicate device match field: tvName." to obj(text("tvName", "den"), missingValue("tvName")),
            "Credential fields are not allowed in profile files." to obj(missingValue("Token")),
        )
        for ((message, match) in matches) reject(message, array(obj(field("match", match), field("id", NIL))))
        val patches = listOf(
            "Expected a device set object." to listOf(NIL),
            "Unexpected device set field: version." to obj(missingValue("version")),
            "Duplicate device set field: items." to obj(field("items", obj()), missingValue("items")),
            "Credential fields are not allowed in profile files." to obj(missingValue("Bearer")),
            "Expected a home object." to obj(field("home", NIL), missingValue("version")),
        )
        for ((message, set) in patches) reject(message, array(obj(field("set", set), field("match", NIL))))
    }

    private fun namedMatch() = obj(text("tvName", "den"))

    private fun overlay(id: String = "den", match: List<Lexeme> = namedMatch(), set: List<Lexeme> = obj()) =
        obj(text("id", id), field("match", match), field("set", set))

    private fun theme(value: String) = obj(field("appearance", obj(text("theme", value))))
    private fun read(vararg overlays: List<Lexeme>) = ProfileDeviceJson.readDevices(Cursor(array(*overlays)))

    private fun reject(message: String, tokens: List<Lexeme>) {
        assertEquals(message, assertFailsWith<IllegalArgumentException> {
            ProfileDeviceJson.readDevices(Cursor(tokens))
        }.message)
    }

    private fun missingValue(name: String) = listOf(member(name))
    private fun text(name: String, value: String) = field(name, word(value))
    private fun field(name: String, value: Lexeme) = field(name, listOf(value))
    private fun field(name: String, value: List<Lexeme>) = listOf(member(name)) + value
    private fun obj(vararg fields: List<Lexeme>) =
        listOf(tok(Token.BEGIN_OBJECT)) + fields.flatMap { it } + tok(Token.END_OBJECT)

    private fun array(vararg entries: List<Lexeme>) =
        listOf(tok(Token.BEGIN_ARRAY)) + entries.flatMap { it } + tok(Token.END_ARRAY)

    private companion object {
        const val APP = "com.example/com.example.Main"
        val NIL = tok(Token.NULL)
    }
}
