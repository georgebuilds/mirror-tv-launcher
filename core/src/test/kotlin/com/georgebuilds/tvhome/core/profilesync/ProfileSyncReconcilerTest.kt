package com.georgebuilds.tvhome.core.profilesync

import com.georgebuilds.tvhome.core.AmbientConfig
import com.georgebuilds.tvhome.core.DeviceIdentity
import com.georgebuilds.tvhome.core.DeviceMatch
import com.georgebuilds.tvhome.core.DeviceOverlay
import com.georgebuilds.tvhome.core.FleetDocument
import com.georgebuilds.tvhome.core.HomeAppearance
import com.georgebuilds.tvhome.core.HomeColorMode
import com.georgebuilds.tvhome.core.HomeLayout
import com.georgebuilds.tvhome.core.HomeProfile
import com.georgebuilds.tvhome.core.HomeTheme
import com.georgebuilds.tvhome.core.HookPanel
import com.georgebuilds.tvhome.core.NewAppPosition
import com.georgebuilds.tvhome.core.NewAppVisibility
import com.georgebuilds.tvhome.core.NewAppsPolicy
import com.georgebuilds.tvhome.core.PanelPlacement
import com.georgebuilds.tvhome.core.PanelTemplate
import com.georgebuilds.tvhome.core.ProfileKey
import com.georgebuilds.tvhome.core.ProfileMeta
import com.georgebuilds.tvhome.core.ProfilePatch
import com.georgebuilds.tvhome.core.RailPosition
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProfileSyncReconcilerTest {
    private val identity = DeviceIdentity(tvName = "office", deviceCodename = "lushan")
    private val sourceId = "github|api.github.com|example/home|main|fleet.json"
    private val fp1 = "1111111111111111111111111111111111111111"
    private val fp2 = "2222222222222222222222222222222222222222"
    private val fp3 = "3333333333333333333333333333333333333333"

    private val baseDoc = FleetDocument(
        meta = ProfileMeta(name = "household", revision = "2026-12-18.1"),
        base = HomeProfile(
            order = listOf("pkg:com.alpha", "pkg:com.beta"),
            appearance = HomeAppearance(theme = HomeTheme.LUMEN, colorMode = HomeColorMode.DARK),
            labels = mapOf("input:hdmi1" to "HDMI 1", "input:hdmi2" to "HDMI 2"),
        ),
        devices = listOf(
            DeviceOverlay(
                id = "office",
                match = DeviceMatch(tvName = "office", deviceCodename = "lushan"),
                set = ProfilePatch(layout = HomeLayout.LIST),
            ),
            DeviceOverlay(
                id = "bedroom",
                match = DeviceMatch(tvName = "bedroom"),
                set = ProfilePatch(theme = HomeTheme.FILAMENT),
            ),
        ),
    )

    @Test fun enumLookupsCoverValidAndInvalidValues() {
        assertEquals(ProfileSyncMode.AUTO, ProfileSyncMode.of("auto"))
        assertEquals(ProfileSyncMode.REVIEW, ProfileSyncMode.of("review"))
        assertNull(ProfileSyncMode.of("unknown"))
        assertNull(ProfileSyncMode.of(null))

        for (reason in StageReason.entries) {
            assertEquals(reason, StageReason.of(reason.value))
        }
        assertNull(StageReason.of("unknown"))
        assertNull(StageReason.of(null))
    }

    @Test fun sameAppliedFingerprintIsNoopSoUndoSticks() {
        val remoteDoc = baseDoc.copy(base = baseDoc.base.copy(appearance = HomeAppearance(theme = HomeTheme.HEARTH)))
        val decision = ProfileSyncReconciler.decide(
            mode = ProfileSyncMode.AUTO,
            ledger = SyncLedger(appliedFingerprint = fp1, dismissedFingerprint = null, sourceIdentity = sourceId),
            currentDoc = baseDoc,
            currentOverride = ProfilePatch.EMPTY,
            remoteDoc = remoteDoc,
            remoteFingerprint = fp1,
            identity = identity,
            emptyHome = false,
            panelSourcesChanged = false,
            holds = SyncHolds(),
        )
        assertEquals(ReconcileDecision.Noop, decision)
    }

    @Test fun dismissedFingerprintIsNoopUntilNewerCommitArrives() {
        val remoteDoc = baseDoc.copy(base = baseDoc.base.copy(appearance = HomeAppearance(theme = HomeTheme.HEARTH)))
        val ledger = SyncLedger(appliedFingerprint = fp1, dismissedFingerprint = fp2, sourceIdentity = sourceId)

        assertEquals(
            ReconcileDecision.Noop,
            ProfileSyncReconciler.decide(
                mode = ProfileSyncMode.AUTO,
                ledger = ledger,
                currentDoc = baseDoc,
                currentOverride = ProfilePatch(theme = HomeTheme.GLADE),
                remoteDoc = remoteDoc,
                remoteFingerprint = fp2,
                identity = identity,
                emptyHome = false,
                panelSourcesChanged = false,
                holds = SyncHolds(),
            ),
        )

        val newerDecision = ProfileSyncReconciler.decide(
            mode = ProfileSyncMode.AUTO,
            ledger = ledger,
            currentDoc = baseDoc,
            currentOverride = ProfilePatch(theme = HomeTheme.GLADE),
            remoteDoc = remoteDoc,
            remoteFingerprint = fp3,
            identity = identity,
            emptyHome = false,
            panelSourcesChanged = false,
            holds = SyncHolds(),
        )
        assertEquals(
            ReconcileDecision.Stage(StageReason.CONFLICTING_OVERRIDES, setOf(ProfileKey.THEME)),
            newerDecision,
        )
    }

    @Test fun differentSourceIdentityTreatsPullAsFirstSync() {
        val ledger = SyncLedger(appliedFingerprint = fp1, dismissedFingerprint = fp1, sourceIdentity = "other-source")
        val decision = ProfileSyncReconciler.decide(
            mode = ProfileSyncMode.AUTO,
            ledger = ledger,
            currentDoc = baseDoc,
            currentOverride = ProfilePatch.EMPTY,
            remoteDoc = baseDoc,
            remoteFingerprint = fp1,
            identity = identity,
            emptyHome = false,
            panelSourcesChanged = false,
            holds = SyncHolds(),
            sourceIdentity = sourceId,
        )
        assertEquals(ReconcileDecision.Stage(StageReason.FIRST_SYNC, emptySet()), decision)
    }

    @Test fun anyActiveHoldDefersReconciliation() {
        val remoteDoc = baseDoc.copy(base = baseDoc.base.copy(order = listOf("pkg:com.beta", "pkg:com.alpha")))
        val ledger = SyncLedger(appliedFingerprint = fp1, sourceIdentity = sourceId)
        val holdStates = listOf(
            SyncHolds(profileScreenResumed = true),
            SyncHolds(previewOpen = true),
            SyncHolds(phoneEditorListening = true),
            SyncHolds(homeMoveActive = true),
        )
        for (holds in holdStates) {
            assertTrue(holds.any)
            assertEquals(
                ReconcileDecision.Defer,
                ProfileSyncReconciler.decide(
                    mode = ProfileSyncMode.AUTO,
                    ledger = ledger,
                    currentDoc = baseDoc,
                    currentOverride = ProfilePatch.EMPTY,
                    remoteDoc = remoteDoc,
                    remoteFingerprint = fp2,
                    identity = identity,
                    emptyHome = false,
                    panelSourcesChanged = false,
                    holds = holds,
                ),
            )
        }
        assertFalse(SyncHolds().any)
    }

    @Test fun cleanPullAutoApplies() {
        val remoteDoc = baseDoc.copy(base = baseDoc.base.copy(order = listOf("pkg:com.beta", "pkg:com.alpha")))
        val decision = ProfileSyncReconciler.decide(
            mode = ProfileSyncMode.AUTO,
            ledger = SyncLedger(appliedFingerprint = fp1, sourceIdentity = sourceId),
            currentDoc = baseDoc,
            currentOverride = ProfilePatch.EMPTY,
            remoteDoc = remoteDoc,
            remoteFingerprint = fp2,
            identity = identity,
            emptyHome = false,
            panelSourcesChanged = false,
            holds = SyncHolds(),
        )
        assertEquals(ReconcileDecision.AutoApply(ProfilePatch.EMPTY), decision)
    }

    @Test fun nonOverlappingOverrideAutoAppliesAndPrunesConvergedKeys() {
        val remoteDoc = baseDoc.copy(
            base = baseDoc.base.copy(
                order = listOf("pkg:com.beta", "pkg:com.alpha"),
                appearance = baseDoc.base.appearance.copy(colorMode = HomeColorMode.LIGHT),
                labels = mapOf("input:hdmi1" to "Console", "input:hdmi2" to "HDMI 2"),
            ),
        )
        val currentOverride = ProfilePatch(
            theme = HomeTheme.HEARTH,
            colorMode = HomeColorMode.LIGHT, // converged with remote
            labels = mapOf("input:hdmi2" to "Switch"), // disjoint label key
        )
        val decision = ProfileSyncReconciler.decide(
            mode = ProfileSyncMode.AUTO,
            ledger = SyncLedger(appliedFingerprint = fp1, sourceIdentity = sourceId),
            currentDoc = baseDoc,
            currentOverride = currentOverride,
            remoteDoc = remoteDoc,
            remoteFingerprint = fp2,
            identity = identity,
            emptyHome = false,
            panelSourcesChanged = false,
            holds = SyncHolds(),
        )
        assertEquals(
            ReconcileDecision.AutoApply(
                ProfilePatch(
                    theme = HomeTheme.HEARTH,
                    labels = mapOf("input:hdmi2" to "Switch"),
                ),
            ),
            decision,
        )
    }

    @Test fun labelOnlyRemoteChangeWithNullOverrideLabelsAutoApplies() {
        val remoteDoc = baseDoc.copy(
            base = baseDoc.base.copy(
                labels = mapOf("input:hdmi1" to "Console", "input:hdmi2" to "HDMI 2"),
            ),
        )
        val decision = ProfileSyncReconciler.decide(
            mode = ProfileSyncMode.AUTO,
            ledger = SyncLedger(appliedFingerprint = fp1, sourceIdentity = sourceId),
            currentDoc = baseDoc,
            currentOverride = ProfilePatch(theme = HomeTheme.HEARTH),
            remoteDoc = remoteDoc,
            remoteFingerprint = fp2,
            identity = identity,
            emptyHome = false,
            panelSourcesChanged = false,
            holds = SyncHolds(),
        )
        assertEquals(ReconcileDecision.AutoApply(ProfilePatch(theme = HomeTheme.HEARTH)), decision)
    }

    @Test fun overlappingOverrideAndLabelKeyConflictsStageAndResolveThreeChoices() {
        val remoteDoc = baseDoc.copy(
            base = baseDoc.base.copy(
                appearance = baseDoc.base.appearance.copy(theme = HomeTheme.GLADE),
                labels = mapOf("input:hdmi1" to "Apple TV", "input:hdmi2" to "HDMI 2"),
            ),
        )
        val currentOverride = ProfilePatch(
            theme = HomeTheme.HEARTH,
            railPosition = RailPosition.RIGHT,
            labels = mapOf("input:hdmi1" to "PS5", "input:hdmi2" to "Switch"),
        )
        val decision = ProfileSyncReconciler.decide(
            mode = ProfileSyncMode.AUTO,
            ledger = SyncLedger(appliedFingerprint = fp1, sourceIdentity = sourceId),
            currentDoc = baseDoc,
            currentOverride = currentOverride,
            remoteDoc = remoteDoc,
            remoteFingerprint = fp2,
            identity = identity,
            emptyHome = false,
            panelSourcesChanged = false,
            holds = SyncHolds(),
        )
        val staged = decision as ReconcileDecision.Stage
        assertEquals(StageReason.CONFLICTING_OVERRIDES, staged.reason)
        assertEquals(setOf(ProfileKey.THEME, ProfileKey.LABELS), staged.conflictingKeys)
        assertEquals(setOf("input:hdmi1"), staged.conflictingLabelKeys)

        val useRepo = ProfileSyncReconciler.resolveConflictChoice(
            choice = ConflictChoice.USE_REPO_VERSION,
            currentOverride = currentOverride,
            remoteDoc = remoteDoc,
            identity = identity,
            conflictingKeys = staged.conflictingKeys,
            conflictingLabelKeys = staged.conflictingLabelKeys,
            remoteFingerprint = fp2,
        )
        assertEquals(
            ConflictResolution.Apply(
                ProfilePatch(
                    railPosition = RailPosition.RIGHT,
                    labels = mapOf("input:hdmi2" to "Switch"),
                ),
            ),
            useRepo,
        )

        val keepMine = ProfileSyncReconciler.resolveConflictChoice(
            choice = ConflictChoice.KEEP_MY_CHANGES,
            currentOverride = currentOverride,
            remoteDoc = remoteDoc,
            identity = identity,
            conflictingKeys = staged.conflictingKeys,
            conflictingLabelKeys = staged.conflictingLabelKeys,
            remoteFingerprint = fp2,
        )
        assertEquals(ConflictResolution.Apply(currentOverride), keepMine)

        val notNow = ProfileSyncReconciler.resolveConflictChoice(
            choice = ConflictChoice.NOT_NOW,
            currentOverride = currentOverride,
            remoteDoc = remoteDoc,
            identity = identity,
            conflictingKeys = staged.conflictingKeys,
            remoteFingerprint = fp2,
        )
        assertEquals(ConflictResolution.Dismiss(fp2), notNow)
    }

    @Test fun stageGuardsCoverFirstSyncEmptyHomePanelSourcesAndReviewMode() {
        val ledger = SyncLedger(appliedFingerprint = fp1, sourceIdentity = sourceId)
        val remoteDoc = baseDoc.copy(base = baseDoc.base.copy(order = listOf("pkg:com.beta")))

        assertEquals(
            ReconcileDecision.Stage(StageReason.FIRST_SYNC, emptySet()),
            ProfileSyncReconciler.decide(
                mode = ProfileSyncMode.AUTO,
                ledger = SyncLedger(appliedFingerprint = null, sourceIdentity = sourceId),
                currentDoc = baseDoc,
                currentOverride = ProfilePatch.EMPTY,
                remoteDoc = remoteDoc,
                remoteFingerprint = fp2,
                identity = identity,
                emptyHome = false,
                panelSourcesChanged = false,
                holds = SyncHolds(),
            ),
        )

        assertEquals(
            ReconcileDecision.Stage(StageReason.EMPTY_HOME, emptySet()),
            ProfileSyncReconciler.decide(
                mode = ProfileSyncMode.AUTO,
                ledger = ledger,
                currentDoc = baseDoc,
                currentOverride = ProfilePatch.EMPTY,
                remoteDoc = remoteDoc,
                remoteFingerprint = fp2,
                identity = identity,
                emptyHome = true,
                panelSourcesChanged = false,
                holds = SyncHolds(),
            ),
        )

        assertEquals(
            ReconcileDecision.Stage(StageReason.PANEL_SOURCES_CHANGED, emptySet()),
            ProfileSyncReconciler.decide(
                mode = ProfileSyncMode.AUTO,
                ledger = ledger,
                currentDoc = baseDoc,
                currentOverride = ProfilePatch.EMPTY,
                remoteDoc = remoteDoc,
                remoteFingerprint = fp2,
                identity = identity,
                emptyHome = false,
                panelSourcesChanged = true,
                holds = SyncHolds(),
            ),
        )

        assertEquals(
            ReconcileDecision.Stage(StageReason.REVIEW_MODE, emptySet()),
            ProfileSyncReconciler.decide(
                mode = ProfileSyncMode.REVIEW,
                ledger = ledger,
                currentDoc = baseDoc,
                currentOverride = ProfilePatch.EMPTY,
                remoteDoc = remoteDoc,
                remoteFingerprint = fp2,
                identity = identity,
                emptyHome = false,
                panelSourcesChanged = false,
                holds = SyncHolds(),
            ),
        )
    }

    @Test fun dropKeysCoversAllTwelveKeysAndLabelFiltering() {
        val panel = HookPanel("agenda", "Agenda", PanelTemplate.AGENDA, "http://192.168.0.10:8080/agenda.json", 60)
        val full = ProfilePatch(
            order = listOf("pkg:com.a"),
            hidden = setOf("pkg:com.b"),
            shown = setOf("pkg:com.c"),
            labels = mapOf("k1" to "One", "k2" to "Two"),
            theme = HomeTheme.HEARTH,
            colorMode = HomeColorMode.LIGHT,
            layout = HomeLayout.LIST,
            railPosition = RailPosition.RIGHT,
            panelPlacement = PanelPlacement.RAIL,
            panels = listOf(panel),
            ambient = AmbientConfig(idleMinutes = 10, showClock = true, showPanels = false),
            newApps = NewAppsPolicy(NewAppVisibility.HIDE, NewAppVisibility.SHOW, NewAppPosition.START),
        )

        assertEquals(full, ProfileSyncReconciler.dropKeys(full, emptySet()))
        assertEquals(ProfilePatch.EMPTY, ProfileSyncReconciler.dropKeys(full, ProfileKey.entries.toSet()))

        val droppedOneLabel = ProfileSyncReconciler.dropKeys(full, setOf(ProfileKey.LABELS), setOf("k1"))
        assertEquals(mapOf("k2" to "Two"), droppedOneLabel.labels)

        val droppedAllLabelsByKey = ProfileSyncReconciler.dropKeys(full, setOf(ProfileKey.LABELS), setOf("k1", "k2"))
        assertNull(droppedAllLabelsByKey.labels)

        val droppedNullLabels = ProfileSyncReconciler.dropKeys(ProfilePatch(theme = HomeTheme.HEARTH), setOf(ProfileKey.LABELS), setOf("k1"))
        assertNull(droppedNullLabels.labels)
    }

    @Test fun panelSourcesChangedDetectsAdditionsAndUrlChangesOnly() {
        val p1 = HookPanel("agenda", "Agenda", PanelTemplate.AGENDA, "http://192.168.0.10:8080/agenda.json", 60)
        val p1Renamed = p1.copy(title = "Today", refreshSeconds = 120)
        val p1Moved = p1.copy(source = "http://192.168.0.11:8080/agenda.json")
        val p2 = HookPanel("chips", "Status", PanelTemplate.CHIPS, "http://192.168.0.10:8080/chips.json", 60)

        val none = HomeProfile()
        val one = HomeProfile(panels = listOf(p1))
        val oneRenamed = HomeProfile(panels = listOf(p1Renamed))
        val oneMoved = HomeProfile(panels = listOf(p1Moved))
        val two = HomeProfile(panels = listOf(p1, p2))

        assertFalse(ProfileSyncReconciler.panelSourcesChanged(none, none))
        assertTrue(ProfileSyncReconciler.panelSourcesChanged(none, one))
        assertFalse(ProfileSyncReconciler.panelSourcesChanged(one, none))
        assertFalse(ProfileSyncReconciler.panelSourcesChanged(one, oneRenamed))
        assertTrue(ProfileSyncReconciler.panelSourcesChanged(one, oneMoved))
        assertTrue(ProfileSyncReconciler.panelSourcesChanged(one, two))
    }

    @Test fun overlaySnippetJsonEmitsMatchedOverlayOrBasePatch() {
        assertNull(ProfileSyncReconciler.overlaySnippetJson(baseDoc, identity, ProfilePatch.EMPTY))

        val panel = HookPanel("agenda", "Agenda", PanelTemplate.AGENDA, "http://192.168.0.10:8080/agenda.json", 60)
        val fullPatch = ProfilePatch(
            order = listOf("pkg:com.beta", "pkg:com.alpha"),
            hidden = setOf("pkg:com.z", "pkg:com.a"),
            shown = setOf("pkg:com.s"),
            labels = mapOf("b" to "Two", "a" to "One"),
            theme = HomeTheme.HEARTH,
            colorMode = HomeColorMode.LIGHT,
            layout = HomeLayout.GRID,
            railPosition = RailPosition.RIGHT,
            panelPlacement = PanelPlacement.RAIL,
            panels = listOf(panel),
            ambient = AmbientConfig(idleMinutes = 15, showClock = true, showPanels = false),
            newApps = NewAppsPolicy(NewAppVisibility.HIDE, NewAppVisibility.SHOW, NewAppPosition.START),
        )

        val matchedJson = ProfileSyncReconciler.overlaySnippetJson(baseDoc, identity, ProfilePatch(theme = HomeTheme.HEARTH))!!
        assertEquals(
            """{"id":"office","match":{"tvName":"office","deviceCodename":"lushan"},"set":{"theme":"hearth","layout":"list"}}""",
            matchedJson,
        )

        val codenameOnlyDoc = baseDoc.copy(
            devices = listOf(
                DeviceOverlay("rca", DeviceMatch(deviceCodename = "keoneae"), ProfilePatch()),
            ),
        )
        val codenameJson = ProfileSyncReconciler.overlaySnippetJson(
            codenameOnlyDoc,
            DeviceIdentity(null, "keoneae"),
            ProfilePatch(colorMode = HomeColorMode.LIGHT),
        )!!
        assertEquals(
            """{"id":"rca","match":{"deviceCodename":"keoneae"},"set":{"colorMode":"light"}}""",
            codenameJson,
        )

        val nameOnlyJson = ProfileSyncReconciler.overlaySnippetJson(
            baseDoc,
            DeviceIdentity("bedroom", "other"),
            ProfilePatch(colorMode = HomeColorMode.LIGHT),
        )!!
        assertEquals(
            """{"id":"bedroom","match":{"tvName":"bedroom"},"set":{"theme":"filament","colorMode":"light"}}""",
            nameOnlyJson,
        )

        val baseJson = ProfileSyncReconciler.overlaySnippetJson(
            baseDoc,
            DeviceIdentity("kitchen", "other"),
            fullPatch,
        )!!
        assertTrue(baseJson.contains("\"order\":[\"pkg:com.beta\",\"pkg:com.alpha\"]"))
        assertTrue(baseJson.contains("\"hidden\":[\"pkg:com.a\",\"pkg:com.z\"]"))
        assertTrue(baseJson.contains("\"shown\":[\"pkg:com.s\"]"))
        assertTrue(baseJson.contains("\"labels\":{\"a\":\"One\",\"b\":\"Two\"}"))
        assertTrue(baseJson.contains("\"newApps\":{\"tv\":\"hide\",\"standard\":\"show\",\"position\":\"start\"}"))
        assertTrue(baseJson.contains("\"panels\":[{\"id\":\"agenda\""))
        assertTrue(baseJson.contains("\"ambient\":{\"idleMinutes\":15,\"showClock\":true,\"showPanels\":false}"))
        assertTrue(baseJson.contains("\"railPosition\":\"right\""))
        assertTrue(baseJson.contains("\"panelPlacement\":\"rail\""))
    }

    @Test fun keyLabelsSummariesAndReviewHeaderAreDeterministic() {
        val allSummary = ProfileSyncReconciler.summarizeKeys(ProfileKey.entries.toSet())
        assertEquals(
            "Order, Hidden apps, Shown apps, Labels, Theme, Mode, Layout, Rail, Panel placement, Panels, Screen rest, New apps",
            allSummary,
        )
        assertEquals("Order, Theme", ProfileSyncReconciler.summarizeKeys(setOf(ProfileKey.THEME, ProfileKey.ORDER)))

        val sameRevDoc = baseDoc.copy(base = baseDoc.base.copy(appearance = HomeAppearance(theme = HomeTheme.HEARTH)))
        val unchangedRevHeader = ProfileSyncReconciler.reviewHeader("GitHub", fp2, baseDoc, sameRevDoc, identity)
        assertEquals("Update from GitHub · blob 2222222", unchangedRevHeader[0])
        assertEquals("revision unchanged (file changed, blob 2222222)", unchangedRevHeader[1])
        assertTrue(unchangedRevHeader.any { it.contains("Profile: household") })

        val nextRevDoc = baseDoc.copy(meta = ProfileMeta(name = "household", revision = "2026-12-18.2"))
        val changedRevHeader = ProfileSyncReconciler.reviewHeader("GitLab", fp3, baseDoc, nextRevDoc, identity)
        assertEquals("Update from GitLab · blob 3333333", changedRevHeader[0])
        assertFalse(changedRevHeader.any { it.contains("revision unchanged") })

        val noMetaHeader = ProfileSyncReconciler.reviewHeader("URL", fp3, FleetDocument(), FleetDocument(), identity)
        assertEquals(listOf("Update from URL · blob 3333333"), noMetaHeader)
    }
}
