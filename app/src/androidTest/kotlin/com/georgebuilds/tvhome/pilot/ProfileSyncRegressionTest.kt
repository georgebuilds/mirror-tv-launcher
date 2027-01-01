package com.georgebuilds.tvhome.pilot

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import com.georgebuilds.tvhome.core.AppKind
import com.georgebuilds.tvhome.core.FleetProfile
import com.georgebuilds.tvhome.core.HomeAppearance
import com.georgebuilds.tvhome.core.HomeColorMode
import com.georgebuilds.tvhome.core.HomeLayout
import com.georgebuilds.tvhome.core.HomeTheme
import com.georgebuilds.tvhome.core.ProfileKey
import com.georgebuilds.tvhome.core.ProfilePatch
import com.georgebuilds.tvhome.core.profilesync.ConflictChoice
import com.georgebuilds.tvhome.core.profilesync.GitBlob
import com.georgebuilds.tvhome.core.profilesync.GitHubSource
import com.georgebuilds.tvhome.core.profilesync.HttpAuth
import com.georgebuilds.tvhome.core.profilesync.HttpSource
import com.georgebuilds.tvhome.core.profilesync.ProfileSyncReconciler
import com.georgebuilds.tvhome.core.profilesync.StageReason
import com.georgebuilds.tvhome.core.profilesync.SyncSecret
import com.georgebuilds.tvhome.core.profilesync.Validators
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class ProfileSyncRegressionTest {
    private val baseContext get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val appA = "example.tv/example.tv.Alpha"
    private val appB = "example.tv/example.tv.Beta"

    private fun fakeCatalog(): List<Target> = listOf(
        Target(appA, "Alpha", Intent(), null, null, TargetKind.APP, AppKind.LEANBACK, "example.tv"),
        Target(appB, "Beta", Intent(), null, null, TargetKind.APP, AppKind.LEANBACK, "example.tv"),
    )

    private class LoopbackProfileServer : AutoCloseable {
        private val socket = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        private val running = AtomicBoolean(true)
        val statusCode = AtomicInteger(200)
        val body = AtomicReference("{}")
        val etag = AtomicReference<String?>(null)
        val requests = AtomicInteger(0)

        val url: String get() = "http://127.0.0.1:${socket.localPort}/fleet.json"

        private val thread = Thread {
            while (running.get()) {
                val client = try {
                    socket.accept()
                } catch (_: Exception) {
                    break
                }
                client.use { conn ->
                    conn.soTimeout = 5_000
                    val reader = BufferedReader(InputStreamReader(conn.getInputStream(), Charsets.ISO_8859_1))
                    var ifNoneMatch: String? = null
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                        if (line.startsWith("If-None-Match:", ignoreCase = true)) {
                            ifNoneMatch = line.substringAfter(':').trim()
                        }
                    }
                    requests.incrementAndGet()
                    val currentEtag = etag.get()
                    val code = statusCode.get()
                    val out = conn.getOutputStream()
                    if (code == 200 && currentEtag != null && ifNoneMatch == currentEtag) {
                        val head = "HTTP/1.1 304 Not Modified\r\nETag: $currentEtag\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                        out.write(head.toByteArray(Charsets.ISO_8859_1))
                    } else {
                        val bytes = body.get().toByteArray(Charsets.UTF_8)
                        val headers = buildString {
                            append("HTTP/1.1 $code OK\r\n")
                            append("Content-Type: application/json\r\n")
                            if (currentEtag != null && code == 200) append("ETag: $currentEtag\r\n")
                            append("Content-Length: ${bytes.size}\r\n")
                            append("Connection: close\r\n\r\n")
                        }
                        out.write(headers.toByteArray(Charsets.ISO_8859_1))
                        out.write(bytes)
                    }
                    out.flush()
                }
            }
        }.apply {
            isDaemon = true
            start()
        }

        override fun close() {
            running.set(false)
            runCatching { socket.close() }
            thread.join(2_000)
        }
    }

    private data class Harness(
        val context: Context,
        val configStore: ProfileSyncConfigStore,
        val secretBox: SecretBox,
        val identityPrefs: DeviceIdentityPrefs,
        val layoutStore: LayoutStore,
        val coordinator: ProfileSyncCoordinator,
        val clock: AtomicReference<Long>,
        val autoAppliedProviders: MutableList<String>,
        val cleanup: () -> Unit,
    )

    private fun withHarness(
        tvName: String? = "office",
        codename: String = "lushan",
        hasLocalNetworkPermission: () -> Boolean = { true },
        catalogReader: () -> List<Target> = { fakeCatalog() },
        block: (Harness, LoopbackProfileServer) -> Unit,
    ) {
        val id = UUID.randomUUID().toString()
        val syncPrefsName = "test-sync-$id"
        val layoutPrefsName = "test-layout-$id"
        val setupPrefsName = "test-setup-$id"
        val syncPrefs = baseContext.getSharedPreferences(syncPrefsName, Context.MODE_PRIVATE)
        val layoutPrefs = baseContext.getSharedPreferences(layoutPrefsName, Context.MODE_PRIVATE)
        val setupPrefs = baseContext.getSharedPreferences(setupPrefsName, Context.MODE_PRIVATE)
        val noBackupDir = File(baseContext.noBackupFilesDir, "sync-reg-$id")
        val filesSubdir = File(baseContext.filesDir, "sync-reg-files-$id").apply { mkdirs() }
        val alias = "mirror.sync.reg.$id"

        val scopedContext = object : ContextWrapper(baseContext) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String, mode: Int) = when (name) {
                ProfileSyncConfigStore.PREFS_NAME -> syncPrefs
                "layout" -> layoutPrefs
                HomeSetupPrefs.FILE_NAME -> setupPrefs
                else -> super.getSharedPreferences(name, mode)
            }
            override fun getNoBackupFilesDir(): File = noBackupDir
            override fun getFilesDir(): File = filesSubdir
        }

        val configStore = ProfileSyncConfigStore(scopedContext)
        val secretBox = SecretBox(File(noBackupDir, SecretBox.SYNC_DIR), alias)
        val identityPrefs = DeviceIdentityPrefs(scopedContext) { codename }
        if (tvName != null) identityPrefs.setTvName(tvName)
        val layoutStore = LayoutStore(scopedContext, identityPrefs) { configStore.load().enabled }
        val clock = AtomicReference(1_750_000_000_000L)
        val autoApplied = mutableListOf<String>()

        val coordinator = ProfileSyncCoordinator(
            context = scopedContext,
            configStore = configStore,
            secretBox = secretBox,
            layoutStore = layoutStore,
            identityPrefs = identityPrefs,
            catalogReader = { catalogReader() },
            nowMs = { clock.get() },
            randomDouble = { 0.5 },
            isInteractive = { true },
            hasLocalNetworkPermission = hasLocalNetworkPermission,
            allowDebugLoopback = true,
            registerScreenReceiver = false,
        )
        coordinator.addListener(object : ProfileSyncCoordinator.Listener {
            override fun onRemoteAutoApplied(providerLabel: String) {
                autoApplied += providerLabel
            }
        })

        val server = LoopbackProfileServer()
        val harness = Harness(
            context = scopedContext,
            configStore = configStore,
            secretBox = secretBox,
            identityPrefs = identityPrefs,
            layoutStore = layoutStore,
            coordinator = coordinator,
            clock = clock,
            autoAppliedProviders = autoApplied,
            cleanup = {
                coordinator.shutdown()
                secretBox.clear()
                server.close()
                syncPrefs.edit().clear().commit()
                layoutPrefs.edit().clear().commit()
                setupPrefs.edit().clear().commit()
                noBackupDir.deleteRecursively()
                filesSubdir.deleteRecursively()
            },
        )
        try {
            block(harness, server)
        } finally {
            harness.cleanup()
        }
    }

    private fun fleetJson(
        revision: String,
        baseTheme: String = "lumen",
        baseMode: String = "dark",
        order: List<String> = listOf(appA, appB),
        officeLayout: String = "list",
        officeTheme: String? = null,
    ): String {
        val orderJson = order.joinToString(",") { "\"$it\"" }
        val officeSet = buildList {
            add("\"layout\":\"$officeLayout\"")
            if (officeTheme != null) add("\"theme\":\"$officeTheme\"")
        }.joinToString(",")
        return """
            {
              "version": 1,
              "meta": {"name": "household", "revision": "$revision"},
              "home": {"order": [$orderJson]},
              "appearance": {
                "theme": "$baseTheme",
                "colorMode": "$baseMode",
                "layout": "grid",
                "railPosition": "left"
              },
              "devices": [
                {
                  "id": "office",
                  "match": {"tvName": "office", "deviceCodename": "lushan"},
                  "set": {"appearance": {$officeSet}}
                }
              ]
            }
        """.trimIndent()
    }

    private fun connectAndApplyFirstSync(
        harness: Harness,
        server: LoopbackProfileServer,
        json: String,
        choice: ConflictChoice = ConflictChoice.USE_REPO_VERSION,
    ) {
        server.body.set(json)
        server.etag.set("\"v1\"")
        harness.configStore.save(
            ProfileSyncConfig(
                enabled = true,
                mode = ProfileSyncMode.AUTO,
                intervalMinutes = 15,
                source = HttpSource(server.url, HttpAuth.None),
            ),
        )
        assertEquals(ProfileSyncCoordinator.PullOutcome.STAGED, harness.coordinator.pullOnceBlocking(manual = true))
        val snapshot = harness.coordinator.readSnapshot()
        assertEquals(SyncStatusState.STAGED, snapshot.status.state)
        assertEquals(StageReason.FIRST_SYNC, snapshot.staged?.reason)
        val review = requireNotNull(harness.coordinator.readStagedReview(snapshot.staged))
        val applied = harness.coordinator.applyStagedChoice(
            expectedActiveSlot = harness.layoutStore.state().activeSlot,
            review = review,
            remoteDoc = review.imported.toFleetDocument(),
            choice = choice,
        )
        assertEquals(LayoutStore.Result.SAVED, applied)
        assertEquals(SyncStatusState.UP_TO_DATE, harness.layoutStore.syncStatus().state)
        assertNull(harness.layoutStore.stagedRemote())
        assertFalse(harness.configStore.hasStaged())
    }

    @Test fun cleanAutoApplyAndUndoSticks() = withHarness { h, server ->
        val rev1 = fleetJson(revision = "2026-12-18.1", baseTheme = "lumen", order = listOf(appA, appB))
        connectAndApplyFirstSync(h, server, rev1)
        assertEquals(HomeTheme.LUMEN, h.layoutStore.active().appearance.theme)
        assertEquals(HomeLayout.LIST, h.layoutStore.active().appearance.layout)

        // Commit 2: clean change auto-applies without staging.
        val rev2 = fleetJson(revision = "2026-12-18.2", baseTheme = "hearth", order = listOf(appB, appA))
        server.body.set(rev2)
        server.etag.set("\"v2\"")
        assertEquals(ProfileSyncCoordinator.PullOutcome.AUTO_APPLIED, h.coordinator.pullOnceBlocking(manual = false))
        assertEquals(HomeTheme.HEARTH, h.layoutStore.active().appearance.theme)
        assertEquals(listOf(appB, appA), h.layoutStore.active().order)
        assertEquals(GitBlob.sha1(rev2.toByteArray(Charsets.UTF_8)), h.layoutStore.appliedRemote()?.fingerprint)
        assertTrue(h.layoutStore.canUndo())

        // Undo restores rev1, and re-pulling rev2 is a Noop (Undo sticks).
        assertTrue(h.layoutStore.undo())
        assertEquals(HomeTheme.LUMEN, h.layoutStore.active().appearance.theme)
        assertEquals(ProfileSyncCoordinator.PullOutcome.UP_TO_DATE, h.coordinator.pullOnceBlocking(manual = true))
        assertEquals(HomeTheme.LUMEN, h.layoutStore.active().appearance.theme)
    }

    @Test fun nonOverlappingOverrideAutoAppliesAndConvergencePrunes() = withHarness { h, server ->
        val rev1 = fleetJson(revision = "2026-12-18.1", baseTheme = "lumen", order = listOf(appA, appB))
        connectAndApplyFirstSync(h, server, rev1)
        val docBeforeCouchEdit = h.layoutStore.state().activeSlot.document

        // Couch edit while Profile Sync is On writes into override without rewriting document.
        val expected = h.layoutStore.active()
        val save = h.layoutStore.saveAppearance(
            expected = expected,
            appearance = expected.appearance.copy(theme = HomeTheme.GLADE),
            undoTarget = expected,
        )
        assertEquals(LayoutStore.Result.SAVED, save)
        val afterCouch = h.layoutStore.state()
        assertEquals(docBeforeCouchEdit, afterCouch.activeSlot.document)
        assertEquals(ProfilePatch(theme = HomeTheme.GLADE), afterCouch.activeSlot.override)
        assertEquals(HomeTheme.GLADE, afterCouch.active.appearance.theme)

        // Remote changes order only (non-overlapping) -> auto-applies and keeps local theme override.
        val rev2 = fleetJson(revision = "2026-12-18.2", baseTheme = "lumen", order = listOf(appB, appA))
        server.body.set(rev2)
        server.etag.set("\"v2\"")
        assertEquals(ProfileSyncCoordinator.PullOutcome.AUTO_APPLIED, h.coordinator.pullOnceBlocking(manual = false))
        val afterNonOverlap = h.layoutStore.state()
        assertEquals(listOf(appB, appA), afterNonOverlap.active.order)
        assertEquals(HomeTheme.GLADE, afterNonOverlap.active.appearance.theme)
        assertEquals(ProfilePatch(theme = HomeTheme.GLADE), afterNonOverlap.activeSlot.override)

        // Remote converges by adopting office theme = glade -> auto-applies and prunes override to empty.
        val rev3 = fleetJson(revision = "2026-12-18.3", baseTheme = "lumen", order = listOf(appB, appA), officeTheme = "glade")
        server.body.set(rev3)
        server.etag.set("\"v3\"")
        assertEquals(ProfileSyncCoordinator.PullOutcome.AUTO_APPLIED, h.coordinator.pullOnceBlocking(manual = false))
        val afterConverge = h.layoutStore.state()
        assertTrue("Override should be pruned when remote converges", afterConverge.activeSlot.override.isEmpty)
        assertEquals(HomeTheme.GLADE, afterConverge.active.appearance.theme)
    }

    @Test fun overlappingOverrideStagesAndSupportsAllThreeChoices() = withHarness { h, server ->
        val rev1 = fleetJson(revision = "2026-12-18.1", baseTheme = "lumen", baseMode = "dark")
        connectAndApplyFirstSync(h, server, rev1)

        // Couch edits theme (will conflict) and colorMode (will not conflict).
        val expected = h.layoutStore.active()
        assertEquals(
            LayoutStore.Result.SAVED,
            h.layoutStore.saveAppearance(
                expected = expected,
                appearance = expected.appearance.copy(theme = HomeTheme.GLADE, colorMode = HomeColorMode.LIGHT),
                undoTarget = expected,
            ),
        )

        // Remote changes theme -> filament (conflicts with GLADE).
        val rev2 = fleetJson(revision = "2026-12-18.2", baseTheme = "filament", baseMode = "dark")
        server.body.set(rev2)
        server.etag.set("\"v2\"")
        assertEquals(ProfileSyncCoordinator.PullOutcome.STAGED, h.coordinator.pullOnceBlocking(manual = false))
        val staged2 = requireNotNull(h.layoutStore.stagedRemote())
        assertEquals(StageReason.CONFLICTING_OVERRIDES, staged2.reason)
        assertEquals(setOf(ProfileKey.THEME), staged2.conflicts)

        // Choice 1: Not now -> dismissed, Home unchanged, re-pulling rev2 does not re-stage.
        val review2 = requireNotNull(h.coordinator.readStagedReview(staged2))
        assertEquals(
            LayoutStore.Result.SAVED,
            h.coordinator.applyStagedChoice(h.layoutStore.state().activeSlot, review2, review2.imported.toFleetDocument(), ConflictChoice.NOT_NOW),
        )
        assertEquals(SyncStatusState.DIVERGED, h.layoutStore.syncStatus().state)
        assertEquals(HomeTheme.GLADE, h.layoutStore.active().appearance.theme)
        assertEquals(ProfileSyncCoordinator.PullOutcome.DIVERGED, h.coordinator.pullOnceBlocking(manual = true))

        // Choice 2: Newer commit rev3 re-stages; Keep my changes on top applies doc but keeps override.
        val rev3 = fleetJson(revision = "2026-12-18.3", baseTheme = "hearth", baseMode = "dark", order = listOf(appB, appA))
        server.body.set(rev3)
        server.etag.set("\"v3\"")
        assertEquals(ProfileSyncCoordinator.PullOutcome.STAGED, h.coordinator.pullOnceBlocking(manual = true))
        val review3 = requireNotNull(h.coordinator.readStagedReview())
        assertEquals(
            LayoutStore.Result.SAVED,
            h.coordinator.applyStagedChoice(h.layoutStore.state().activeSlot, review3, review3.imported.toFleetDocument(), ConflictChoice.KEEP_MY_CHANGES),
        )
        assertEquals(HomeTheme.GLADE, h.layoutStore.active().appearance.theme)
        assertEquals(HomeColorMode.LIGHT, h.layoutStore.active().appearance.colorMode)
        assertEquals(listOf(appB, appA), h.layoutStore.active().order)
        assertEquals(setOf(ProfileKey.THEME, ProfileKey.COLOR_MODE), h.layoutStore.state().activeSlot.override.keys)

        // Choice 3: Newer commit rev4 conflicts on theme; Use the repo version drops theme override, keeps colorMode override.
        val rev4 = fleetJson(revision = "2026-12-18.4", baseTheme = "lumen", baseMode = "dark", order = listOf(appB, appA))
        server.body.set(rev4)
        server.etag.set("\"v4\"")
        assertEquals(ProfileSyncCoordinator.PullOutcome.STAGED, h.coordinator.pullOnceBlocking(manual = true))
        val review4 = requireNotNull(h.coordinator.readStagedReview())
        assertEquals(
            LayoutStore.Result.SAVED,
            h.coordinator.applyStagedChoice(h.layoutStore.state().activeSlot, review4, review4.imported.toFleetDocument(), ConflictChoice.USE_REPO_VERSION),
        )
        assertEquals(HomeTheme.LUMEN, h.layoutStore.active().appearance.theme)
        assertEquals(HomeColorMode.LIGHT, h.layoutStore.active().appearance.colorMode)
        assertEquals(setOf(ProfileKey.COLOR_MODE), h.layoutStore.state().activeSlot.override.keys)
    }

    @Test fun invalidRemoteKeepsHomeUnchangedAndStaysInvalidAcrossSubsequent304() = withHarness { h, server ->
        val rev1 = fleetJson(revision = "2026-12-18.1", baseTheme = "hearth")
        connectAndApplyFirstSync(h, server, rev1)
        val sourceId = HttpSource(server.url, HttpAuth.None).identity()
        val before = h.layoutStore.active()
        val validValidators = h.layoutStore.validators(sourceId)
        assertEquals("\"v1\"", validValidators.etag)

        val badJson = """{"version": 1, "appearance": {"theme": "not-a-theme", "layout": "grid"}}"""
        server.body.set(badJson)
        server.etag.set("\"bad\"")
        assertEquals(ProfileSyncCoordinator.PullOutcome.INVALID, h.coordinator.pullOnceBlocking(manual = false))

        assertEquals(before, h.layoutStore.active())
        // Invalid payload must not overwrite stored valid validators.
        assertEquals("\"v1\"", h.layoutStore.validators(sourceId).etag)
        val snapshot = h.coordinator.readSnapshot()
        assertEquals(SyncStatusState.INVALID, snapshot.status.state)
        assertEquals(SyncErrorCode.INVALID, snapshot.status.errorCode)
        assertNotNull(snapshot.invalidReason)
        assertTrue(snapshot.invalidReason!!.contains("Unknown theme"))

        // Next automatic tick still sees invalid payload and stays INVALID.
        assertEquals(ProfileSyncCoordinator.PullOutcome.INVALID, h.coordinator.pullOnceBlocking(manual = false))
        assertEquals(SyncStatusState.INVALID, h.layoutStore.syncStatus().state)

        // Even if the server answers 304 for an unapplied invalid validator, status stays INVALID.
        val badBlobId = GitBlob.sha1(badJson.toByteArray(Charsets.UTF_8))
        h.layoutStore.saveValidators(sourceId, Validators(etag = "\"bad\"", blobId = badBlobId))
        assertEquals(ProfileSyncCoordinator.PullOutcome.INVALID, h.coordinator.pullOnceBlocking(manual = false))
        assertEquals(SyncStatusState.INVALID, h.layoutStore.syncStatus().state)
        assertEquals(SyncErrorCode.INVALID, h.layoutStore.syncStatus().errorCode)
        assertEquals(before, h.layoutStore.active())

        // Restoring the valid applied validator and answering 304 recovers cleanly to UP_TO_DATE.
        h.layoutStore.saveValidators(sourceId, validValidators)
        server.body.set(rev1)
        server.etag.set("\"v1\"")
        assertEquals(ProfileSyncCoordinator.PullOutcome.UP_TO_DATE, h.coordinator.pullOnceBlocking(manual = false))
        assertEquals(SyncStatusState.UP_TO_DATE, h.layoutStore.syncStatus().state)
    }

    @Test fun holdsDeferAutoApplyUntilCleared() = withHarness { h, server ->
        val rev1 = fleetJson(revision = "2026-12-18.1", baseTheme = "lumen")
        connectAndApplyFirstSync(h, server, rev1)

        val rev2 = fleetJson(revision = "2026-12-18.2", baseTheme = "filament")
        server.body.set(rev2)
        server.etag.set("\"v2\"")

        h.coordinator.setHomeMoveActive(true)
        assertEquals(ProfileSyncCoordinator.PullOutcome.DEFERRED, h.coordinator.pullOnceBlocking(manual = false))
        assertEquals(HomeTheme.LUMEN, h.layoutStore.active().appearance.theme)

        h.coordinator.setHomeMoveActive(false)
        JourneyTestSupport.waitOffUi("Clearing the Home move hold did not replay the update") {
            h.layoutStore.active().appearance.theme == HomeTheme.FILAMENT
        }
    }

    @Test fun disconnectClearsSecretConfigAndLedgerWhileResolvingOverrides() = withHarness { h, server ->
        val rev1 = fleetJson(revision = "2026-12-18.1", baseTheme = "lumen")
        connectAndApplyFirstSync(h, server, rev1)

        // Store a real Keystore-encrypted secret alongside config.
        val source = HttpSource(server.url, HttpAuth.None)
        val secret = SyncSecret("github_pat_disconnect_clearing_sentinel".toCharArray())
        assertTrue(h.secretBox.save(source.credentialScope(), secret) is SecretBox.SaveResult.Saved)
        secret.wipe()
        assertTrue(h.secretBox.hasBlob())

        // Create a local couch override.
        val expected = h.layoutStore.active()
        assertEquals(
            LayoutStore.Result.SAVED,
            h.layoutStore.saveAppearance(expected, expected.appearance.copy(theme = HomeTheme.GLADE), expected),
        )
        assertFalse(h.layoutStore.state().activeSlot.override.isEmpty)

        // Disconnect keeping local changes: folds override into office overlay, clears secret/config/ledger.
        assertTrue(h.coordinator.disconnect(keepOverrides = true))
        assertFalse(h.secretBox.hasBlob())
        assertFalse(h.configStore.load().isConfigured)
        assertNull(h.layoutStore.appliedRemote())
        assertNull(h.layoutStore.stagedRemote())
        assertEquals(SyncStatusState.DISABLED, h.layoutStore.syncStatus().state)
        val after = h.layoutStore.state()
        assertTrue(after.activeSlot.override.isEmpty)
        assertEquals(HomeTheme.GLADE, after.active.appearance.theme)
        assertEquals(HomeTheme.GLADE, FleetProfile.match(after.activeSlot.document, after.identity)?.set?.theme)
        assertTrue(h.layoutStore.undo())
        assertEquals(after.active, h.layoutStore.active())
        assertTrue(h.layoutStore.state().activeSlot.override.isEmpty)
    }

    @Test fun disconnectDuringAPullThatHasFetchedLeavesNothingBehind() {
        // Once armed, the next pull stops after its fetch, inside reconcile, until the test lets it go.
        val gate = AtomicReference<Pair<CountDownLatch, CountDownLatch>?>(null)
        withHarness(
            catalogReader = {
                gate.getAndSet(null)?.let { (reached, release) ->
                    reached.countDown()
                    assertTrue(release.await(30, TimeUnit.SECONDS))
                }
                fakeCatalog()
            },
        ) { h, server ->
            val rev1 = fleetJson(revision = "2026-12-18.1", baseTheme = "lumen")
            connectAndApplyFirstSync(h, server, rev1)
            assertEquals(HomeTheme.LUMEN, h.layoutStore.active().appearance.theme)

            server.body.set(fleetJson(revision = "2026-12-18.2", baseTheme = "hearth"))
            server.etag.set("\"v2\"")
            val reached = CountDownLatch(1)
            val release = CountDownLatch(1)
            gate.set(reached to release)
            val outcome = AtomicReference<ProfileSyncCoordinator.PullOutcome?>(null)
            val pull = Thread { outcome.set(h.coordinator.pullOnceBlocking(manual = false)) }.apply { start() }
            assertTrue("The pull did not reach reconcile", reached.await(15, TimeUnit.SECONDS))

            try {
                val config = h.configStore.load()
                assertTrue("Disconnect must finish while the old pull is still blocked", h.coordinator.disconnect(keepOverrides = false))
                assertTrue(pull.isAlive)
                assertFalse(h.configStore.load().isConfigured)
                assertFalse(h.configStore.hasStaged())
                assertNull(h.layoutStore.appliedRemote())
                assertNull(h.layoutStore.stagedRemote())
                assertEquals(SyncStatusState.DISABLED, h.layoutStore.syncStatus().state)
                assertEquals(Validators(), h.layoutStore.validators(HttpSource(server.url, HttpAuth.None).identity()))

                // Leave the old response blocked past the former deadline and reconnect to the same URL.
                h.clock.set(h.clock.get() + 21_000L)
                assertEquals(true, h.coordinator.changeConfiguration { h.configStore.save(config) })
                server.body.set(fleetJson(revision = "2026-12-18.3", baseTheme = "filament"))
                server.etag.set("\"v3\"")
                assertEquals(ProfileSyncCoordinator.PullOutcome.STAGED, h.coordinator.pullOnceBlocking(manual = true))
                val fresh = h.coordinator.readSnapshot()
                val validators = h.layoutStore.validators(requireNotNull(config.source).identity())
                val stagedBytes = requireNotNull(h.configStore.readStaged())

                release.countDown()
                pull.join(15_000L)
                assertFalse(pull.isAlive)
                assertEquals(ProfileSyncCoordinator.PullOutcome.CANCELLED, outcome.get())
                assertEquals(fresh, h.coordinator.readSnapshot())
                assertEquals(validators, h.layoutStore.validators(requireNotNull(config.source).identity()))
                assertTrue(stagedBytes.contentEquals(requireNotNull(h.configStore.readStaged())))
                assertFalse(h.coordinator.replayDeferredBlocking())
                assertEquals(HomeTheme.LUMEN, h.layoutStore.active().appearance.theme)
            } finally {
                release.countDown()
                pull.join(15_000L)
            }

        }
    }

    @Test fun stagedChoicesFromBeforeSameSourceReconnectCannotDismissOrApply() = withHarness { h, server ->
        server.body.set(fleetJson(revision = "2026-12-18.1", baseTheme = "hearth"))
        val config = ProfileSyncConfig(enabled = true, source = HttpSource(server.url, HttpAuth.None))
        assertEquals(true, h.coordinator.changeConfiguration { h.configStore.save(config) })
        assertEquals(ProfileSyncCoordinator.PullOutcome.STAGED, h.coordinator.pullOnceBlocking())
        val old = requireNotNull(h.coordinator.readStagedReview())
        assertTrue(h.coordinator.disconnect(keepOverrides = false))

        assertEquals(true, h.coordinator.changeConfiguration { h.configStore.save(config) })
        assertEquals(ProfileSyncCoordinator.PullOutcome.STAGED, h.coordinator.pullOnceBlocking())
        val fresh = requireNotNull(h.coordinator.readStagedReview())
        assertEquals("The source, blob, timestamp, and active slot can all match after reconnect", old.staged, fresh.staged)
        assertEquals(old.activeSlot, fresh.activeSlot)
        for (choice in listOf(ConflictChoice.USE_REPO_VERSION, ConflictChoice.NOT_NOW)) {
            assertEquals(
                LayoutStore.Result.CHANGED,
                h.coordinator.applyStagedChoice(fresh.activeSlot, old, old.imported.toFleetDocument(), choice),
            )
            assertEquals(fresh, h.coordinator.readStagedReview())
        }
        assertEquals(
            LayoutStore.Result.SAVED,
            h.coordinator.applyStagedChoice(
                fresh.activeSlot, fresh, fresh.imported.toFleetDocument(), ConflictChoice.USE_REPO_VERSION,
            ),
        )
        assertEquals(HomeTheme.HEARTH, h.layoutStore.active().appearance.theme)
    }

    @Test fun cleanupFailureKeepsDisconnectRetryAndDiscardIntentAcrossEdits() = withHarness { h, server ->
        connectAndApplyFirstSync(h, server, fleetJson(revision = "2026-12-18.1", baseTheme = "lumen"))
        val sourceDocument = h.layoutStore.state().activeSlot.document
        val base = h.layoutStore.active()
        assertEquals(
            LayoutStore.Result.SAVED,
            h.layoutStore.saveAppearance(base, base.appearance.copy(colorMode = HomeColorMode.LIGHT), base),
        )
        val badStage = File(File(h.context.noBackupFilesDir, ProfileSyncConfigStore.SYNC_DIR), ProfileSyncConfigStore.STAGED_FILE)
        assertTrue(badStage.mkdir())
        File(badStage, "child").writeText("simulates a staged file cleanup failure")
        try {
            assertFalse(h.coordinator.disconnect(keepOverrides = false))
            assertEquals(false, h.configStore.load().disconnectKeepChanges)
            assertNotNull(h.configStore.load().disconnectId)
            assertEquals(ProfileSyncCoordinator.PullOutcome.SKIPPED, h.coordinator.pullOnceBlocking())

            val expected = h.layoutStore.active()
            assertEquals(base, expected)
            assertEquals(
                LayoutStore.Result.SAVED,
                h.layoutStore.saveAppearance(expected, expected.appearance.copy(theme = HomeTheme.GLADE), expected),
            )
            val firstEdit = h.layoutStore.active()
            assertEquals(
                LayoutStore.Result.SAVED,
                h.layoutStore.saveAppearance(firstEdit, firstEdit.appearance.copy(theme = HomeTheme.HEARTH), firstEdit),
            )
            val state = h.layoutStore.state()
            assertEquals(sourceDocument, state.activeSlot.document)
            assertFalse(state.activeSlot.override.isEmpty)
            assertEquals(firstEdit, state.undo)
            assertFalse(requireNotNull(state.undoEntry).slot.override.isEmpty)
        } finally {
            assertTrue(badStage.deleteRecursively())
        }
        val reopenedConfig = ProfileSyncConfigStore(h.context)
        val reopenedLayout = LayoutStore(h.context, h.identityPrefs)
        val reopened = ProfileSyncCoordinator(
            context = h.context,
            configStore = reopenedConfig,
            secretBox = h.secretBox,
            layoutStore = reopenedLayout,
            identityPrefs = h.identityPrefs,
            registerScreenReceiver = false,
        )
        try {
            // Retry preserves both post-disconnect layouts, including the one saved for Undo.
            assertEquals(false, reopenedConfig.load().disconnectKeepChanges)
            assertTrue(reopened.disconnect(keepOverrides = false))
            assertFalse(reopenedConfig.load().isConfigured)
            assertFalse(reopenedConfig.hasStaged())
            assertNull(reopenedConfig.load().disconnectKeepChanges)
            assertNull(reopenedConfig.load().disconnectId)
            val state = reopenedLayout.state()
            val firstEdit = base.copy(appearance = base.appearance.copy(theme = HomeTheme.GLADE))
            assertEquals(base.copy(appearance = base.appearance.copy(theme = HomeTheme.HEARTH)), state.active)
            assertEquals(firstEdit, state.undo)
            val prefs = h.context.getSharedPreferences("layout", Context.MODE_PRIVATE)
            val stored = JSONObject(requireNotNull(prefs.getString(LayoutStore.PROFILE_V4, null)))
            assertEquals(0, stored.getJSONObject("active").getJSONObject("override").length())
            assertEquals(0, stored.getJSONObject("undo").getJSONObject("override").length())
            assertFalse(prefs.all.keys.any { it.startsWith("sync/") })
            assertEquals(HomeTheme.HEARTH, FleetProfile.match(state.activeSlot.document, state.identity)?.set?.theme)
            assertTrue(reopenedLayout.undo())
            val undone = reopenedLayout.state()
            assertEquals(firstEdit, undone.active)
            assertTrue(undone.activeSlot.override.isEmpty)
            assertEquals(HomeTheme.GLADE, FleetProfile.match(undone.activeSlot.document, undone.identity)?.set?.theme)
            val storedUndo = JSONObject(requireNotNull(prefs.getString(LayoutStore.PROFILE_V4, null)))
            assertEquals(0, storedUndo.getJSONObject("active").getJSONObject("override").length())
            assertFalse(storedUndo.has("undo"))
            assertFalse(prefs.all.keys.any { it.startsWith("sync/") })

            connectAndApplyFirstSync(
                h.copy(configStore = reopenedConfig, layoutStore = reopenedLayout, coordinator = reopened),
                server,
                fleetJson(revision = "2026-12-18.2", baseTheme = "filament"),
                choice = ConflictChoice.KEEP_MY_CHANGES,
            )
            assertEquals(HomeTheme.FILAMENT, reopenedLayout.active().appearance.theme)
            assertTrue(reopenedLayout.state().activeSlot.override.isEmpty)
        } finally {
            reopened.shutdown()
        }
    }

    @Test fun localEditCannotLeaveAnOverrideBetweenLayoutAndConfigCleanup() = withHarness { h, server ->
        connectAndApplyFirstSync(h, server, fleetJson(revision = "2026-12-18.1", baseTheme = "lumen"))
        val base = h.layoutStore.active()
        assertEquals(
            LayoutStore.Result.SAVED,
            h.layoutStore.saveAppearance(base, base.appearance.copy(theme = HomeTheme.GLADE), base),
        )
        val beforeClear = CountDownLatch(1)
        val release = CountDownLatch(1)
        val disconnected = AtomicReference<Boolean>()
        val cleanup = Thread {
            disconnected.set(h.layoutStore.finishSyncDisconnect(id = "test-disconnect", keepChanges = false) {
                beforeClear.countDown()
                release.await(15, TimeUnit.SECONDS) && h.configStore.clear()
            })
        }.apply { start() }
        val started = CountDownLatch(1)
        val saved = AtomicReference<LayoutStore.Result>()
        val edit = Thread {
            started.countDown()
            saved.set(h.layoutStore.saveAppearance(base, base.appearance.copy(colorMode = HomeColorMode.LIGHT), base))
        }
        try {
            assertTrue(beforeClear.await(5, TimeUnit.SECONDS))
            edit.start()
            assertTrue(started.await(5, TimeUnit.SECONDS))
            val deadline = SystemClock.elapsedRealtime() + 5_000L
            while (edit.state != Thread.State.BLOCKED && saved.get() == null &&
                SystemClock.elapsedRealtime() < deadline
            ) SystemClock.sleep(10)
            assertEquals(Thread.State.BLOCKED, edit.state)
        } finally {
            release.countDown()
            cleanup.join(5_000L)
            edit.join(5_000L)
        }
        assertEquals(true, disconnected.get())
        assertEquals(LayoutStore.Result.SAVED, saved.get())
        val state = h.layoutStore.state()
        assertTrue(state.activeSlot.override.isEmpty)
        assertEquals(HomeTheme.LUMEN, state.active.appearance.theme)
        assertEquals(HomeColorMode.LIGHT, state.active.appearance.colorMode)
    }

    @Test fun screenOffDoesNotWaitForTheCommitLock() = withHarness { h, _ ->
        val held = CountDownLatch(1)
        val release = CountDownLatch(1)
        val handled = CountDownLatch(1)
        val committer = Thread {
            h.coordinator.changeConfiguration {
                held.countDown()
                release.await(15, TimeUnit.SECONDS)
            }
        }.apply { start() }
        val screenOff = Thread {
            InstrumentationRegistry.getInstrumentation().runOnMainSync { h.coordinator.onScreenOff() }
            handled.countDown()
        }
        try {
            assertTrue(held.await(5, TimeUnit.SECONDS))
            screenOff.start()
            assertTrue("The main thread waited for the sync commit lock", handled.await(5, TimeUnit.SECONDS))
        } finally {
            release.countDown()
            committer.join(5_000L)
            screenOff.join(5_000L)
        }
    }

    @Test fun screenOffDuringReconcileCancelsThePullButKeepsTheUpdateToReplay() {
        val gate = AtomicReference<Pair<CountDownLatch, CountDownLatch>?>(null)
        withHarness(
            catalogReader = {
                gate.getAndSet(null)?.let { (reached, release) ->
                    reached.countDown()
                    assertTrue(release.await(30, TimeUnit.SECONDS))
                }
                fakeCatalog()
            },
        ) { h, server ->
            connectAndApplyFirstSync(h, server, fleetJson(revision = "2026-12-18.1", baseTheme = "lumen"))
            val before = h.layoutStore.syncStatus()

            server.body.set(fleetJson(revision = "2026-12-18.2", baseTheme = "hearth"))
            server.etag.set("\"v2\"")
            val reached = CountDownLatch(1)
            val release = CountDownLatch(1)
            gate.set(reached to release)
            val outcome = AtomicReference<ProfileSyncCoordinator.PullOutcome?>(null)
            val pull = Thread { outcome.set(h.coordinator.pullOnceBlocking(manual = false)) }.apply { start() }
            assertTrue("The pull did not reach reconcile", reached.await(15, TimeUnit.SECONDS))
            h.coordinator.onScreenOff()
            release.countDown()
            pull.join(15_000L)
            assertFalse(pull.isAlive)

            assertEquals(ProfileSyncCoordinator.PullOutcome.CANCELLED, outcome.get())
            assertEquals(before, h.layoutStore.syncStatus())
            assertEquals(HomeTheme.LUMEN, h.layoutStore.active().appearance.theme)
            // The validators for v2 are saved, so the next pull would only see 304: the bytes replay instead.
            assertTrue(h.coordinator.replayDeferredBlocking())
            assertEquals(HomeTheme.HEARTH, h.layoutStore.active().appearance.theme)
        }
    }

    @Test fun discardOverridesArmsUndoAndLocalNetworkPermissionGuardsLanHttp() = withHarness(
        hasLocalNetworkPermission = { false },
    ) { h, server ->
        val rev1 = fleetJson(revision = "2026-12-18.1", baseTheme = "lumen")
        connectAndApplyFirstSync(h, server, rev1)

        val expected = h.layoutStore.active()
        assertEquals(
            LayoutStore.Result.SAVED,
            h.layoutStore.saveAppearance(expected, expected.appearance.copy(theme = HomeTheme.HEARTH), expected),
        )
        assertEquals(LayoutStore.Result.SAVED, h.layoutStore.discardOverrides())
        assertTrue(h.layoutStore.state().activeSlot.override.isEmpty)
        assertEquals(HomeTheme.LUMEN, h.layoutStore.active().appearance.theme)
        assertTrue(h.layoutStore.undo())
        assertEquals(HomeTheme.HEARTH, h.layoutStore.active().appearance.theme)

        // RFC 1918 http:// source is blocked when local-network permission is denied.
        h.configStore.save(
            ProfileSyncConfig(
                enabled = true,
                mode = ProfileSyncMode.AUTO,
                intervalMinutes = 15,
                source = HttpSource("http://192.168.0.201:8789/fleet.json", HttpAuth.None),
            ),
        )
        assertEquals(ProfileSyncCoordinator.PullOutcome.NEEDS_ACTION, h.coordinator.pullOnceBlocking(manual = true))
        assertEquals(SyncErrorCode.PERMISSION_DENIED, h.layoutStore.syncStatus().errorCode)

        // HTTPS sources never require ACCESS_LOCAL_NETWORK.
        assertFalse(ProfileSyncCoordinator.requiresLocalNetworkPermission(GitHubSource("o", "r", "main", "f.json")))
        assertFalse(ProfileSyncCoordinator.requiresLocalNetworkPermission(HttpSource("https://example.test/f.json")))
        assertTrue(ProfileSyncCoordinator.requiresLocalNetworkPermission(HttpSource("http://192.168.1.50:8080/f.json")))
    }

    @Test fun debugSeedHookConfiguresSourceAndTriggersPull() = withHarness { h, server ->
        val rev1 = fleetJson(revision = "2026-12-18.1", baseTheme = "hearth")
        server.body.set(rev1)
        val seedFile = File(h.context.filesDir, ProfileSyncCoordinator.DEBUG_SEED_FILE)
        seedFile.writeText(
            """
            {
              "enabled": true,
              "mode": "auto",
              "intervalMinutes": 15,
              "clearLedger": true,
              "tvName": "office",
              "source": {"kind": "http", "url": "${server.url}"},
              "pullNow": true
            }
            """.trimIndent(),
        )
        assertTrue(h.coordinator.consumeDebugSeedIfPresent())
        assertFalse("Seed file should be deleted after consumption", seedFile.exists())
        assertEquals(SyncStatusState.STAGED, h.layoutStore.syncStatus().state)
        assertEquals(StageReason.FIRST_SYNC, h.layoutStore.stagedRemote()?.reason)
        assertNotNull(ProfileSyncReconciler.overlaySnippetJson(h.layoutStore.state().activeSlot.document, h.identityPrefs.identity(), ProfilePatch(theme = HomeTheme.GLADE)))
    }
}
