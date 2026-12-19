package com.georgebuilds.tvhome.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ItemCustomizationTest {
    @Test fun thumbnailRulesParseAndValidateAllAllowedAndDisallowedSources() {
        assertEquals(ThumbnailFit.COVER, ThumbnailFit.of("cover"))
        assertEquals(ThumbnailFit.CONTAIN, ThumbnailFit.of("contain"))
        assertEquals("Cover", ThumbnailFit.COVER.label)
        assertEquals("Contain", ThumbnailFit.CONTAIN.label)
        assertNull(ThumbnailFit.of("fill"))

        val repo = assertIs<ThumbnailSource.RepoAsset>(ThumbnailRules.parseSource("assets/jellyfin.webp"))
        assertEquals("assets/jellyfin.webp", repo.raw)
        assertTrue(ThumbnailRules.isValidSource("assets/jellyfin.webp"))
        assertIs<ThumbnailSource.RepoAsset>(ThumbnailRules.parseSource("img/sub_1/plex-mark.PNG"))
        assertIs<ThumbnailSource.RepoAsset>(ThumbnailRules.parseSource("a.jpg"))
        assertIs<ThumbnailSource.RepoAsset>(ThumbnailRules.parseSource("a.jpeg"))

        val lan = assertIs<ThumbnailSource.LanUrl>(ThumbnailRules.parseSource("http://192.168.50.20:8080/thumbs/jf.webp"))
        assertEquals("http://192.168.50.20:8080/thumbs/jf.webp", lan.raw)
        assertIs<ThumbnailSource.LanUrl>(ThumbnailRules.parseSource("https://10.0.0.5/art/plex.png"))
        assertTrue(ThumbnailRules.isLanThumbnailUrl("http://192.168.50.20:8080/thumbs/jf.webp"))
        assertFalse(ThumbnailRules.isLanThumbnailUrl("assets/jellyfin.webp"))

        val local = assertIs<ThumbnailSource.LocalAsset>(ThumbnailRules.parseSource("local:0123456789abcdef"))
        assertEquals("0123456789abcdef", local.id)
        assertTrue(ThumbnailRules.isLocalAssetId("0123456789abcdef"))
        assertTrue(ThumbnailRules.isLocalAssetId("a".repeat(64)))
        assertFalse(ThumbnailRules.isLocalAssetId("0123456789abcde"))
        assertFalse(ThumbnailRules.isLocalAssetId("a".repeat(65)))
        assertFalse(ThumbnailRules.isLocalAssetId("0123456789ABCDEF"))
        assertFalse(ThumbnailRules.isLocalAssetId("0123456789abcde/"))
        assertFalse(ThumbnailRules.isLocalAssetId("0123456789abcde:"))
        assertFalse(ThumbnailRules.isLocalAssetId("0123456789abcdeg"))

        val rejected = listOf(
            "",
            "a".repeat(253) + ".png",
            "https://cdn.example.com/art.webp",
            "http://192.168.50.20/thumbs/noext",
            "http://192.168.50.20/thumbs/anim.gif",
            "http://192.168.50.20/thumbs/a.webp?q=1",
            "data:image/png;base64,AAAA",
            "/leading/slash.png",
            "../escape.png",
            "assets/../escape.png",
            "assets/./dot.png",
            "assets//double.png",
            "assets/bad.svg",
            "assets/bad.gif",
            "assets/bad\\slash.png",
            "local:short",
            "local:UPPERCASE12345678",
        )
        for (src in rejected) {
            assertNull(ThumbnailRules.parseSource(src), src)
            assertFalse(ThumbnailRules.isValidSource(src), src)
        }

        assertTrue(ThumbnailRules.isValidBackground("#141414"))
        assertTrue(ThumbnailRules.isValidBackground("#aAbBcC"))
        assertFalse(ThumbnailRules.isValidBackground("#123"))
        assertFalse(ThumbnailRules.isValidBackground("141414"))
        assertFalse(ThumbnailRules.isValidBackground("#GGGGGG"))
    }

    @Test fun thumbnailSpecAndItemConfigValidateAndApplyPatches() {
        val short = ThumbnailSpec("assets/jf.webp")
        assertTrue(short.isShorthand)
        assertIs<ThumbnailSource.RepoAsset>(short.parsedSource)

        val full = ThumbnailSpec("assets/plex.png", ThumbnailFit.CONTAIN, "#1F2640")
        assertFalse(full.isShorthand)
        assertFalse(ThumbnailSpec("assets/plex.png", ThumbnailFit.COVER, "#1F2640").isShorthand)
        assertFalse(ThumbnailSpec("assets/plex.png", ThumbnailFit.CONTAIN, null).isShorthand)

        assertFailsWith<IllegalArgumentException> { ThumbnailSpec("https://public.example/a.png") }
        assertFailsWith<IllegalArgumentException> { ThumbnailSpec("assets/a.png", background = "bad") }

        assertTrue(ItemConfig().isEmpty)
        assertFalse(ItemConfig(label = "X").isEmpty)
        assertFalse(ItemConfig(thumbnail = short).isEmpty)
        assertFalse(ItemConfig(showLabel = false).isEmpty)

        val emptyPatch = ItemPatch()
        assertTrue(emptyPatch.isEmpty)
        assertFalse(emptyPatch.clearsAll)
        assertTrue(ItemPatch.CLEAR_ALL.clearsAll)
        assertFalse(ItemPatch(label = FieldPatch.Clear).clearsAll)
        assertFalse(ItemPatch(label = FieldPatch.Clear, thumbnail = FieldPatch.Clear).clearsAll)
        assertFalse(ItemPatch(label = FieldPatch.Set("A")).isEmpty)
        assertFalse(ItemPatch(thumbnail = FieldPatch.Set(short)).isEmpty)
        assertFalse(ItemPatch(showLabel = FieldPatch.Set(false)).isEmpty)

        val base = ItemConfig(label = "Base", thumbnail = short, showLabel = true)
        assertEquals(base, emptyPatch.applyTo(base))
        assertNull(ItemPatch.CLEAR_ALL.applyTo(base))
        assertEquals(
            ItemConfig(label = "New", thumbnail = null, showLabel = false),
            ItemPatch(label = FieldPatch.Set("New"), thumbnail = FieldPatch.Clear, showLabel = FieldPatch.Set(false)).applyTo(base),
        )
        assertEquals(base, ItemPatch.fromConfig(base).applyTo(null))
        assertTrue(ItemPatch.fromConfig(ItemConfig()).isEmpty)

        val merged = ItemPatch(label = FieldPatch.Set("A"), thumbnail = FieldPatch.Set(short))
            .mergeWith(ItemPatch(thumbnail = FieldPatch.Clear, showLabel = FieldPatch.Set(false)))
        assertEquals(ItemPatch(label = FieldPatch.Set("A"), thumbnail = FieldPatch.Clear, showLabel = FieldPatch.Set(false)), merged)

        assertNull(ItemPatch.fromConfig(base).pruneAgainst(base))
        assertNull(ItemPatch.CLEAR_ALL.pruneAgainst(null))
        assertEquals(ItemPatch.CLEAR_ALL, ItemPatch.CLEAR_ALL.pruneAgainst(base))
        assertEquals(
            ItemPatch(label = FieldPatch.Set("Other")),
            ItemPatch(label = FieldPatch.Set("Other"), thumbnail = FieldPatch.Set(short)).pruneAgainst(base),
        )
    }

    @Test fun itemsDiffComparesLabelsThumbnailsAndShowLabelPerComponent() {
        val tube = "com.tube/com.tube.Tube"
        val files = "com.files/com.files.Files"
        val catalog = listOf(
            ResolvedCatalogEntry(tube, AppKind.LEANBACK),
            ResolvedCatalogEntry(files, AppKind.STANDARD),
        )
        val keys = TargetResolver.resolve(emptyList(), catalog)
        val t1 = ThumbnailSpec("assets/t1.webp")
        val t2 = ThumbnailSpec("assets/t2.webp")

        val same = ItemsDiff.compute(
            mapOf(tube to ItemConfig(label = "Tube", thumbnail = t1, showLabel = false)),
            mapOf("pkg:com.tube" to ItemConfig(label = "Tube", thumbnail = t1, showLabel = false)),
            setOf(tube, files),
            keys,
        )
        assertFalse(same.changed)
        assertEquals(0, same.showLabelChanges)

        val diff = ItemsDiff.compute(
            mapOf(
                tube to ItemConfig(label = "Tube", thumbnail = t1, showLabel = true),
                "pkg:gone.app" to ItemConfig(thumbnail = t1),
            ),
            mapOf(
                "pkg:com.tube" to ItemConfig(label = "YT", thumbnail = t2, showLabel = false),
                "pkg:com.files" to ItemConfig(thumbnail = t1),
                files to ItemConfig(thumbnail = t2),
            ),
            setOf(tube, files),
            keys,
        )
        assertTrue(diff.changed)
        assertEquals(1, diff.labels.updated.size)
        assertEquals(listOf(ThumbnailChange(files, null, t2, available = true)), diff.thumbnailsAdded)
        assertEquals(listOf(ThumbnailChange("pkg:com.tube", t1, t2, available = true)), diff.thumbnailsUpdated)
        assertEquals(listOf(ThumbnailChange("pkg:gone.app", t1, null, available = false)), diff.thumbnailsRemoved)
        assertEquals(1, diff.showLabelChanges)

        // ShowLabel-only change triggers changed=true.
        val showOnly = ItemsDiff.compute(
            mapOf(tube to ItemConfig(showLabel = true)),
            mapOf(tube to ItemConfig(showLabel = false)),
            setOf(tube),
        )
        assertTrue(showOnly.changed)
        assertEquals(1, showOnly.showLabelChanges)
        assertEquals(1, ItemsDiff.compute(emptyMap(), mapOf(tube to ItemConfig(showLabel = false)), setOf(tube)).showLabelChanges)
        assertEquals(1, ItemsDiff.compute(mapOf(tube to ItemConfig(showLabel = false)), emptyMap(), setOf(tube)).showLabelChanges)

        val thumbAddedOnly = ItemsDiff.compute(emptyMap(), mapOf(tube to ItemConfig(thumbnail = t1)), setOf(tube))
        assertTrue(thumbAddedOnly.changed)
        val thumbRemovedOnly = ItemsDiff.compute(mapOf(tube to ItemConfig(thumbnail = t1)), emptyMap(), setOf(tube))
        assertTrue(thumbRemovedOnly.changed)
        val thumbUpdatedOnly = ItemsDiff.compute(mapOf(tube to ItemConfig(thumbnail = t1)), mapOf(tube to ItemConfig(thumbnail = t2)), setOf(tube))
        assertTrue(thumbUpdatedOnly.changed)
    }
}
