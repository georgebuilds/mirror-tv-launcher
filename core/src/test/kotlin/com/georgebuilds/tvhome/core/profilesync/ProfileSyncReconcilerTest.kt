package com.georgebuilds.tvhome.core.profilesync

import com.georgebuilds.tvhome.core.DeviceIdentity
import com.georgebuilds.tvhome.core.DeviceMatch
import com.georgebuilds.tvhome.core.DeviceOverlay
import com.georgebuilds.tvhome.core.FieldPatch
import com.georgebuilds.tvhome.core.FleetDocument
import com.georgebuilds.tvhome.core.HomeAppearance
import com.georgebuilds.tvhome.core.HomeColorMode
import com.georgebuilds.tvhome.core.HomeFont
import com.georgebuilds.tvhome.core.HomeLayout
import com.georgebuilds.tvhome.core.HomeProfile
import com.georgebuilds.tvhome.core.HomeSection
import com.georgebuilds.tvhome.core.HomeTheme
import com.georgebuilds.tvhome.core.HookPanel
import com.georgebuilds.tvhome.core.ItemConfig
import com.georgebuilds.tvhome.core.ItemPatch
import com.georgebuilds.tvhome.core.NewAppPosition
import com.georgebuilds.tvhome.core.NewAppVisibility
import com.georgebuilds.tvhome.core.NewAppsPolicy
import com.georgebuilds.tvhome.core.PanelPlacement
import com.georgebuilds.tvhome.core.PanelTemplate
import com.georgebuilds.tvhome.core.ProfileKey
import com.georgebuilds.tvhome.core.ProfileMeta
import com.georgebuilds.tvhome.core.ProfilePatch
import com.georgebuilds.tvhome.core.RailPosition
import com.georgebuilds.tvhome.core.ScheduleDay
import com.georgebuilds.tvhome.core.SchedulePatch
import com.georgebuilds.tvhome.core.ScheduleWindow
import com.georgebuilds.tvhome.core.ScreenRestPatch
import com.georgebuilds.tvhome.core.ThumbnailFit
import com.georgebuilds.tvhome.core.ThumbnailSpec
import com.georgebuilds.tvhome.core.TileCornerRadius
import com.georgebuilds.tvhome.core.TileShadow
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
        meta = ProfileMeta(name = "household", revision = "2026-12-19.1"),
        base = HomeProfile(
            order = listOf("pkg:com.alpha", "pkg:com.beta"),
            appearance = HomeAppearance(theme = HomeTheme.LUMEN, colorMode = HomeColorMode.DARK),
            items = mapOf(
                "input:hdmi1" to ItemConfig(label = "HDMI 1"),
                "input:hdmi2" to ItemConfig(label = "HDMI 2"),
            ),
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

    @Test fun sameAppliedAndDismissedFingerprintsAreNoop() {
        val remoteDoc = baseDoc.copy(base = baseDoc.base.copy(appearance = HomeAppearance(theme = HomeTheme.HEARTH)))
        val ledger = SyncLedger(appliedFingerprint = fp1, dismissedFingerprint = fp2, sourceIdentity = sourceId)
        assertEquals(
            ReconcileDecision.Noop,
            ProfileSyncReconciler.decide(
                ProfileSyncMode.AUTO, ledger, baseDoc, ProfilePatch.EMPTY, remoteDoc, fp1, identity, false, false, SyncHolds(),
            ),
        )
        assertEquals(
            ReconcileDecision.Noop,
            ProfileSyncReconciler.decide(
                ProfileSyncMode.AUTO, ledger, baseDoc, ProfilePatch(theme = HomeTheme.GLADE), remoteDoc, fp2, identity, false, false, SyncHolds(),
            ),
        )
        assertEquals(
            ReconcileDecision.Stage(StageReason.CONFLICTING_OVERRIDES, setOf(ProfileKey.THEME)),
            ProfileSyncReconciler.decide(
                ProfileSyncMode.AUTO, ledger, baseDoc, ProfilePatch(theme = HomeTheme.GLADE), remoteDoc, fp3, identity, false, false, SyncHolds(),
            ),
        )
    }

    @Test fun differentSourceIdentityAndHoldsWork() {
        val ledger = SyncLedger(appliedFingerprint = fp1, dismissedFingerprint = fp1, sourceIdentity = "other-source")
        assertEquals(
            ReconcileDecision.Stage(StageReason.FIRST_SYNC, emptySet()),
            ProfileSyncReconciler.decide(
                ProfileSyncMode.AUTO, ledger, baseDoc, ProfilePatch.EMPTY, baseDoc, fp1, identity, false, false, SyncHolds(), sourceId,
            ),
        )
        val sameLedger = SyncLedger(appliedFingerprint = fp1, sourceIdentity = sourceId)
        for (holds in listOf(
            SyncHolds(profileScreenResumed = true),
            SyncHolds(previewOpen = true),
            SyncHolds(phoneEditorListening = true),
            SyncHolds(homeMoveActive = true),
        )) {
            assertTrue(holds.any)
            assertEquals(
                ReconcileDecision.Defer,
                ProfileSyncReconciler.decide(
                    ProfileSyncMode.AUTO, sameLedger, baseDoc, ProfilePatch.EMPTY, baseDoc, fp2, identity, false, false, holds,
                ),
            )
        }
        assertFalse(SyncHolds().any)
    }

    @Test fun nonOverlappingItemSubfieldChangesAutoApplyAndPrune() {
        val thumb = ThumbnailSpec("assets/jf.webp")
        val remoteDoc = baseDoc.copy(
            base = baseDoc.base.copy(
                order = listOf("pkg:com.beta", "pkg:com.alpha"),
                appearance = baseDoc.base.appearance.copy(colorMode = HomeColorMode.LIGHT),
                items = mapOf(
                    "input:hdmi1" to ItemConfig(label = "HDMI 1", thumbnail = thumb),
                    "input:hdmi2" to ItemConfig(label = "HDMI 2"),
                ),
            ),
        )
        // Local override changed hdmi1 label only; remote added hdmi1 thumbnail only -> disjoint subfields -> AutoApply!
        val currentOverride = ProfilePatch(
            theme = HomeTheme.HEARTH,
            colorMode = HomeColorMode.LIGHT,
            items = mapOf(
                "input:hdmi1" to ItemPatch(label = FieldPatch.Set("Desk Mac")),
                "input:hdmi2" to ItemPatch(label = FieldPatch.Set("Switch")),
            ),
        )
        val decision = ProfileSyncReconciler.decide(
            ProfileSyncMode.AUTO,
            SyncLedger(appliedFingerprint = fp1, sourceIdentity = sourceId),
            baseDoc,
            currentOverride,
            remoteDoc,
            fp2,
            identity,
            emptyHome = false,
            panelSourcesChanged = false,
            holds = SyncHolds(),
        )
        assertEquals(
            ReconcileDecision.AutoApply(
                ProfilePatch(
                    theme = HomeTheme.HEARTH,
                    items = mapOf(
                        "input:hdmi1" to ItemPatch(label = FieldPatch.Set("Desk Mac")),
                        "input:hdmi2" to ItemPatch(label = FieldPatch.Set("Switch")),
                    ),
                ),
            ),
            decision,
        )

        // Item change with null override items also auto-applies.
        assertEquals(
            ReconcileDecision.AutoApply(ProfilePatch(theme = HomeTheme.HEARTH)),
            ProfileSyncReconciler.decide(
                ProfileSyncMode.AUTO,
                SyncLedger(appliedFingerprint = fp1, sourceIdentity = sourceId),
                baseDoc,
                ProfilePatch(theme = HomeTheme.HEARTH),
                remoteDoc,
                fp2,
                identity,
                emptyHome = false,
                panelSourcesChanged = false,
                holds = SyncHolds(),
            ),
        )
    }

    @Test fun overlappingItemSubfieldConflictsStageAndResolveThreeChoices() {
        val thumbA = ThumbnailSpec("assets/a.webp")
        val thumbB = ThumbnailSpec("assets/b.webp")
        val remoteDoc = baseDoc.copy(
            base = baseDoc.base.copy(
                appearance = baseDoc.base.appearance.copy(theme = HomeTheme.GLADE),
                items = mapOf(
                    "input:hdmi1" to ItemConfig(label = "Apple TV"),
                    "input:hdmi2" to ItemConfig(label = "HDMI 2", thumbnail = thumbA, showLabel = false),
                ),
            ),
        )
        val currentOverride = ProfilePatch(
            theme = HomeTheme.HEARTH,
            railPosition = RailPosition.RIGHT,
            items = mapOf(
                "input:hdmi1" to ItemPatch(label = FieldPatch.Set("PS5")),
                "input:hdmi2" to ItemPatch(thumbnail = FieldPatch.Set(thumbB)),
                "pkg:com.alpha" to ItemPatch(showLabel = FieldPatch.Set(false)),
            ),
        )
        val staged = ProfileSyncReconciler.decide(
            ProfileSyncMode.AUTO,
            SyncLedger(appliedFingerprint = fp1, sourceIdentity = sourceId),
            baseDoc,
            currentOverride,
            remoteDoc,
            fp2,
            identity,
            emptyHome = false,
            panelSourcesChanged = false,
            holds = SyncHolds(),
        ) as ReconcileDecision.Stage
        assertEquals(StageReason.CONFLICTING_OVERRIDES, staged.reason)
        assertEquals(setOf(ProfileKey.THEME, ProfileKey.ITEMS), staged.conflictingKeys)
        assertEquals(setOf("input:hdmi1", "input:hdmi2"), staged.conflictingItemKeys)

        // Also verify showLabel conflict branch and null before/after item conflict branches directly.
        val showLabelConflict = ProfileSyncReconciler.decide(
            ProfileSyncMode.AUTO,
            SyncLedger(appliedFingerprint = fp1, sourceIdentity = sourceId),
            baseDoc,
            ProfilePatch(items = mapOf("input:hdmi2" to ItemPatch(showLabel = FieldPatch.Set(true)))),
            remoteDoc,
            fp2,
            identity,
            false,
            false,
            SyncHolds(),
        ) as ReconcileDecision.Stage
        assertEquals(setOf("input:hdmi2"), showLabelConflict.conflictingItemKeys)

        val remoteRemovedItem = baseDoc.copy(
            base = baseDoc.base.copy(
                items = mapOf("pkg:com.new" to ItemConfig(label = "New", thumbnail = thumbA, showLabel = false)),
            ),
        )
        val addedAndRemovedConflict = ProfileSyncReconciler.decide(
            ProfileSyncMode.AUTO,
            SyncLedger(appliedFingerprint = fp1, sourceIdentity = sourceId),
            baseDoc,
            ProfilePatch(
                items = mapOf(
                    "input:hdmi1" to ItemPatch(label = FieldPatch.Set("Mine")),
                    "pkg:com.new" to ItemPatch(thumbnail = FieldPatch.Set(thumbB)),
                ),
            ),
            remoteRemovedItem,
            fp2,
            identity,
            false,
            false,
            SyncHolds(),
        ) as ReconcileDecision.Stage
        assertEquals(setOf("input:hdmi1", "pkg:com.new"), addedAndRemovedConflict.conflictingItemKeys)

        // Remote adds thumbnail-only item while local only sets label (before==null, after.label==null -> no conflict),
        // and remote deletes item that had thumbnail while local overrides thumbnail (after==null -> conflict).
        val baseWithThumb = baseDoc.copy(
            base = baseDoc.base.copy(
                items = mapOf("input:hdmi1" to ItemConfig(thumbnail = thumbA)),
            ),
        )
        val remoteDroppedThumb = baseDoc.copy(
            base = baseDoc.base.copy(
                items = mapOf("pkg:com.brandnew" to ItemConfig(thumbnail = thumbA)),
            ),
        )
        val mixedThumbAndNew = ProfileSyncReconciler.decide(
            ProfileSyncMode.AUTO,
            SyncLedger(appliedFingerprint = fp1, sourceIdentity = sourceId),
            baseWithThumb,
            ProfilePatch(
                items = mapOf(
                    "pkg:com.brandnew" to ItemPatch(label = FieldPatch.Set("Brand New")),
                    "pkg:com.untouched" to ItemPatch(thumbnail = FieldPatch.Set(thumbB)),
                    "input:hdmi1" to ItemPatch(thumbnail = FieldPatch.Set(thumbB)),
                ),
            ),
            remoteDroppedThumb,
            fp2,
            identity,
            false,
            false,
            SyncHolds(),
        ) as ReconcileDecision.Stage
        assertEquals(setOf("input:hdmi1"), mixedThumbAndNew.conflictingItemKeys)

        val useRepo = ProfileSyncReconciler.resolveConflictChoice(
            ConflictChoice.USE_REPO_VERSION,
            currentOverride,
            remoteDoc,
            identity,
            staged.conflictingKeys,
            staged.conflictingItemKeys,
            fp2,
        )
        assertEquals(
            ConflictResolution.Apply(
                ProfilePatch(
                    railPosition = RailPosition.RIGHT,
                    items = mapOf("pkg:com.alpha" to ItemPatch(showLabel = FieldPatch.Set(false))),
                ),
            ),
            useRepo,
        )

        val keepMine = ProfileSyncReconciler.resolveConflictChoice(
            ConflictChoice.KEEP_MY_CHANGES,
            currentOverride,
            remoteDoc,
            identity,
            staged.conflictingKeys,
            staged.conflictingItemKeys,
            fp2,
        )
        assertEquals(ConflictResolution.Apply(currentOverride), keepMine)

        val notNow = ProfileSyncReconciler.resolveConflictChoice(
            ConflictChoice.NOT_NOW,
            currentOverride,
            remoteDoc,
            identity,
            staged.conflictingKeys,
            remoteFingerprint = fp2,
        )
        assertEquals(ConflictResolution.Dismiss(fp2), notNow)
    }

    @Test fun stageGuardsCoverAllStageReasonsIncludingThumbnailSources() {
        val ledger = SyncLedger(appliedFingerprint = fp1, sourceIdentity = sourceId)
        val remoteDoc = baseDoc.copy(base = baseDoc.base.copy(order = listOf("pkg:com.beta")))

        assertEquals(
            ReconcileDecision.Stage(StageReason.FIRST_SYNC, emptySet()),
            ProfileSyncReconciler.decide(ProfileSyncMode.AUTO, SyncLedger(sourceIdentity = sourceId), baseDoc, ProfilePatch.EMPTY, remoteDoc, fp2, identity, false, false, SyncHolds()),
        )
        assertEquals(
            ReconcileDecision.Stage(StageReason.EMPTY_HOME, emptySet()),
            ProfileSyncReconciler.decide(ProfileSyncMode.AUTO, ledger, baseDoc, ProfilePatch.EMPTY, remoteDoc, fp2, identity, true, false, SyncHolds()),
        )
        assertEquals(
            ReconcileDecision.Stage(StageReason.PANEL_SOURCES_CHANGED, emptySet()),
            ProfileSyncReconciler.decide(ProfileSyncMode.AUTO, ledger, baseDoc, ProfilePatch.EMPTY, remoteDoc, fp2, identity, false, true, SyncHolds()),
        )
        assertEquals(
            ReconcileDecision.Stage(StageReason.THUMBNAIL_SOURCES_CHANGED, emptySet()),
            ProfileSyncReconciler.decide(ProfileSyncMode.AUTO, ledger, baseDoc, ProfilePatch.EMPTY, remoteDoc, fp2, identity, false, false, SyncHolds(), thumbnailSourcesChanged = true),
        )
        assertEquals(
            ReconcileDecision.Stage(StageReason.REVIEW_MODE, emptySet()),
            ProfileSyncReconciler.decide(ProfileSyncMode.REVIEW, ledger, baseDoc, ProfilePatch.EMPTY, remoteDoc, fp2, identity, false, false, SyncHolds()),
        )
    }

    @Test fun dropKeysCoversAllProfileKeysAndItemFiltering() {
        val panel = HookPanel("agenda", "Agenda", PanelTemplate.AGENDA, "http://192.168.0.10:8080/agenda.json", 60)
        val section = HomeSection("watch", "Watch", listOf("pkg:com.a"))
        val window = ScheduleWindow("day", ScheduleDay.ALL, 420, 1080, SchedulePatch(colorMode = HomeColorMode.LIGHT))
        val full = ProfilePatch(
            sections = listOf(section),
            startFocus = FieldPatch.Set("section:watch"),
            hidden = setOf("pkg:com.b"),
            shown = setOf("pkg:com.c"),
            items = mapOf("k1" to ItemPatch(label = FieldPatch.Set("One")), "k2" to ItemPatch(label = FieldPatch.Set("Two"))),
            theme = HomeTheme.HEARTH,
            colorMode = HomeColorMode.LIGHT,
            layout = HomeLayout.LIST,
            railPosition = RailPosition.RIGHT,
            panelPlacement = PanelPlacement.RAIL,
            font = HomeFont.ATKINSON,
            tileRadius = TileCornerRadius.SOFT,
            tileShadow = TileShadow.MEDIUM,
            tileLabels = false,
            panels = listOf(panel),
            screenRest = ScreenRestPatch(idleMinutes = 10, showClock = true, showPanels = false),
            schedule = listOf(window),
            newApps = NewAppsPolicy(NewAppVisibility.HIDE, NewAppVisibility.SHOW, NewAppPosition.START),
        )

        assertEquals(full, ProfileSyncReconciler.dropKeys(full, emptySet()))
        assertEquals(ProfilePatch.EMPTY, ProfileSyncReconciler.dropKeys(full, ProfileKey.entries.toSet()))
        assertEquals(ProfilePatch.EMPTY, ProfileSyncReconciler.dropKeys(ProfilePatch(order = listOf("pkg:com.a")), setOf(ProfileKey.ORDER)))
        assertEquals(ProfilePatch(order = listOf("pkg:com.a")), ProfileSyncReconciler.dropKeys(ProfilePatch(order = listOf("pkg:com.a")), setOf(ProfileKey.THEME)))

        val droppedOne = ProfileSyncReconciler.dropKeys(full, setOf(ProfileKey.ITEMS), setOf("k1"))
        assertEquals(mapOf("k2" to ItemPatch(label = FieldPatch.Set("Two"))), droppedOne.items)
        assertNull(ProfileSyncReconciler.dropKeys(full, setOf(ProfileKey.ITEMS), setOf("k1", "k2")).items)
        assertNull(ProfileSyncReconciler.dropKeys(ProfilePatch(theme = HomeTheme.HEARTH), setOf(ProfileKey.ITEMS), setOf("k1")).items)
    }

    @Test fun panelAndThumbnailSourcesChangedDetectAdditionsAndLanUrlChangesOnly() {
        val p1 = HookPanel("agenda", "Agenda", PanelTemplate.AGENDA, "http://192.168.0.10:8080/agenda.json", 60)
        val p1Renamed = p1.copy(title = "Today", refreshSeconds = 120)
        val p1Moved = p1.copy(source = "http://192.168.0.11:8080/agenda.json")
        val p2 = HookPanel("chips", "Status", PanelTemplate.CHIPS, "http://192.168.0.10:8080/chips.json", 60)

        assertFalse(ProfileSyncReconciler.panelSourcesChanged(HomeProfile(), HomeProfile()))
        assertTrue(ProfileSyncReconciler.panelSourcesChanged(HomeProfile(), HomeProfile(panels = listOf(p1))))
        assertFalse(ProfileSyncReconciler.panelSourcesChanged(HomeProfile(panels = listOf(p1)), HomeProfile()))
        assertFalse(ProfileSyncReconciler.panelSourcesChanged(HomeProfile(panels = listOf(p1)), HomeProfile(panels = listOf(p1Renamed))))
        assertTrue(ProfileSyncReconciler.panelSourcesChanged(HomeProfile(panels = listOf(p1)), HomeProfile(panels = listOf(p1Moved))))
        assertTrue(ProfileSyncReconciler.panelSourcesChanged(HomeProfile(panels = listOf(p1)), HomeProfile(panels = listOf(p1, p2))))

        val repoThumb = HomeProfile(items = mapOf("pkg:com.a" to ItemConfig(thumbnail = ThumbnailSpec("assets/a.webp"))))
        val lanThumb1 = HomeProfile(items = mapOf("pkg:com.a" to ItemConfig(thumbnail = ThumbnailSpec("http://192.168.0.10:8080/a.webp"))))
        val lanThumb2 = HomeProfile(items = mapOf("pkg:com.a" to ItemConfig(thumbnail = ThumbnailSpec("http://192.168.0.11:8080/a.webp"))))
        assertFalse(ProfileSyncReconciler.thumbnailSourcesChanged(HomeProfile(), repoThumb))
        assertTrue(ProfileSyncReconciler.thumbnailSourcesChanged(repoThumb, lanThumb1))
        assertTrue(ProfileSyncReconciler.thumbnailSourcesChanged(HomeProfile(), lanThumb1))
        assertFalse(ProfileSyncReconciler.thumbnailSourcesChanged(lanThumb1, lanThumb1))
        assertTrue(ProfileSyncReconciler.thumbnailSourcesChanged(lanThumb1, lanThumb2))
        assertFalse(ProfileSyncReconciler.thumbnailSourcesChanged(lanThumb1, HomeProfile()))
    }

    @Test fun overlaySnippetJsonEmitsUnifiedGroupedV1Json() {
        assertNull(ProfileSyncReconciler.overlaySnippetJson(baseDoc, identity, ProfilePatch.EMPTY))

        val panel = HookPanel("agenda", "Agenda", PanelTemplate.AGENDA, "http://192.168.0.10:8080/agenda.json", 60)
        val section = HomeSection("watch", "Watch", listOf("pkg:com.beta"), showLabels = false)
        val sectionDefault = HomeSection("more-apps", "Apps", listOf("pkg:com.alpha"))
        val windowAll = ScheduleWindow(
            "day",
            ScheduleDay.ALL,
            420,
            1080,
            SchedulePatch(theme = HomeTheme.GLADE, colorMode = HomeColorMode.LIGHT, screenRest = ScreenRestPatch(idleMinutes = 5, showClock = false, showPanels = false)),
        )
        val windowWeekdays = ScheduleWindow(
            "work",
            setOf(ScheduleDay.MON, ScheduleDay.FRI),
            540,
            1020,
            SchedulePatch(colorMode = HomeColorMode.DARK),
        )
        val matchedJson = ProfileSyncReconciler.overlaySnippetJson(baseDoc, identity, ProfilePatch(theme = HomeTheme.HEARTH))!!
        assertEquals(
            """{"id":"office","match":{"tvName":"office","deviceCodename":"lushan"},"set":{"appearance":{"theme":"hearth","layout":"list"}}}""",
            matchedJson,
        )

        val codenameOnlyDoc = baseDoc.copy(
            devices = listOf(DeviceOverlay("rca", DeviceMatch(deviceCodename = "keoneae"), ProfilePatch())),
        )
        assertEquals(
            """{"id":"rca","match":{"deviceCodename":"keoneae"},"set":{"appearance":{"colorMode":"light"}}}""",
            ProfileSyncReconciler.overlaySnippetJson(codenameOnlyDoc, DeviceIdentity(null, "keoneae"), ProfilePatch(colorMode = HomeColorMode.LIGHT)),
        )
        assertEquals(
            """{"id":"bedroom","match":{"tvName":"bedroom"},"set":{"appearance":{"theme":"filament","colorMode":"light"}}}""",
            ProfileSyncReconciler.overlaySnippetJson(baseDoc, DeviceIdentity("bedroom", "other"), ProfilePatch(colorMode = HomeColorMode.LIGHT)),
        )

        val fullPatch = ProfilePatch(
            sections = listOf(section, sectionDefault),
            startFocus = FieldPatch.Set("section:watch"),
            hidden = setOf("pkg:com.z", "pkg:com.a"),
            shown = setOf("pkg:com.s"),
            items = mapOf(
                "a" to ItemPatch(label = FieldPatch.Set("One"), thumbnail = FieldPatch.Set(ThumbnailSpec("assets/a.webp")), showLabel = FieldPatch.Set(false)),
                "b" to ItemPatch(
                    label = FieldPatch.Clear,
                    thumbnail = FieldPatch.Set(ThumbnailSpec("assets/b.png", ThumbnailFit.CONTAIN, "#141414")),
                    showLabel = FieldPatch.Clear,
                ),
                "c" to ItemPatch(thumbnail = FieldPatch.Clear),
                "d" to ItemPatch.CLEAR_ALL,
            ),
            theme = HomeTheme.HEARTH,
            colorMode = HomeColorMode.LIGHT,
            layout = HomeLayout.GRID,
            railPosition = RailPosition.RIGHT,
            panelPlacement = PanelPlacement.RAIL,
            font = HomeFont.ATKINSON,
            tileRadius = TileCornerRadius.SOFT,
            tileShadow = TileShadow.MEDIUM,
            tileLabels = false,
            panels = listOf(panel),
            screenRest = ScreenRestPatch(idleMinutes = 15, showClock = true, showPanels = false),
            schedule = listOf(windowAll, windowWeekdays),
            newApps = NewAppsPolicy(NewAppVisibility.HIDE, NewAppVisibility.SHOW, NewAppPosition.START),
        )
        val baseJson = ProfileSyncReconciler.overlaySnippetJson(baseDoc, DeviceIdentity("kitchen", "other"), fullPatch)!!
        assertTrue(baseJson.contains("\"home\":{\"sections\":[{\"id\":\"watch\",\"title\":\"Watch\",\"showLabels\":false"))
        assertTrue(baseJson.contains("\"startFocus\":\"section:watch\""))
        assertTrue(baseJson.contains("\"hidden\":[\"pkg:com.a\",\"pkg:com.z\"]"))
        assertTrue(baseJson.contains("\"shown\":[\"pkg:com.s\"]"))
        assertTrue(baseJson.contains("\"newApps\":{\"tv\":\"hide\",\"standard\":\"show\",\"position\":\"start\"}"))
        assertTrue(baseJson.contains("\"items\":{\"a\":{\"label\":\"One\",\"thumbnail\":\"assets/a.webp\",\"showLabel\":false}"))
        assertTrue(baseJson.contains("\"b\":{\"label\":null,\"thumbnail\":{\"source\":\"assets/b.png\",\"fit\":\"contain\",\"background\":\"#141414\"},\"showLabel\":null}"))
        assertTrue(baseJson.contains("\"c\":{\"thumbnail\":null}"))
        assertTrue(baseJson.contains("\"d\":null"))
        assertTrue(baseJson.contains("\"font\":\"atkinson\",\"tiles\":{\"radius\":\"soft\",\"shadow\":\"medium\",\"showLabels\":false}"))
        assertTrue(baseJson.contains("\"screenRest\":{\"idleMinutes\":15,\"showClock\":true,\"showPanels\":false}"))
        assertTrue(baseJson.contains("\"schedule\":[{\"id\":\"day\""))
        assertTrue(baseJson.contains("\"days\":[\"mon\",\"fri\"]"))

        // Order + Clear startFocus + thumbnail without background + empty screenRest + partial schedule edge cases.
        val partialSched = listOf(
            ScheduleWindow("s1", ScheduleDay.ALL, 60, 120, SchedulePatch(theme = HomeTheme.GLADE, screenRest = ScreenRestPatch(idleMinutes = 5))),
            ScheduleWindow("s2", ScheduleDay.ALL, 120, 180, SchedulePatch(screenRest = ScreenRestPatch(showClock = false))),
            ScheduleWindow("s3", ScheduleDay.ALL, 180, 240, SchedulePatch(screenRest = ScreenRestPatch(showPanels = false))),
            ScheduleWindow("s4", ScheduleDay.ALL, 240, 300, SchedulePatch(theme = HomeTheme.HEARTH, screenRest = ScreenRestPatch())),
        )
        val flatPatch = ProfilePatch(
            order = listOf("pkg:com.a"),
            startFocus = FieldPatch.Clear,
            items = mapOf(
                "x" to ItemPatch(thumbnail = FieldPatch.Set(ThumbnailSpec("assets/x.png", ThumbnailFit.CONTAIN))),
                "y" to ItemPatch(label = FieldPatch.Set("Only Label")),
            ),
            screenRest = ScreenRestPatch(idleMinutes = 5),
            schedule = partialSched,
        )
        val flatJson = ProfileSyncReconciler.overlaySnippetJson(baseDoc, DeviceIdentity("kitchen", "other"), flatPatch)!!
        assertTrue(flatJson.contains("\"order\":[\"pkg:com.a\"],\"startFocus\":null"))
        assertTrue(flatJson.contains("\"thumbnail\":{\"source\":\"assets/x.png\",\"fit\":\"contain\"}"))
        assertTrue(flatJson.contains("\"screenRest\":{\"idleMinutes\":5}"))

        val emptyItemsAndRest = ProfilePatch(
            theme = HomeTheme.GLADE,
            items = emptyMap(),
            screenRest = ScreenRestPatch(),
        )
        val minimalJson = ProfileSyncReconciler.overlaySnippetJson(baseDoc, DeviceIdentity("kitchen", "other"), emptyItemsAndRest)!!
        assertFalse(minimalJson.contains("\"items\""))
        assertFalse(minimalJson.contains("\"screenRest\""))

        val partialClockOnly = ProfilePatch(screenRest = ScreenRestPatch(showClock = false))
        assertTrue(ProfileSyncReconciler.overlaySnippetJson(baseDoc, DeviceIdentity("kitchen", "other"), partialClockOnly)!!.contains("\"showClock\":false"))
        val partialPanelsOnly = ProfilePatch(screenRest = ScreenRestPatch(showPanels = false))
        assertTrue(ProfileSyncReconciler.overlaySnippetJson(baseDoc, DeviceIdentity("kitchen", "other"), partialPanelsOnly)!!.contains("\"showPanels\":false"))
    }

    @Test fun keyLabelsSummariesAndReviewHeaderAreDeterministic() {
        val allSummary = ProfileSyncReconciler.summarizeKeys(ProfileKey.entries.toSet())
        assertEquals(
            "Order, Sections, Start focus, Header, Hidden apps, Shown apps, New apps, Item details, Theme, Mode, Layout, Rail, Panel placement, Font, Tile corners, Tile shadow, Tile labels, Wallpaper, Card opacity, Panels, Screen rest, Schedule",
            allSummary,
        )
        assertEquals("Order, Theme", ProfileSyncReconciler.summarizeKeys(setOf(ProfileKey.THEME, ProfileKey.ORDER)))

        val sameRevDoc = baseDoc.copy(base = baseDoc.base.copy(appearance = HomeAppearance(theme = HomeTheme.HEARTH)))
        val unchangedRevHeader = ProfileSyncReconciler.reviewHeader("GitHub", fp2, baseDoc, sameRevDoc, identity)
        assertEquals("Update from GitHub · blob 2222222", unchangedRevHeader[0])
        assertEquals("revision unchanged (file changed, blob 2222222)", unchangedRevHeader[1])
        assertTrue(unchangedRevHeader.any { it.contains("Profile: household") })

        val nextRevDoc = baseDoc.copy(meta = ProfileMeta(name = "household", revision = "2026-12-19.2"))
        val changedRevHeader = ProfileSyncReconciler.reviewHeader("GitLab", fp3, baseDoc, nextRevDoc, identity)
        assertEquals("Update from GitLab · blob 3333333", changedRevHeader[0])
        assertFalse(changedRevHeader.any { it.contains("revision unchanged") })

        val noMetaHeader = ProfileSyncReconciler.reviewHeader("URL", fp3, FleetDocument(), FleetDocument(), identity)
        assertEquals(listOf("Update from URL · blob 3333333"), noMetaHeader)
    }

    @Test fun orderAndSectionsCrossKeyConflictsStageInBothDirections() {
        val ledger = SyncLedger(appliedFingerprint = fp1, sourceIdentity = sourceId)
        val watchSection = HomeSection("watch", "Watch", listOf("pkg:com.alpha", "pkg:com.beta"))
        val moviesSection = HomeSection("movies", "Movies", listOf("pkg:com.beta"))

        // Direction 1: current has empty order and empty sections; local override sets flat order;
        // remote introduces sections (only ProfileKey.SECTIONS is in remoteChanged).
        val emptyDoc = FleetDocument(base = HomeProfile())
        val remoteWithSections = FleetDocument(base = HomeProfile(sections = listOf(watchSection)))
        val localOrderOverride = ProfilePatch(order = listOf("pkg:com.beta", "pkg:com.alpha"))
        val dir1 = ProfileSyncReconciler.decide(
            mode = ProfileSyncMode.AUTO,
            ledger = ledger,
            currentDoc = emptyDoc,
            currentOverride = localOrderOverride,
            remoteDoc = remoteWithSections,
            remoteFingerprint = fp2,
            identity = identity,
            emptyHome = false,
            panelSourcesChanged = false,
            holds = SyncHolds(),
        )
        assertEquals(
            ReconcileDecision.Stage(StageReason.CONFLICTING_OVERRIDES, setOf(ProfileKey.ORDER, ProfileKey.SECTIONS)),
            dir1,
        )
        val dir1UseRepo = ProfileSyncReconciler.resolveConflictChoice(
            choice = ConflictChoice.USE_REPO_VERSION,
            currentOverride = localOrderOverride,
            remoteDoc = remoteWithSections,
            identity = identity,
            conflictingKeys = (dir1 as ReconcileDecision.Stage).conflictingKeys,
            remoteFingerprint = fp2,
        )
        assertEquals(ConflictResolution.Apply(ProfilePatch.EMPTY), dir1UseRepo)

        // Direction 2: current has flat order; local override sets sections; remote updates flat order
        // (only ProfileKey.ORDER is in remoteChanged).
        val remoteReorderedFlat = baseDoc.copy(base = baseDoc.base.copy(order = listOf("pkg:com.beta", "pkg:com.alpha")))
        val localSectionsOverride = ProfilePatch(sections = listOf(moviesSection))
        val dir2 = ProfileSyncReconciler.decide(
            mode = ProfileSyncMode.AUTO,
            ledger = ledger,
            currentDoc = baseDoc,
            currentOverride = localSectionsOverride,
            remoteDoc = remoteReorderedFlat,
            remoteFingerprint = fp2,
            identity = identity,
            emptyHome = false,
            panelSourcesChanged = false,
            holds = SyncHolds(),
        )
        assertEquals(
            ReconcileDecision.Stage(StageReason.CONFLICTING_OVERRIDES, setOf(ProfileKey.ORDER, ProfileKey.SECTIONS)),
            dir2,
        )
        val dir2UseRepo = ProfileSyncReconciler.resolveConflictChoice(
            choice = ConflictChoice.USE_REPO_VERSION,
            currentOverride = localSectionsOverride,
            remoteDoc = remoteReorderedFlat,
            identity = identity,
            conflictingKeys = (dir2 as ReconcileDecision.Stage).conflictingKeys,
            remoteFingerprint = fp2,
        )
        assertEquals(ConflictResolution.Apply(ProfilePatch.EMPTY), dir2UseRepo)

        // Non-conflicting remote sections update with no local order/sections override auto-applies cleanly.
        val sectionsAutoApply = ProfileSyncReconciler.decide(
            mode = ProfileSyncMode.AUTO,
            ledger = ledger,
            currentDoc = emptyDoc,
            currentOverride = ProfilePatch(theme = HomeTheme.HEARTH),
            remoteDoc = remoteWithSections,
            remoteFingerprint = fp2,
            identity = identity,
            emptyHome = false,
            panelSourcesChanged = false,
            holds = SyncHolds(),
        )
        assertEquals(ReconcileDecision.AutoApply(ProfilePatch(theme = HomeTheme.HEARTH)), sectionsAutoApply)
    }
}
