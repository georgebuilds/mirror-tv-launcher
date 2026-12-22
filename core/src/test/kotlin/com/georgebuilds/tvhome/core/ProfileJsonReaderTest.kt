package com.georgebuilds.tvhome.core

import com.georgebuilds.tvhome.core.ProfileJsonInput.Token
import com.georgebuilds.tvhome.core.ProfileTokenFixtures.Cursor
import com.georgebuilds.tvhome.core.ProfileTokenFixtures.Lexeme
import com.georgebuilds.tvhome.core.ProfileTokenFixtures.bool
import com.georgebuilds.tvhome.core.ProfileTokenFixtures.member
import com.georgebuilds.tvhome.core.ProfileTokenFixtures.number
import com.georgebuilds.tvhome.core.ProfileTokenFixtures.tok
import com.georgebuilds.tvhome.core.ProfileTokenFixtures.word
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ProfileJsonReaderTest {
    @Test fun omittedAndEmptyGroupsAssembleTheSameDefaults() {
        assertEquals(ProfileImport(), read(version()))
        assertEquals(
            ProfileImport(),
            read(
                version(),
                field("meta", obj()),
                field("home", obj(field("header", obj()))),
                field("appearance", obj(field("tiles", obj()))),
                field("items", obj()),
                field("screenRest", obj()),
                field("schedule", array()),
                field("panels", array()),
                field("devices", array()),
            ),
        )
        assertEquals(
            ProfileImport(order = listOf(SHOWN, APP)),
            read(version(), field("home", obj(field("order", targets(SHOWN, APP))))),
        )
    }

    @Test fun assemblesEveryGroupWithAnOverlayBeforeTheBaseAndVersion() {
        val panel = obj(
            text("id", "agenda"), text("title", "Today"), text("template", "agenda"),
            text("source", PANEL_SOURCE), field("refreshSeconds", number("60")),
        )
        val window = obj(
            text("id", "night"), text("from", "22:00"), text("to", "23:00"),
            field("set", obj(text("theme", "glade"))),
        )
        val imported = read(
            overlays(device(obj(
                field("home", obj(field("startFocus", NIL), field("header", obj(field("title", NIL))))),
                field("items", obj(field(APP, NIL))),
                field("panels", array()),
                field("schedule", array()),
            ))),
            field("screenRest", obj(field("idleMinutes", number("5")), field("showClock", bool(false)))),
            field("items", obj(
                field(APP, obj(text("label", " Player "), text("thumbnail", "images/player.png"))),
                field(SHOWN, obj(field("showLabel", bool(false)))),
            )),
            field("panels", array(panel)),
            field("home", obj(
                field("sections", array(obj(text("id", "apps"), text("title", "Apps"), field("items", targets(APP))))),
                text("startFocus", "section:apps"),
                field("header", obj(text("title", " Den "))),
                field("hidden", targets(HIDDEN, "input:hdmi2")),
                field("shown", targets(SHOWN, "pkg:com.extra")),
                field("newApps", obj(text("tv", "hide"), text("standard", "show"), text("position", "start"))),
            )),
            field("appearance", obj(
                text("theme", "hearth"), text("colorMode", "light"), text("layout", "list"),
                text("railPosition", "right"), text("panelPlacement", "rail"), text("font", "inter"),
                field("tiles", obj(text("radius", "soft"), text("shadow", "deep"), field("showLabels", bool(false)))),
            )),
            field("schedule", array(window)),
            field("meta", obj(text("name", "Home"), text("revision", "63"))),
            text("\$schema", "https://example.com/profile.json"),
            version(),
        )

        assertEquals(
            ProfileImport(
                sections = listOf(HomeSection("apps", "Apps", listOf(APP))),
                startFocus = "section:apps",
                header = HomeHeader(title = "Den"),
                appearance = HomeAppearance(
                    theme = HomeTheme.HEARTH,
                    colorMode = HomeColorMode.LIGHT,
                    layout = HomeLayout.LIST,
                    railPosition = RailPosition.RIGHT,
                    panelPlacement = PanelPlacement.RAIL,
                    font = HomeFont.INTER,
                    tiles = TileAppearance(TileCornerRadius.SOFT, TileShadow.DEEP, false),
                ),
                panels = listOf(HookPanel("agenda", "Today", PanelTemplate.AGENDA, PANEL_SOURCE, 60)),
                hidden = listOf(HIDDEN, "input:hdmi2"),
                shown = listOf(SHOWN, "pkg:com.extra"),
                items = linkedMapOf(
                    APP to ItemConfig(label = "Player", thumbnail = ThumbnailSpec("images/player.png")),
                    SHOWN to ItemConfig(showLabel = false),
                ),
                screenRest = AmbientConfig(idleMinutes = 5, showClock = false),
                schedule = listOf(ScheduleWindow("night", ScheduleDay.ALL, 1320, 1380, SchedulePatch(theme = HomeTheme.GLADE))),
                newApps = NewAppsPolicy(NewAppVisibility.HIDE, NewAppVisibility.SHOW, NewAppPosition.START),
                schemaUrl = "https://example.com/profile.json",
                meta = ProfileMeta(name = "Home", revision = "63"),
                devices = listOf(DeviceOverlay("den", DeviceMatch(tvName = "den"), ProfilePatch(
                    startFocus = FieldPatch.Clear,
                    header = HomeHeaderPatch(title = FieldPatch.Clear),
                    items = mapOf(APP to ItemPatch.CLEAR_ALL),
                    panels = emptyList(),
                    schedule = emptyList(),
                ))),
            ),
            imported,
        )
        assertEquals(listOf(APP, SHOWN), imported.items.keys.toList())
        val resolved = FleetProfile.resolve(imported.toFleetDocument(), DeviceIdentity("den", "other"))
        assertEquals(null, resolved.startFocus)
        assertEquals(HomeHeader.DEFAULT, resolved.header)
        assertEquals(mapOf(SHOWN to ItemConfig(showLabel = false)), resolved.items)
        assertEquals(emptyList(), resolved.panels)
        assertEquals(emptyList(), resolved.schedule)
    }

    @Test fun envelopeErrorsStillPrecedeResolvedOverlayChecks() {
        val base = field("home", obj(field("shown", targets(APP))))
        val conflict = overlays(device(obj(field("home", obj(field("hidden", targets(APP)))))))
        reject("Expected an appearance object.", field("appearance", NIL), version("2"))
        reject("Expected profile version 1.", version("2"), field("appearance", NIL))
        reject("Expected an items object.", conflict, base, field("items", NIL), version())
        reject("Incomplete profile.", conflict, base)
        val trailing = obj(version(), conflict, base) + tok(Token.BEGIN_OBJECT)
        assertEquals(
            "Incomplete profile.",
            assertFailsWith<IllegalArgumentException> { ProfileJsonReader.read(Cursor(trailing)) }.message,
        )
        reject("Duplicate profile field: home.", version(), conflict, base, listOf(member("home")))
    }

    @Test fun checksEveryResolvedOverlayInDeclarationAndValidationOrder() {
        val base = field("home", obj(field("shown", targets(APP))))
        val exact = device(obj(field("home", obj(
            text("startFocus", "section:absent"),
            field("hidden", targets("pkg:com.example", APP)),
        ))), id = "exact")
        val samePackage = device(obj(field("home", obj(
            text("startFocus", "section:absent"),
            field("hidden", targets("pkg:com.example")),
        ))), id = "package-conflict")
        val missingSection = device(obj(field("home", obj(text("startFocus", "section:absent")))), id = "section")
        reject("Device overlay exact puts a target in both hidden and shown.", version(), base, overlays(exact, samePackage))
        reject("Device overlay package-conflict has a package conflict between hidden and shown.",
            version(), base, overlays(device(obj()), samePackage, exact))
        reject("Device overlay section startFocus references an unknown section.", version(), base, overlays(missingSection, exact))
        val valid = read(version(), overlays(device(obj(field("home", obj(text("startFocus", APP)))))))
        assertEquals(FieldPatch.Set(APP), valid.devices.single().set.startFocus)
    }

    @Test fun checksThumbnailCapOnTheResolvedProfile() {
        val thumbnails = List(ThumbnailRules.MAX_THUMBNAILS) { i ->
            field("pkg:com.app$i", obj(text("thumbnail", "images/app.png")))
        }
        val items = field("items", obj(*thumbnails.toTypedArray()))
        val addition = field(APP, obj(text("thumbnail", "images/new.png")))
        reject(
            "Device overlay den exceeds ${ThumbnailRules.MAX_THUMBNAILS} custom thumbnails.",
            version(), items, overlays(device(obj(field("items", obj(addition))))),
        )
        val imported = read(version(), items, overlays(device(obj(
            field("items", obj(addition, field("pkg:com.app0", NIL))),
        ))))
        val resolved = FleetProfile.resolve(imported.toFleetDocument(), DeviceIdentity("den", "other"))
        assertEquals(ThumbnailRules.MAX_THUMBNAILS, resolved.thumbnails.size)
        assertEquals(ThumbnailSpec("images/new.png"), resolved.thumbnails[APP])
    }

    private fun overlays(vararg entries: List<Lexeme>) = field("devices", array(*entries))

    private fun device(set: List<Lexeme>, id: String = "den") =
        obj(text("id", id), field("match", obj(text("tvName", "den"))), field("set", set))

    private fun version(value: String = "1") = field("version", number(value))
    private fun text(name: String, value: String) = field(name, word(value))
    private fun field(name: String, value: Lexeme) = field(name, listOf(value))
    private fun field(name: String, value: List<Lexeme>) = listOf(member(name)) + value
    private fun obj(vararg fields: List<Lexeme>) =
        listOf(tok(Token.BEGIN_OBJECT)) + fields.flatMap { it } + tok(Token.END_OBJECT)

    private fun array(vararg entries: List<Lexeme>) =
        listOf(tok(Token.BEGIN_ARRAY)) + entries.flatMap { it } + tok(Token.END_ARRAY)

    private fun targets(vararg ids: String) = array(*ids.map { listOf(word(it)) }.toTypedArray())
    private fun read(vararg members: List<Lexeme>) = ProfileJsonReader.read(Cursor(obj(*members) + tok(Token.END_DOCUMENT)))
    private fun reject(message: String, vararg members: List<Lexeme>) =
        assertEquals(message, assertFailsWith<IllegalArgumentException> { read(*members) }.message)

    private companion object {
        const val APP = "com.example/com.example.Main"
        const val HIDDEN = "pkg:com.hidden"
        const val SHOWN = "com.shown/com.shown.Main"
        const val PANEL_SOURCE = "http://10.0.2.2/agenda"
        val NIL = tok(Token.NULL)
    }
}
