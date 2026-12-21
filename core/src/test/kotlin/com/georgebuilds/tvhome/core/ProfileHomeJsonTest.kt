package com.georgebuilds.tvhome.core

import com.georgebuilds.tvhome.core.ProfileHomeJson.ParsedHome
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

class ProfileHomeJsonTest {
    @Test fun readsHomeInSourceOrderAndLeavesTheNextMember() {
        val cursor = Cursor(obj(
            field("sections", array(
                obj(text("id", "live"), text("title", " Live "), field("items", targets(INPUT, APP)),
                    field("showLabels", bool(false))),
                section("apps", PACKAGE),
            )),
            text("startFocus", "section:live"),
            field("shown", targets(SHOWN, "pkg:com.extra")),
            field("hidden", targets("input:hdmi2", "pkg:com.hidden")),
            field("header", obj(
                text("subtitle", " Theater "),
                field("showSubtitle", bool(false)),
                text("title", " Living Room "),
                field("showTitle", bool(true)),
            )),
            field("newApps", obj(text("tv", "hide"), text("standard", "show"), text("position", "start"))),
        ) + member("items"))
        val home = ProfileHomeJson.readHome(cursor, allowNull = false)
        assertEquals(
            ParsedHome(
                sections = listOf(
                    HomeSection("live", "Live", listOf(INPUT, APP), false),
                    HomeSection("apps", "apps", listOf(PACKAGE)),
                ),
                startFocus = FieldPatch.Set("section:live"),
                header = HomeHeaderPatch(
                    title = FieldPatch.Set("Living Room"),
                    subtitle = FieldPatch.Set("Theater"),
                    showTitle = true,
                    showSubtitle = false,
                ),
                hidden = setOf("input:hdmi2", "pkg:com.hidden"),
                shown = setOf(SHOWN, "pkg:com.extra"),
                newApps = NewAppsPolicy(NewAppVisibility.HIDE, NewAppVisibility.SHOW, NewAppPosition.START),
            ),
            home,
        )
        assertEquals(listOf("input:hdmi2", "pkg:com.hidden"), home.hidden?.toList())
        assertEquals(listOf(SHOWN, "pkg:com.extra"), home.shown?.toList())
        assertEquals("items", cursor.nextName())
        assertEquals(
            ParsedHome(order = listOf(PACKAGE, APP, INPUT), startFocus = FieldPatch.Set(APP)),
            home(obj(field("order", targets(PACKAGE, APP, INPUT)), text("startFocus", APP))),
        )
    }

    @Test fun distinguishesHomeOmissionEmptyReplacementAndOverlayResets() {
        assertEquals(ParsedHome(), home(obj()))
        assertEquals(ParsedHome(hidden = setOf(APP)), home(obj(field("hidden", targets(APP)))))
        assertEquals(
            ParsedHome(order = emptyList(), hidden = emptySet(), shown = emptySet(), newApps = NewAppsPolicy()),
            home(obj(field("order", targets()), field("hidden", targets()), field("shown", targets()),
                field("newApps", obj())), overlay = true),
        )
        assertEquals(
            ParsedHome(startFocus = FieldPatch.Clear, header = HomeHeaderPatch(
                title = FieldPatch.Clear, subtitle = FieldPatch.Clear,
            )),
            home(obj(field("startFocus", NIL), field("header", obj(field("title", NIL), field("subtitle", NIL)))),
                overlay = true),
        )
        assertEquals(
            FieldPatch.Set("section:inherited"),
            home(obj(text("startFocus", "section:inherited")), overlay = true).startFocus,
        )
    }

    @Test fun retainsHomeErrorOrderAndTargetRules() {
        val cases = listOf(
            "Expected a home object." to listOf(NIL),
            "Duplicate home field: order." to obj(field("order", targets()), missing("order")),
            "Unexpected home field: other." to obj(missing("other")),
            "Expected a order array." to obj(field("order", NIL)),
            "Expected a target ID in hidden." to obj(field("hidden", array(listOf(NIL)))),
            "Invalid or duplicate target ID in order." to obj(field("order", targets("invalid"))),
            "Invalid or duplicate target ID in hidden." to obj(field("hidden", targets(APP, APP))),
            "Invalid or duplicate target ID in shown." to obj(field("shown", targets(INPUT))),
            "Expected a startFocus string." to obj(field("startFocus", bool(true))),
            "Invalid startFocus target." to obj(text("startFocus", "section:Invalid")),
            "startFocus references a section that does not exist." to obj(text("startFocus", "section:other")),
            "startFocus cannot be null in base profile." to obj(field("startFocus", NIL)),
            "home cannot combine order and sections." to obj(
                field("sections", array(section("live", APP))), field("order", targets()), text("startFocus", "section:other"),
            ),
            "A component ID cannot appear in both hidden and shown." to obj(
                field("shown", targets(APP)), field("hidden", targets(APP, "pkg:com.example")),
            ),
            "A package target and an app from the same package cannot be both hidden and shown." to obj(
                field("shown", targets(APP)), field("hidden", targets("pkg:com.example")),
            ),
        )
        for ((expected, tokens) in cases) rejectHome(expected, tokens)
    }

    @Test fun validatesSectionMembersBeforeResolvingFocus() {
        val valid = section("live", APP)
        val overflow = List(HomeSections.MAX_SECTIONS) { section("page-$it") } + listOf(listOf(NIL))
        val cases = listOf(
            "Expected a sections array." to listOf(NIL),
            "Sections array must not be empty." to array(),
            "Expected a section object." to array(listOf(NIL)),
            "Use at most ${HomeSections.MAX_SECTIONS} sections." to array(*overflow.toTypedArray()),
            "Expected a section ID." to array(obj(field("id", NIL))),
            "Invalid or duplicate section ID." to array(section("Invalid")),
            "Invalid or duplicate section ID." to array(valid, section("live", INPUT)),
            "Expected a section title." to array(obj(field("title", NIL))),
            "Invalid section title." to array(obj(text("title", "   "))),
            "Expected boolean for section showLabels." to array(obj(text("showLabels", "false"))),
            "Incomplete section." to array(obj()),
            "Incomplete section." to array(obj(text("id", "live"))),
            "Incomplete section." to array(obj(text("id", "live"), text("title", "Live"))),
            "Duplicate target across sections." to array(valid, section("other", APP)),
            "Duplicate section field: id." to array(obj(text("id", "live"), missing("id"))),
            "Unexpected section field: other." to array(obj(missing("other"))),
        )
        for ((expected, tokens) in cases) rejectHome(expected, obj(field("sections", tokens)))
    }

    @Test fun validatesHeaderAndNewAppsMembersInSourceOrder() {
        val headers = listOf(
            "Expected a header object." to listOf(NIL),
            "Header title cannot be null in base profile." to obj(field("title", NIL)),
            "Header subtitle cannot be null in base profile." to obj(field("subtitle", NIL)),
            "Expected a header title string." to obj(field("title", bool(true))),
            "Expected a header subtitle string." to obj(field("subtitle", bool(true))),
            "Invalid header title." to obj(text("title", "")),
            "Invalid header subtitle." to obj(text("subtitle", "")),
            "Expected boolean for showTitle." to obj(text("showTitle", "true")),
            "Expected boolean for showSubtitle." to obj(text("showSubtitle", "true")),
            "Duplicate header field: title." to obj(text("title", "Home"), missing("title")),
            "Unexpected header field: other." to obj(missing("other")),
        )
        for ((expected, tokens) in headers) rejectHome(expected, obj(field("header", tokens)))
        val policies = listOf(
            "Expected a newApps object." to listOf(NIL),
            "Expected show or hide in newApps." to obj(field("standard", NIL)),
            "Expected show or hide in newApps." to obj(text("tv", "Show")),
            "Expected end or start in newApps position." to obj(field("position", NIL)),
            "Expected end or start in newApps position." to obj(text("position", "middle")),
            "Duplicate newApps field: tv." to obj(text("tv", "show"), missing("tv")),
            "Unexpected newApps field: other." to obj(missing("other")),
            "Credential fields are not allowed in profile files." to obj(missing("Authorization")),
        )
        for ((expected, tokens) in policies) rejectHome(expected, obj(field("newApps", tokens)))
    }

    @Test fun readsItemKeysAndBothThumbnailSyntaxesWithoutAdvancingPastItems() {
        val cursor = Cursor(obj(
            field(INPUT, obj(text("label", " Console "), text("thumbnail", "images/console.png"))),
            field(PACKAGE, obj(field("thumbnail", obj(
                text("background", "#1122aa"), text("fit", "contain"), text("source", "images/package.webp"),
            )), field("showLabel", bool(false)))),
            field(APP, obj(field("thumbnail", obj(text("source", "images/app.jpg"))))),
        ) + member("appearance"))
        val items = ProfileHomeJson.readItemsPatchMap(cursor, allowNull = false)
        assertEquals(listOf(INPUT, PACKAGE, APP), items.keys.toList())
        assertEquals(ItemPatch(
            label = FieldPatch.Set("Console"), thumbnail = FieldPatch.Set(ThumbnailSpec("images/console.png")),
        ), items[INPUT])
        assertEquals(ItemPatch(
            thumbnail = FieldPatch.Set(ThumbnailSpec("images/package.webp", ThumbnailFit.CONTAIN, "#1122aa")),
            showLabel = FieldPatch.Set(false),
        ), items[PACKAGE])
        assertEquals(ItemPatch(thumbnail = FieldPatch.Set(ThumbnailSpec("images/app.jpg"))), items[APP])
        assertEquals("appearance", cursor.nextName())
    }

    @Test fun readsItemResetsOnlyInOverlays() {
        val fields = obj(field("label", NIL), field("showLabel", NIL), field("thumbnail", NIL))
        assertEquals(
            mapOf(APP to ItemPatch.CLEAR_ALL, INPUT to ItemPatch.CLEAR_ALL),
            items(obj(field(APP, NIL), field(INPUT, fields)), overlay = true),
        )
        assertEquals(
            mapOf(APP to ItemPatch(showLabel = FieldPatch.Clear)),
            items(obj(field(APP, obj(field("showLabel", NIL)))), overlay = true),
        )
        assertEquals(emptyMap(), items(obj(), overlay = true))
        rejectItems("Item entry cannot be null in base profile.", obj(field(APP, NIL)))
        rejectItems("Item label cannot be null in base profile.", item(field("label", NIL)))
        rejectItems("Item thumbnail cannot be null in base profile.", item(field("thumbnail", NIL)))
        rejectItems("Item showLabel cannot be null in base profile.", item(field("showLabel", NIL)))
    }

    @Test fun validatesItemsAndThumbnailsInSourceOrder() {
        val cases = listOf(
            "Expected an items object." to listOf(NIL),
            "Invalid items target ID." to obj(missing("section:main")),
            "Duplicate items key." to obj(field(APP, obj(text("label", "One"))), missing(APP)),
            "Expected an item customization object." to obj(text(APP, "label")),
            "Item customization object must not be empty." to item(),
            "Expected a custom label string." to item(field("label", bool(true))),
            "Invalid custom label." to item(text("label", "")),
            "Expected boolean for showLabel." to item(text("showLabel", "false")),
            "Duplicate item field: label." to item(text("label", "One"), missing("label")),
            "Unexpected item field: other." to item(missing("other")),
            "Invalid thumbnail source." to item(text("thumbnail", "invalid")),
            "Expected a thumbnail string or object." to item(field("thumbnail", bool(true))),
            "Expected a thumbnail source string." to thumb(field("source", NIL)),
            "Invalid thumbnail source." to thumb(text("source", "invalid")),
            "Expected cover or contain for thumbnail fit." to thumb(field("fit", NIL)),
            "Expected cover or contain for thumbnail fit." to thumb(text("fit", "stretch")),
            "Expected a #RRGGBB thumbnail background." to thumb(field("background", NIL)),
            "Invalid thumbnail background color." to thumb(text("background", "#fff")),
            "Thumbnail object requires source." to thumb(text("fit", "cover")),
            "Duplicate thumbnail field: source." to thumb(text("source", "one.png"), missing("source")),
            "Unexpected thumbnail field: other." to thumb(missing("other")),
        )
        for ((expected, tokens) in cases) rejectItems(expected, tokens)
    }

    @Test fun enforcesItemAndThumbnailLimitsAtTheirOriginalPositions() {
        val labels = List(ProfileLabels.MAX_ENTRIES) { textItem("pkg:com.app$it", "label", "Label") }
        val thumbnails = List(ThumbnailRules.MAX_THUMBNAILS) { textItem("pkg:com.app$it", "thumbnail", "one.png") }
        assertEquals(ProfileLabels.MAX_ENTRIES, items(obj(*labels.toTypedArray())).size)
        assertEquals(ThumbnailRules.MAX_THUMBNAILS, items(obj(*thumbnails.toTypedArray())).size)
        rejectItems("Duplicate items key.", obj(*labels.toTypedArray(), missing("pkg:com.app0")))
        rejectItems("Use at most ${ProfileLabels.MAX_ENTRIES} custom items.", obj(*labels.toTypedArray(), missing("invalid")))
        rejectItems("Invalid thumbnail source.", obj(*thumbnails.toTypedArray(), textItem(APP, "thumbnail", "invalid")))
        rejectItems("Use at most ${ThumbnailRules.MAX_THUMBNAILS} custom thumbnails.",
            obj(*thumbnails.toTypedArray(), textItem(APP, "thumbnail", "one.png")))
    }

    private fun home(tokens: List<Lexeme>, overlay: Boolean = false) =
        ProfileHomeJson.readHome(Cursor(tokens), allowNull = overlay)

    private fun items(tokens: List<Lexeme>, overlay: Boolean = false) =
        ProfileHomeJson.readItemsPatchMap(Cursor(tokens), allowNull = overlay)

    private fun rejectHome(message: String, tokens: List<Lexeme>) =
        assertEquals(message, assertFailsWith<IllegalArgumentException> { home(tokens) }.message)

    private fun rejectItems(message: String, tokens: List<Lexeme>) =
        assertEquals(message, assertFailsWith<IllegalArgumentException> { items(tokens) }.message)

    private fun section(id: String, vararg ids: String) =
        obj(text("id", id), text("title", id), field("items", targets(*ids)))

    private fun item(vararg fields: List<Lexeme>) = obj(field(APP, obj(*fields)))
    private fun thumb(vararg fields: List<Lexeme>) = item(field("thumbnail", obj(*fields)))
    private fun textItem(id: String, name: String, value: String) = field(id, obj(text(name, value)))
    private fun targets(vararg ids: String) = array(*ids.map { listOf(word(it)) }.toTypedArray())
    private fun missing(name: String) = listOf(member(name))
    private fun text(name: String, value: String) = field(name, word(value))
    private fun field(name: String, value: Lexeme) = field(name, listOf(value))
    private fun field(name: String, value: List<Lexeme>) = listOf(member(name)) + value
    private fun obj(vararg fields: List<Lexeme>) = container(Token.BEGIN_OBJECT, Token.END_OBJECT, fields)
    private fun array(vararg entries: List<Lexeme>) = container(Token.BEGIN_ARRAY, Token.END_ARRAY, entries)
    private fun container(begin: Token, end: Token, entries: Array<out List<Lexeme>>) =
        listOf(tok(begin)) + entries.flatMap { it } + tok(end)

    private companion object {
        const val APP = "com.example/com.example.Main"
        const val SHOWN = "com.shown/com.shown.Main"
        const val PACKAGE = "pkg:com.example"
        const val INPUT = "input:hdmi1"
        val NIL = tok(Token.NULL)
    }
}
