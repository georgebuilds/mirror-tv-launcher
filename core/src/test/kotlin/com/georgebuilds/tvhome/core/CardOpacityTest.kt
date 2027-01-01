package com.georgebuilds.tvhome.core

import com.georgebuilds.tvhome.core.profilesync.ConflictChoice
import com.georgebuilds.tvhome.core.profilesync.ConflictResolution
import com.georgebuilds.tvhome.core.profilesync.ProfileSyncMode
import com.georgebuilds.tvhome.core.profilesync.ProfileSyncReconciler
import com.georgebuilds.tvhome.core.profilesync.ReconcileDecision
import com.georgebuilds.tvhome.core.profilesync.StageReason
import com.georgebuilds.tvhome.core.profilesync.SyncHolds
import com.georgebuilds.tvhome.core.profilesync.SyncLedger
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class CardOpacityTest {
    private val office = DeviceIdentity("office", "fixture")

    @Test fun deviceOverridesAndDefaultsRoundTrip() {
        val default = parse("""{"version":1}""")
        assertEquals(100, default.base.appearance.cardOpacityPercent)
        assertTrue("cardOpacityPercent" !in LayoutProfileJson.encode(default).decodeToString())

        val doc = parse(document("60", "100"))
        val exported = LayoutProfileJson.encode(doc).decodeToString()
        assertContains(exported, "\"cardOpacityPercent\": 100")
        assertEquals(doc, parse(exported))
        assertEquals(100, FleetProfile.resolve(doc, office).appearance.cardOpacityPercent)
        assertEquals(60, FleetProfile.resolve(doc, office.copy(tvName = "den")).appearance.cardOpacityPercent)
        assertEquals(60, FleetProfile.resolve(parse(document("60")), office).appearance.cardOpacityPercent)
        assertEquals(0, FleetProfile.resolve(parse(document("60", "0")), office).appearance.cardOpacityPercent)
    }

    @Test fun rejectsInvalidValuesInBaseAndOverlay() {
        for (invalid in listOf("-1", "101", "60.5", "60.0", "6e1", "2147483648", "\"60\"", "null")) {
            assertFailsWith<IllegalArgumentException>(invalid) { parse(document(invalid)) }
            assertFailsWith<IllegalArgumentException>(invalid) { parse(document("60", invalid)) }
        }
        assertFailsWith<IllegalArgumentException> {
            parse("""{"version":1,"appearance":{"cardOpacityPercent":60,"cardOpacityPercent":0}}""")
        }
    }

    @Test fun syncStagesConflictingOpacityAndPrunesConvergedEdits() {
        val current = parse(document("100"))
        val remote = parse(document("60"))
        val local = ProfilePatch(cardOpacityPercent = 20)
        val ledger = SyncLedger(appliedFingerprint = "old")
        fun decide(override: ProfilePatch) = ProfileSyncReconciler.decide(
            ProfileSyncMode.AUTO, ledger, current, override, remote, "new", office, false, false, SyncHolds(),
        )

        val keys = setOf(ProfileKey.CARD_OPACITY)
        assertEquals(ReconcileDecision.Stage(StageReason.CONFLICTING_OVERRIDES, keys), decide(local))
        assertEquals(ReconcileDecision.AutoApply(ProfilePatch.EMPTY), decide(local.copy(cardOpacityPercent = 60)))
        for ((choice, expected) in listOf(ConflictChoice.USE_REPO_VERSION to ProfilePatch.EMPTY, ConflictChoice.KEEP_MY_CHANGES to local)) {
            assertEquals(
                ConflictResolution.Apply(expected),
                ProfileSyncReconciler.resolveConflictChoice(choice, local, remote, office, keys, remoteFingerprint = "new"),
            )
        }
        val snippet = assertNotNull(ProfileSyncReconciler.overlaySnippetJson(current, office, local))
        assertContains(snippet, "\"cardOpacityPercent\":20")
    }

    private fun parse(raw: String) = ProfileJsonReader.read(raw.byteInputStream()).toFleetDocument()

    private fun document(base: String, overlay: String? = null): String {
        val appearance = overlay?.let { """"appearance":{"cardOpacityPercent":$it}""" }.orEmpty()
        return """{"version":1,"appearance":{"cardOpacityPercent":$base},"devices":[
            {"id":"office","match":{"tvName":"office"},"set":{$appearance}}]}"""
    }
}
