package com.georgebuilds.tvhome.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeHeaderTest {

    @Test
    fun defaultsAndSanitizationMatchSpec() {
        assertTrue(HomeHeader.DEFAULT.isDefault)
        assertFalse(HomeHeader(title = "Living Room").isDefault)
        assertFalse(HomeHeader(showTitle = false).isDefault)
        assertFalse(HomeHeader(subtitle = "Welcome").isDefault)
        assertFalse(HomeHeader(showSubtitle = false).isDefault)

        assertEquals("Living Room", HomeHeader.sanitizeTitle("  Living Room  "))
        assertEquals("a".repeat(40), HomeHeader.sanitizeTitle("a".repeat(40)))
        assertNull(HomeHeader.sanitizeTitle("a".repeat(41)))
        assertNull(HomeHeader.sanitizeTitle("   "))
        assertNull(HomeHeader.sanitizeTitle("Bad\u0007Title"))

        assertEquals("Pick a show", HomeHeader.sanitizeSubtitle("  Pick a show  "))
        assertEquals("b".repeat(96), HomeHeader.sanitizeSubtitle("b".repeat(96)))
        assertNull(HomeHeader.sanitizeSubtitle("b".repeat(97)))
        assertNull(HomeHeader.sanitizeSubtitle(""))
        assertNull(HomeHeader.sanitizeSubtitle("Line1\nLine2"))
    }

    @Test
    fun patchApplyMergePruneAndDiffCoverAllBranches() {
        assertTrue(HomeHeaderPatch.EMPTY.isEmpty)
        assertFalse(HomeHeaderPatch(title = FieldPatch.Clear).isEmpty)
        assertFalse(HomeHeaderPatch(showTitle = false).isEmpty)
        assertFalse(HomeHeaderPatch(subtitle = FieldPatch.Clear).isEmpty)
        assertFalse(HomeHeaderPatch(showSubtitle = false).isEmpty)

        val base = HomeHeader(title = "Family TV", showTitle = true, subtitle = "Press OK", showSubtitle = true)
        val setPatch = HomeHeaderPatch(
            title = FieldPatch.Set("Office TV"),
            showTitle = false,
            subtitle = FieldPatch.Set("Quiet mode"),
            showSubtitle = false,
        )
        assertEquals(
            HomeHeader(title = "Office TV", showTitle = false, subtitle = "Quiet mode", showSubtitle = false),
            setPatch.applyTo(base),
        )
        val clearPatch = HomeHeaderPatch(title = FieldPatch.Clear, subtitle = FieldPatch.Clear)
        assertEquals(HomeHeader(title = null, showTitle = true, subtitle = null, showSubtitle = true), clearPatch.applyTo(base))
        assertEquals(base, HomeHeaderPatch.EMPTY.applyTo(base))

        val merged = setPatch.mergeWith(HomeHeaderPatch(title = FieldPatch.Clear, showTitle = true, showSubtitle = true))
        assertEquals(
            HomeHeaderPatch(
                title = FieldPatch.Clear,
                showTitle = true,
                subtitle = FieldPatch.Set("Quiet mode"),
                showSubtitle = true,
            ),
            merged,
        )
        assertEquals(setPatch, setPatch.mergeWith(HomeHeaderPatch.EMPTY))

        // Prune: converged fields drop; non-converged stay.
        assertNull(setPatch.pruneAgainst(setPatch.applyTo(base)))
        assertNull(HomeHeaderPatch(title = FieldPatch.Clear, subtitle = FieldPatch.Clear).pruneAgainst(HomeHeader.DEFAULT))
        assertEquals(
            HomeHeaderPatch(title = FieldPatch.Clear, subtitle = FieldPatch.Clear),
            HomeHeaderPatch(title = FieldPatch.Clear, subtitle = FieldPatch.Clear).pruneAgainst(base),
        )
        assertEquals(
            setPatch,
            setPatch.pruneAgainst(base),
        )
        assertEquals(
            HomeHeaderPatch(showTitle = false),
            HomeHeaderPatch(showTitle = false).pruneAgainst(base),
        )
        assertEquals(
            HomeHeaderPatch(showSubtitle = false),
            HomeHeaderPatch(showSubtitle = false).pruneAgainst(base),
        )

        // Diff: identical -> null; set/clear/bool changes -> exact patch.
        assertNull(HomeHeaderPatch.diff(base, base))
        assertEquals(setPatch, HomeHeaderPatch.diff(base, setPatch.applyTo(base)))
        assertEquals(
            HomeHeaderPatch(title = FieldPatch.Clear, subtitle = FieldPatch.Clear),
            HomeHeaderPatch.diff(base, HomeHeader.DEFAULT),
        )
    }

    @Test
    fun fleetAndReconcilerIntegrateHomeHeader() {
        val base = HomeProfile(header = HomeHeader(title = "Home", subtitle = "Use D-pad"))
        val patch = ProfilePatch(header = HomeHeaderPatch(title = FieldPatch.Set("Office"), showSubtitle = false))
        assertTrue(ProfileKey.HEADER in patch.keys)
        assertFalse(ProfileKey.HEADER in ProfilePatch(header = HomeHeaderPatch.EMPTY).keys)

        val applied = FleetProfile.apply(base, patch)
        assertEquals(HomeHeader(title = "Office", showTitle = true, subtitle = "Use D-pad", showSubtitle = false), applied.header)
        assertEquals(setOf(ProfileKey.HEADER), FleetProfile.changedKeys(base, applied))

        val merged1 = FleetProfile.merge(ProfilePatch.EMPTY, patch)
        assertEquals(patch.header, merged1.header)
        val merged2 = FleetProfile.merge(patch, ProfilePatch.EMPTY)
        assertEquals(patch.header, merged2.header)
        val merged3 = FleetProfile.merge(patch, ProfilePatch(header = HomeHeaderPatch(subtitle = FieldPatch.Clear)))
        assertEquals(
            HomeHeaderPatch(title = FieldPatch.Set("Office"), subtitle = FieldPatch.Clear, showSubtitle = false),
            merged3.header,
        )

        assertTrue(FleetProfile.prune(patch, applied).isEmpty)
        assertEquals(patch.header, FleetProfile.prune(patch, base).header)

        val doc = FleetDocument(base = base)
        val id = DeviceIdentity(tvName = "office", deviceCodename = "lushan")
        val snippet = com.georgebuilds.tvhome.core.profilesync.ProfileSyncReconciler.overlaySnippetJson(
            doc,
            id,
            ProfilePatch(
                header = HomeHeaderPatch(
                    title = FieldPatch.Clear,
                    showTitle = false,
                    subtitle = FieldPatch.Set("Hello"),
                    showSubtitle = true,
                ),
            ),
        )!!
        assertTrue(snippet.contains("\"header\":{\"title\":null,\"showTitle\":false,\"subtitle\":\"Hello\",\"showSubtitle\":true}"))
        val snippet2 = com.georgebuilds.tvhome.core.profilesync.ProfileSyncReconciler.overlaySnippetJson(
            doc,
            id,
            ProfilePatch(header = HomeHeaderPatch(title = FieldPatch.Set("Den"), subtitle = FieldPatch.Clear)),
        )!!
        assertTrue(snippet2.contains("\"header\":{\"title\":\"Den\",\"subtitle\":null}"))
        assertNull(
            com.georgebuilds.tvhome.core.profilesync.ProfileSyncReconciler.overlaySnippetJson(
                doc,
                id,
                ProfilePatch(header = HomeHeaderPatch.EMPTY),
            ),
        )
        val snippetWithEmptyHeader = com.georgebuilds.tvhome.core.profilesync.ProfileSyncReconciler.overlaySnippetJson(
            doc,
            id,
            ProfilePatch(theme = HomeTheme.GLADE, header = HomeHeaderPatch.EMPTY),
        )!!
        assertFalse(snippetWithEmptyHeader.contains("\"header\""))
        val snippetBoolOnly = com.georgebuilds.tvhome.core.profilesync.ProfileSyncReconciler.overlaySnippetJson(
            doc,
            id,
            ProfilePatch(header = HomeHeaderPatch(showTitle = false)),
        )!!
        assertTrue(snippetBoolOnly.contains("\"header\":{\"showTitle\":false}"))
        assertEquals(
            "Header",
            com.georgebuilds.tvhome.core.profilesync.ProfileSyncReconciler.keyLabel(ProfileKey.HEADER),
        )
        val dropped = com.georgebuilds.tvhome.core.profilesync.ProfileSyncReconciler.dropKeys(
            patch,
            setOf(ProfileKey.HEADER),
        )
        assertNull(dropped.header)
        assertEquals(
            patch.header,
            com.georgebuilds.tvhome.core.profilesync.ProfileSyncReconciler.dropKeys(patch, emptySet()).header,
        )
    }
}
