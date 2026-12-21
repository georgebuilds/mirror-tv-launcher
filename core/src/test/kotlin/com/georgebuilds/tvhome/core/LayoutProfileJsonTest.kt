package com.georgebuilds.tvhome.core

import kotlin.test.Test
import kotlin.test.assertEquals

class LayoutProfileJsonTest {
    private val first = "com.test/com.test.First"
    private val second = "com.test/com.test.Second"
    private val thumbnail = ThumbnailSpec("assets/test.webp")
    private val panel = HookPanel("agenda", "Agenda", PanelTemplate.AGENDA, "http://192.168.0.2/agenda.json", 30)
    private val policy = NewAppsPolicy(tv = NewAppVisibility.HIDE, position = NewAppPosition.START)

    @Test
    fun minimalExportKeepsTheCanonicalDefaultsAndFormatting() {
        val expected = """
            {
              "version": 1,
              "appearance": {
                "theme": "lumen",
                "colorMode": "dark",
                "layout": "grid",
                "railPosition": "left"
              }
            }
        """.trimIndent() + "\n"
        assertEquals(expected, LayoutProfileJson.encode(FleetDocument()).decodeToString())
        assertEquals(expected, LayoutProfileJson.encode(FleetDocument(meta = ProfileMeta())).decodeToString())
        assertEquals(
            mapOf("revision" to "r2"),
            LayoutProfileJson.document(FleetDocument(meta = ProfileMeta(revision = "r2")))["meta"],
        )
        assertEquals(
            mapOf("order" to listOf(second, first), "header" to mapOf("showTitle" to false)),
            LayoutProfileJson.document(
                FleetDocument(base = HomeProfile(order = listOf(second, first), header = HomeHeader(showTitle = false))),
            )["home"],
        )
    }

    @Test
    fun completeProfileRetainsOrderingAndOptionalBlocks() {
        val third = "com.test/com.test.Third"
        val allDays = ScheduleWindow(
            "every-day",
            fromMinutes = 22 * 60,
            toMinutes = 8 * 60,
            set = SchedulePatch(theme = HomeTheme.HEARTH, screenRest = ScreenRestPatch()),
        )
        val weekend = ScheduleWindow(
            "weekend",
            days = setOf(ScheduleDay.SUN, ScheduleDay.SAT),
            fromMinutes = 12 * 60,
            toMinutes = 13 * 60,
            set = SchedulePatch(
                colorMode = HomeColorMode.LIGHT,
                screenRest = ScreenRestPatch(10, showClock = true, showPanels = false),
            ),
        )
        val doc = FleetDocument(
            schemaUrl = "https://example.test/profile.json",
            meta = ProfileMeta("Household", "r1", "https://example.test/home.json"),
            base = HomeProfile(
                sections = listOf(
                    HomeSection("watch", "Watch", listOf(second, first), showLabels = false),
                    HomeSection("play", "Play", emptyList()),
                ),
                startFocus = "section:watch",
                header = HomeHeader("Household", subtitle = "Welcome", showSubtitle = false),
                hidden = setOf(second, first),
                shown = setOf(third),
                newApps = policy,
                items = mapOf(
                    second to ItemConfig(
                        thumbnail = thumbnail.copy(fit = ThumbnailFit.CONTAIN, background = "#000000"),
                        showLabel = false,
                    ),
                    first to ItemConfig(label = "First", thumbnail = thumbnail),
                    third to ItemConfig(),
                ),
                appearance = HomeAppearance(
                    theme = HomeTheme.GLADE,
                    colorMode = HomeColorMode.LIGHT,
                    layout = HomeLayout.LIST,
                    railPosition = RailPosition.RIGHT,
                    panelPlacement = PanelPlacement.RAIL,
                    font = HomeFont.ATKINSON,
                    tiles = TileAppearance(TileCornerRadius.SOFT, TileShadow.SUBTLE, showLabels = false),
                ),
                panels = listOf(panel),
                screenRest = AmbientConfig(10, showClock = false),
                schedule = listOf(allDays, weekend),
            ),
            devices = listOf(
                DeviceOverlay("living", DeviceMatch(tvName = "living"), ProfilePatch.EMPTY),
                DeviceOverlay("bedroom", DeviceMatch(deviceCodename = "lushan"), ProfilePatch(schedule = listOf(weekend))),
            ),
        )

        val expected = """
            {"${'$'}schema":"https://example.test/profile.json","version":1,
            "meta":{"name":"Household","revision":"r1","source":"https://example.test/home.json"},
            "home":{"sections":[{"id":"watch","title":"Watch","showLabels":false,"items":["$second","$first"]},
            {"id":"play","title":"Play","items":[]}],"startFocus":"section:watch",
            "header":{"title":"Household","subtitle":"Welcome","showSubtitle":false},
            "hidden":["$first","$second"],"shown":["$third"],
            "newApps":{"tv":"hide","standard":"hide","position":"start"}},
            "items":{"$first":{"label":"First","thumbnail":"assets/test.webp"},
            "$second":{"thumbnail":{"source":"assets/test.webp","fit":"contain","background":"#000000"},"showLabel":false}},
            "appearance":{"theme":"glade","colorMode":"light","layout":"list","railPosition":"right",
            "panelPlacement":"rail","font":"atkinson","tiles":{"radius":"soft","shadow":"subtle","showLabels":false}},
            "panels":[{"id":"agenda","title":"Agenda","template":"agenda","source":"http://192.168.0.2/agenda.json","refreshSeconds":30}],
            "screenRest":{"idleMinutes":10,"showClock":false,"showPanels":true},
            "schedule":[{"id":"every-day","from":"22:00","to":"08:00","set":{"theme":"hearth"}},
            {"id":"weekend","days":["sat","sun"],"from":"12:00","to":"13:00","set":{"colorMode":"light",
            "screenRest":{"idleMinutes":10,"showClock":true,"showPanels":false}}}],
            "devices":[{"id":"living","match":{"tvName":"living"},"set":{}},
            {"id":"bedroom","match":{"deviceCodename":"lushan"},"set":{"schedule":[
            {"id":"weekend","days":["sat","sun"],"from":"12:00","to":"13:00","set":{"colorMode":"light",
            "screenRest":{"idleMinutes":10,"showClock":true,"showPanels":false}}}]}}]}
        """.trimIndent().replace("\n", "")
        assertEquals(expected, JsonText.encode(LayoutProfileJson.document(doc)))

        val minimalTiles = HomeAppearance(tiles = TileAppearance(showLabels = false))
        val appearance = LayoutProfileJson.document(
            FleetDocument(
                meta = ProfileMeta(name = "One TV"),
                base = HomeProfile(
                    header = HomeHeader(subtitle = "Welcome"),
                    items = mapOf(
                        first to ItemConfig(thumbnail = thumbnail.copy(fit = ThumbnailFit.CONTAIN)),
                        second to ItemConfig(showLabel = true),
                    ),
                    appearance = minimalTiles,
                    schedule = listOf(allDays.copy(set = SchedulePatch(theme = HomeTheme.HEARTH))),
                ),
            ),
        )
        assertEquals(mapOf("name" to "One TV"), appearance["meta"])
        assertEquals(mapOf("header" to mapOf("subtitle" to "Welcome")), appearance["home"])
        assertEquals(
            """{"$first":{"thumbnail":{"source":"assets/test.webp","fit":"contain"}},"$second":{"showLabel":true}}""",
            JsonText.encode(appearance["items"]),
        )
        assertEquals(
            """{"theme":"lumen","colorMode":"dark","layout":"grid","railPosition":"left","tiles":{"showLabels":false}}""",
            JsonText.encode(appearance["appearance"]),
        )
        assertEquals(
            """[{"id":"every-day","from":"22:00","to":"08:00","set":{"theme":"hearth"}}]""",
            JsonText.encode(appearance["schedule"]),
        )
        assertEquals(
            """{"theme":"lumen","colorMode":"dark","layout":"grid","railPosition":"left","tiles":{"radius":"soft"}}""",
            JsonText.encode(
                LayoutProfileJson.document(
                    FleetDocument(base = HomeProfile(appearance = HomeAppearance(tiles = TileAppearance(radius = TileCornerRadius.SOFT)))),
                )["appearance"],
            ),
        )
    }

    @Test
    fun patchSeparatesOmissionsExplicitNullResetsAndEmptyReplacements() {
        val reset = ProfilePatch(
            order = emptyList(),
            startFocus = FieldPatch.Clear,
            header = HomeHeaderPatch(title = FieldPatch.Clear, showTitle = true, subtitle = FieldPatch.Set("New")),
            hidden = emptySet(),
            shown = emptySet(),
            newApps = policy,
            items = mapOf(
                "pkg:com.test.z" to ItemPatch.CLEAR_ALL,
                "pkg:com.test.y" to ItemPatch(label = FieldPatch.Clear, thumbnail = FieldPatch.Set(thumbnail)),
                "pkg:com.test.x" to ItemPatch(showLabel = FieldPatch.Set(false), thumbnail = FieldPatch.Clear),
                "pkg:com.test.w" to ItemPatch(label = FieldPatch.Set("Keep"), showLabel = FieldPatch.Clear),
            ),
            theme = HomeTheme.FILAMENT,
            colorMode = HomeColorMode.LIGHT,
            layout = HomeLayout.LIST,
            railPosition = RailPosition.RIGHT,
            panelPlacement = PanelPlacement.TOP,
            font = HomeFont.THEME_DEFAULT,
            tileRadius = TileCornerRadius.THEME_DEFAULT,
            tileShadow = TileShadow.THEME_DEFAULT,
            tileLabels = true,
            panels = emptyList(),
            screenRest = ScreenRestPatch(idleMinutes = 0),
            schedule = emptyList(),
        )
        val expected = """
            {"home":{"order":[],"startFocus":null,"header":{"title":null,"showTitle":true,"subtitle":"New"},
            "hidden":[],"shown":[],"newApps":{"tv":"hide","standard":"hide","position":"start"}},
            "items":{"pkg:com.test.w":{"label":"Keep","showLabel":null},"pkg:com.test.x":{"thumbnail":null,"showLabel":false},
            "pkg:com.test.y":{"label":null,"thumbnail":"assets/test.webp"},"pkg:com.test.z":null},
            "appearance":{"theme":"filament","colorMode":"light","layout":"list","railPosition":"right","panelPlacement":"top",
            "font":null,"tiles":{"radius":null,"shadow":null,"showLabels":true}},
            "panels":[],"screenRest":{"idleMinutes":0},"schedule":[]}
        """.trimIndent().replace("\n", "")
        assertEquals(expected, JsonText.encode(LayoutProfileJson.patchDocument(reset)))
        assertEquals(
            """{"home":{"sections":[],"startFocus":"$first","header":{"title":"New","subtitle":null,"showSubtitle":false}},"appearance":{"font":"inter","tiles":{"radius":"soft","shadow":"subtle"}}}""",
            JsonText.encode(
                LayoutProfileJson.patchDocument(
                    ProfilePatch(
                        sections = emptyList(),
                        startFocus = FieldPatch.Set(first),
                        header = HomeHeaderPatch(title = FieldPatch.Set("New"), subtitle = FieldPatch.Clear, showSubtitle = false),
                        font = HomeFont.INTER,
                        tileRadius = TileCornerRadius.SOFT,
                        tileShadow = TileShadow.SUBTLE,
                    ),
                ),
            ),
        )
        assertEquals(
            mapOf("home" to mapOf("header" to mapOf("showSubtitle" to false)), "screenRest" to mapOf("showClock" to false)),
            LayoutProfileJson.patchDocument(
                ProfilePatch(header = HomeHeaderPatch(showSubtitle = false), screenRest = ScreenRestPatch(showClock = false)),
            ),
        )
        assertEquals(
            emptyMap(),
            LayoutProfileJson.patchDocument(ProfilePatch(header = HomeHeaderPatch(), items = emptyMap(), screenRest = ScreenRestPatch())),
        )
    }
}
