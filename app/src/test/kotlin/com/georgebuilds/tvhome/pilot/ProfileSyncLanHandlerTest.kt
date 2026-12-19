package com.georgebuilds.tvhome.pilot

import com.georgebuilds.tvhome.core.DeviceIdentity
import com.georgebuilds.tvhome.core.DeviceMatch
import com.georgebuilds.tvhome.core.DeviceOverlay
import com.georgebuilds.tvhome.core.FieldPatch
import com.georgebuilds.tvhome.core.FleetDocument
import com.georgebuilds.tvhome.core.FleetProfile
import com.georgebuilds.tvhome.core.HomeAppearance
import com.georgebuilds.tvhome.core.HomeColorMode
import com.georgebuilds.tvhome.core.HomeProfile
import com.georgebuilds.tvhome.core.HomeTheme
import com.georgebuilds.tvhome.core.ItemPatch
import com.georgebuilds.tvhome.core.ProfileImport
import com.georgebuilds.tvhome.core.ProfileMeta
import com.georgebuilds.tvhome.core.ProfilePatch
import com.georgebuilds.tvhome.core.profilesync.CredentialKind
import com.georgebuilds.tvhome.core.profilesync.GitBlob
import com.georgebuilds.tvhome.core.profilesync.GitHubSource
import com.georgebuilds.tvhome.core.profilesync.HttpAuth
import com.georgebuilds.tvhome.core.profilesync.HttpSource
import com.georgebuilds.tvhome.core.profilesync.ProfileSyncReconciler
import com.georgebuilds.tvhome.core.profilesync.ProviderStep
import com.georgebuilds.tvhome.core.profilesync.ReconcileDecision
import com.georgebuilds.tvhome.core.profilesync.SyncError
import com.georgebuilds.tvhome.core.profilesync.SyncHolds
import com.georgebuilds.tvhome.core.profilesync.SyncLedger
import com.georgebuilds.tvhome.core.profilesync.SyncSeal
import com.georgebuilds.tvhome.core.profilesync.SyncSecret
import com.georgebuilds.tvhome.core.profilesync.SyncSource
import com.georgebuilds.tvhome.core.profilesync.Validators
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ProfileSyncLanHandlerTest {
    private val secretSentinel = "github_pat_11SENTINEL_NEVER_ECHO_123456"
    private val sealKey = ByteArray(16) { (it + 1).toByte() }
    private val sealNonce = ByteArray(16) { (it + 0x20).toByte() }

    private val officeOverlay = DeviceOverlay(
        id = "office",
        match = DeviceMatch(tvName = "office", deviceCodename = "lushan"),
        set = ProfilePatch(theme = HomeTheme.GLADE),
    )
    private val baseDoc = FleetDocument(
        meta = ProfileMeta(name = "household", revision = "2026-12-18.1"),
        base = HomeProfile(
            order = listOf("pkg:tv.example.movies", "pkg:tv.example.music"),
            appearance = HomeAppearance(HomeTheme.LUMEN, HomeColorMode.DARK),
        ),
        devices = listOf(officeOverlay),
    )
    private val officeIdentity = DeviceIdentity(tvName = "office", deviceCodename = "lushan")
    private val localOverride = ProfilePatch(
        theme = HomeTheme.HEARTH,
        items = mapOf("pkg:tv.example.movies" to ItemPatch(label = FieldPatch.Set("Cinema"))),
    )
    private val githubSource = GitHubSource("georgebuilds", "home-config", "main", "fleet.json")

    private fun newHandler(
        config: ProfileSyncConfig = ProfileSyncConfig(
            enabled = true,
            mode = ProfileSyncMode.AUTO,
            intervalMinutes = 15,
            source = githubSource,
            credential = StoredCredentialMeta(
                state = StoredCredentialState.STORED,
                kind = CredentialKind.GITHUB_FINE_GRAINED,
                savedAt = 1_766_059_200_000L,
            ),
        ),
        status: ProfileSyncStatus = ProfileSyncStatus(
            state = SyncStatusState.UP_TO_DATE,
            at = 1_766_059_500_000L,
            lastSuccessAt = 1_766_059_500_000L,
            fingerprintShort = "3fa2c1d",
        ),
        slot: LayoutStore.StoredSlot = LayoutStore.StoredSlot(baseDoc, localOverride),
        identity: DeviceIdentity = officeIdentity,
        fetchRemote: (SyncSource, SyncSecret?) -> ProviderStep = { _, _ -> ProviderStep.Failed(SyncError.Offline) },
        evaluateDiff: (ProfileImport, String?) -> SyncTestDiff = { _, _ -> SyncTestDiff(emptyList(), 0) },
        onSyncNow: () -> SyncUiSnapshot = { SyncUiSnapshot(config, status, null, false, null, null) },
        onDisconnect: (Boolean) -> Boolean = { true },
    ): ProfileSyncLanHandler = ProfileSyncLanHandler(
        readSnapshot = { SyncUiSnapshot(config, status, null, false, null, null) },
        readProtection = { SecretBox.ProtectionLevel.HARDWARE },
        readSecret = { SecretBox.ReadResult.Found(SyncSecret(secretSentinel.toCharArray())) },
        readLayoutState = {
            LayoutStore.State(
                active = slot.effective(identity),
                undo = null,
                activeSlot = slot,
                undoEntry = null,
                identity = identity,
            )
        },
        fetchRemote = fetchRemote,
        evaluateDiff = evaluateDiff,
        triggerSyncNow = onSyncNow,
        performDisconnect = onDisconnect,
        hasLocalNetworkPermission = { true },
        allowDebugLoopback = true,
    )

    @Test
    fun stateJsonReturnsMetadataOverlaySnippetAndNeverContainsSecret() {
        val handler = newHandler()
        val raw = handler.buildStateJson()
        assertFalse(raw.contains(secretSentinel))

        val obj = JSONObject(raw)
        assertTrue(obj.getBoolean("configured"))
        assertTrue(obj.getBoolean("enabled"))
        assertEquals("auto", obj.getString("mode"))
        assertEquals(15, obj.getInt("intervalMinutes"))
        assertTrue(obj.getBoolean("sealing"))

        val cred = obj.getJSONObject("credential")
        assertEquals("stored", cred.getString("state"))
        assertEquals("github_fine_grained", cred.getString("kind"))
        assertEquals("hardware", cred.getString("protection"))
        assertFalse(cred.has("token"))
        assertFalse(cred.has("secret"))

        val thisTv = obj.getJSONObject("thisTv")
        assertEquals("office", thisTv.getString("tvName"))
        assertEquals("lushan", thisTv.getString("deviceCodename"))
        assertEquals("office", thisTv.getString("matchedOverlay"))

        val unsynced = obj.getJSONArray("unsyncedKeys")
        assertEquals(listOf("Item details", "Theme"), List(unsynced.length()) { unsynced.getString(it) })
        assertFalse(obj.isNull("overlaySnippet"))
    }

    @Test
    fun testEndpointUnsealsTokenNeverEchoesSecretAndRejectsPlaintextOrBadInputs() {
        var capturedToken: String? = null
        val handler = newHandler(
            fetchRemote = { _, secret ->
                capturedToken = secret?.reveal()
                ProviderStep.Failed(SyncError.Auth(401))
            },
        )
        val sealed = SyncSeal.sealText(sealKey, sealNonce, secretSentinel.toByteArray(Charsets.UTF_8))
        val body = JSONObject()
            .put(
                "source",
                JSONObject()
                    .put("kind", "github")
                    .put("owner", "georgebuilds")
                    .put("repo", "home-config")
                    .put("ref", "main")
                    .put("path", "fleet.json"),
            )
            .put("credential", JSONObject().put("action", "replace").put("sealed", sealed))
            .put("tvName", "office")
            .toString()
            .toByteArray(Charsets.UTF_8)

        val responseRaw = handler.handleTest(body, sealKey)
        assertEquals(secretSentinel, capturedToken)
        assertFalse(responseRaw.contains(secretSentinel))
        assertFalse(responseRaw.contains(sealed))
        val response = JSONObject(responseRaw)
        assertFalse(response.getBoolean("ok"))
        assertEquals(401, response.getInt("http"))
        assertTrue(response.getString("error").contains("401"))

        // Plaintext token key is rejected.
        val plaintextBody = JSONObject()
            .put(
                "source",
                JSONObject()
                    .put("kind", "github")
                    .put("owner", "georgebuilds")
                    .put("repo", "home-config")
                    .put("ref", "main")
                    .put("path", "fleet.json"),
            )
            .put("credential", JSONObject().put("action", "replace").put("token", secretSentinel))
            .toString()
            .toByteArray(Charsets.UTF_8)
        assertThrowsIllegalArgument { handler.handleTest(plaintextBody, sealKey) }

        // Tampered sealed ciphertext is rejected.
        val tampered = (if (sealed[0] == 'A') "B" else "A") + sealed.drop(1)
        val tamperedBody = JSONObject()
            .put(
                "source",
                JSONObject()
                    .put("kind", "github")
                    .put("owner", "georgebuilds")
                    .put("repo", "home-config")
                    .put("ref", "main")
                    .put("path", "fleet.json"),
            )
            .put("credential", JSONObject().put("action", "replace").put("sealed", tampered))
            .toString()
            .toByteArray(Charsets.UTF_8)
        assertThrowsIllegalArgument { handler.handleTest(tamperedBody, sealKey) }

        // Credential over plain http:// is rejected.
        val plainHttpWithCred = JSONObject()
            .put(
                "source",
                JSONObject()
                    .put("kind", "http")
                    .put("url", "http://192.168.0.201:8789/home.json")
                    .put("auth", JSONObject().put("type", "bearer")),
            )
            .put("credential", JSONObject().put("action", "replace").put("sealed", sealed))
            .toString()
            .toByteArray(Charsets.UTF_8)
        assertThrowsIllegalArgument { handler.handleTest(plainHttpWithCred, sealKey) }
    }

    @Test
    fun parseSaveUnsealsInMemoryWithoutPersistingAndSupportsSyncNowAndDisconnect() {
        var disconnectedKeep: Boolean? = null
        var syncNowCalls = 0
        val handler = newHandler(
            onSyncNow = {
                syncNowCalls++
                SyncUiSnapshot(
                    config = ProfileSyncConfig(enabled = true, source = githubSource),
                    status = ProfileSyncStatus(state = SyncStatusState.STAGED, fingerprintShort = "abc1234"),
                    staged = null,
                    hasStagedFile = false,
                    invalidReason = null,
                    applied = null,
                )
            },
            onDisconnect = { keep ->
                disconnectedKeep = keep
                true
            },
        )
        val sealed = SyncSeal.sealText(sealKey, sealNonce, secretSentinel.toByteArray(Charsets.UTF_8))
        val saveBody = JSONObject()
            .put("enabled", true)
            .put("mode", "review")
            .put("intervalMinutes", 30)
            .put(
                "source",
                JSONObject()
                    .put("kind", "github")
                    .put("owner", "georgebuilds")
                    .put("repo", "home-config")
                    .put("ref", "main")
                    .put("path", "fleet.json"),
            )
            .put("credential", JSONObject().put("action", "replace").put("sealed", sealed))
            .put("tvName", "bedroom")
            .toString()
            .toByteArray(Charsets.UTF_8)

        val pending = handler.parseSave(saveBody, sealKey)
        assertEquals(ProfileSyncMode.REVIEW, pending.mode)
        assertEquals(30, pending.intervalMinutes)
        assertEquals(githubSource, pending.source)
        assertEquals(LanCredentialAction.REPLACE, pending.credentialAction)
        assertEquals(secretSentinel, pending.secret?.reveal())
        assertTrue(pending.hasTvName)
        assertEquals("bedroom", pending.tvName)
        pending.wipe()
        assertFalse(pending.secret?.reveal() == secretSentinel)

        val nowResp = JSONObject(handler.handleSyncNow("{}".toByteArray()))
        assertEquals(1, syncNowCalls)
        assertEquals("staged", nowResp.getString("state"))
        assertEquals("abc1234", nowResp.getString("fingerprintShort"))

        val discResp = JSONObject(handler.handleDisconnect("""{"keepChanges":false}""".toByteArray()))
        assertTrue(discResp.getBoolean("ok"))
        assertEquals("disabled", discResp.getString("state"))
        assertEquals(false, disconnectedKeep)
    }

    @Test
    fun parseSaveRejectsKeepWhenCredentialScopeMismatchesOrNoTokenStored() {
        val handler = newHandler()

        // Different GitHub repository cannot reuse the token stored for georgebuilds/home-config.
        val otherRepoBody = JSONObject()
            .put("enabled", true)
            .put("mode", "auto")
            .put("intervalMinutes", 15)
            .put(
                "source",
                JSONObject()
                    .put("kind", "github")
                    .put("owner", "georgebuilds")
                    .put("repo", "other-repo")
                    .put("ref", "main")
                    .put("path", "fleet.json"),
            )
            .put("credential", JSONObject().put("action", "keep"))
            .toString()
            .toByteArray(Charsets.UTF_8)
        assertThrowsIllegalArgument { handler.parseSave(otherRepoBody, sealKey) }

        // Same GitHub owner/repo with a different ref/path keeps the same credential scope and succeeds.
        val sameRepoBody = JSONObject()
            .put("enabled", true)
            .put("mode", "auto")
            .put("intervalMinutes", 15)
            .put(
                "source",
                JSONObject()
                    .put("kind", "github")
                    .put("owner", "georgebuilds")
                    .put("repo", "home-config")
                    .put("ref", "release")
                    .put("path", "tvs/office.json"),
            )
            .put("credential", JSONObject().put("action", "keep"))
            .toString()
            .toByteArray(Charsets.UTF_8)
        val sameRepoPending = handler.parseSave(sameRepoBody, sealKey)
        assertEquals(LanCredentialAction.KEEP, sameRepoPending.credentialAction)
        assertNull(sameRepoPending.secret)

        // When no token is stored, action == keep is rejected even on the same source.
        val noTokenHandler = newHandler(
            config = ProfileSyncConfig(enabled = true, source = githubSource, credential = StoredCredentialMeta.none()),
        )
        assertThrowsIllegalArgument { noTokenHandler.parseSave(sameRepoBody, sealKey) }
    }

    @Test
    fun syncConnectCommitterDefersSecretClearAndRollsBackReplacedTokensOnFailure() {
        val storedConfig = ProfileSyncConfig(
            enabled = true,
            mode = ProfileSyncMode.AUTO,
            intervalMinutes = 15,
            source = githubSource,
            credential = StoredCredentialMeta(StoredCredentialState.STORED, CredentialKind.GITHUB_FINE_GRAINED, 100L),
        )

        // 1. CLEAR + LayoutStore CHANGED must NEVER clear the existing token and must restore config + tvName.
        var secretCleared = false
        var savedConfig = storedConfig
        var savedTvName: String? = "office"
        val clearPending = PendingProfileSyncSave(
            enabled = true,
            mode = ProfileSyncMode.AUTO,
            intervalMinutes = 15,
            source = githubSource,
            credentialAction = LanCredentialAction.CLEAR,
            secret = null,
            hasTvName = true,
            tvName = "bedroom",
        )
        val clearChanged = SyncConnectCommitter.commit(
            pending = clearPending,
            previousConfig = storedConfig,
            oldTvName = "office",
            nowMs = 200L,
            readSecret = { SecretBox.ReadResult.Found(SyncSecret("old_tok".toCharArray())) },
            saveSecret = { _, _ -> fail("Should not save secret on CLEAR"); SecretBox.SaveResult.KeyUnavailable },
            clearSecret = { secretCleared = true },
            saveConfig = { savedConfig = it; true },
            setTvName = { savedTvName = it; true },
            applyLayout = { _, _ -> LayoutStore.Result.CHANGED },
            hasFetchedProfile = true,
            onCommitSucceeded = { fail("Should not run onCommitSucceeded on CHANGED") },
        )
        assertEquals(SyncConnectOutcome.CHANGED, clearChanged)
        assertFalse("Existing token must not be cleared on CHANGED", secretCleared)
        assertEquals(storedConfig, savedConfig)
        assertEquals("office", savedTvName)

        // 2. CLEAR + SAVED clears SecretBox only AFTER layout commit succeeds.
        val events = mutableListOf<String>()
        val clearOk = SyncConnectCommitter.commit(
            pending = clearPending,
            previousConfig = storedConfig,
            oldTvName = "office",
            nowMs = 200L,
            readSecret = { SecretBox.ReadResult.Absent },
            saveSecret = { _, _ -> SecretBox.SaveResult.KeyUnavailable },
            clearSecret = { events += "clearSecret" },
            saveConfig = { events += "saveConfig"; true },
            setTvName = { events += "setTvName"; true },
            applyLayout = { _, _ -> events += "applyLayout"; LayoutStore.Result.SAVED },
            hasFetchedProfile = true,
            onCommitSucceeded = { events += "onCommitSucceeded" },
        )
        assertEquals(SyncConnectOutcome.SAVED, clearOk)
        assertEquals(listOf("saveConfig", "setTvName", "applyLayout", "clearSecret", "onCommitSucceeded"), events)

        // 3. REPLACE (from no prior token) + LayoutStore CHANGED clears SecretBox so no unapplied token remains.
        val unconfigured = ProfileSyncConfig()
        var boxToken: String? = null
        var boxScope: String? = null
        val replaceFresh = PendingProfileSyncSave(
            enabled = true,
            mode = ProfileSyncMode.AUTO,
            intervalMinutes = 15,
            source = githubSource,
            credentialAction = LanCredentialAction.REPLACE,
            secret = SyncSecret("new_tok".toCharArray()),
            hasTvName = false,
            tvName = null,
        )
        val replaceFreshChanged = SyncConnectCommitter.commit(
            pending = replaceFresh,
            previousConfig = unconfigured,
            oldTvName = null,
            nowMs = 300L,
            readSecret = { SecretBox.ReadResult.Absent },
            saveSecret = { scope, s -> boxScope = scope; boxToken = s.reveal(); SecretBox.SaveResult.Saved(SecretBox.ProtectionLevel.HARDWARE) },
            clearSecret = { boxScope = null; boxToken = null },
            saveConfig = { true },
            setTvName = { true },
            applyLayout = { _, _ -> LayoutStore.Result.CHANGED },
            hasFetchedProfile = true,
            onCommitSucceeded = { fail("Should not succeed") },
        )
        assertEquals(SyncConnectOutcome.CHANGED, replaceFreshChanged)
        assertNull("Unapplied token must be cleared on rollback", boxToken)
        assertNull(boxScope)
        replaceFresh.wipe()

        // 4. REPLACE (over existing stored token) + LayoutStore FAILED restores prior token and scope.
        boxScope = githubSource.credentialScope()
        boxToken = "prior_tok"
        val newSource = GitHubSource("georgebuilds", "new-repo", "main", "home.json")
        val replaceExisting = PendingProfileSyncSave(
            enabled = true,
            mode = ProfileSyncMode.AUTO,
            intervalMinutes = 15,
            source = newSource,
            credentialAction = LanCredentialAction.REPLACE,
            secret = SyncSecret("replacement_tok".toCharArray()),
            hasTvName = false,
            tvName = null,
        )
        val replaceFailed = SyncConnectCommitter.commit(
            pending = replaceExisting,
            previousConfig = storedConfig,
            oldTvName = "office",
            nowMs = 400L,
            readSecret = { scope ->
                if (scope == boxScope && boxToken != null) SecretBox.ReadResult.Found(SyncSecret(boxToken!!.toCharArray()))
                else SecretBox.ReadResult.Absent
            },
            saveSecret = { scope, s -> boxScope = scope; boxToken = s.reveal(); SecretBox.SaveResult.Saved(SecretBox.ProtectionLevel.HARDWARE) },
            clearSecret = { boxScope = null; boxToken = null },
            saveConfig = { true },
            setTvName = { true },
            applyLayout = { _, _ -> LayoutStore.Result.FAILED },
            hasFetchedProfile = true,
            onCommitSucceeded = { fail("Should not succeed") },
        )
        assertEquals(SyncConnectOutcome.FAILED, replaceFailed)
        assertEquals(githubSource.credentialScope(), boxScope)
        assertEquals("prior_tok", boxToken)
        replaceExisting.wipe()

        // 5. REPLACE + KeyUnavailable aborts before touching config or layout.
        var configTouched = false
        var layoutTouched = false
        val replaceKeyFail = PendingProfileSyncSave(
            enabled = true,
            mode = ProfileSyncMode.AUTO,
            intervalMinutes = 15,
            source = githubSource,
            credentialAction = LanCredentialAction.REPLACE,
            secret = SyncSecret("tok".toCharArray()),
            hasTvName = false,
            tvName = null,
        )
        val keyUnavailable = SyncConnectCommitter.commit(
            pending = replaceKeyFail,
            previousConfig = unconfigured,
            oldTvName = null,
            nowMs = 500L,
            readSecret = { SecretBox.ReadResult.Absent },
            saveSecret = { _, _ -> SecretBox.SaveResult.KeyUnavailable },
            clearSecret = { fail("Should not clear") },
            saveConfig = { configTouched = true; true },
            setTvName = { true },
            applyLayout = { _, _ -> layoutTouched = true; LayoutStore.Result.SAVED },
            hasFetchedProfile = true,
            onCommitSucceeded = { fail("Should not succeed") },
        )
        assertEquals(SyncConnectOutcome.KEYSTORE_FAILED, keyUnavailable)
        assertFalse(configTouched)
        assertFalse(layoutTouched)
        replaceKeyFail.wipe()

        // 6. KEEP with mismatched scope fails safely without clearing SecretBox.
        val mismatchKeep = PendingProfileSyncSave(
            enabled = true,
            mode = ProfileSyncMode.AUTO,
            intervalMinutes = 15,
            source = newSource,
            credentialAction = LanCredentialAction.KEEP,
            secret = null,
            hasTvName = false,
            tvName = null,
        )
        val keepChanged = SyncConnectCommitter.commit(
            pending = mismatchKeep,
            previousConfig = storedConfig,
            oldTvName = "office",
            nowMs = 600L,
            readSecret = { SecretBox.ReadResult.Absent },
            saveSecret = { _, _ -> SecretBox.SaveResult.KeyUnavailable },
            clearSecret = { fail("Should not clear on mismatched KEEP") },
            saveConfig = { fail("Should not save config"); true },
            setTvName = { true },
            applyLayout = { _, _ -> fail("Should not apply layout"); LayoutStore.Result.SAVED },
            hasFetchedProfile = true,
            onCommitSucceeded = { fail("Should not succeed") },
        )
        assertEquals(SyncConnectOutcome.CHANGED, keepChanged)
    }

    @Test
    fun copyAsOverlaySnippetRoundTripsIntoFleetAndPrunesOverrideToClean() {
        val handler = newHandler()
        val stateJson = JSONObject(handler.buildStateJson())
        val snippetRaw = stateJson.getString("overlaySnippet")
        val snippetObj = JSONObject(snippetRaw)
        assertEquals("office", snippetObj.getString("id"))

        val matchObj = snippetObj.getJSONObject("match")
        val setObj = snippetObj.getJSONObject("set")
        val appearanceObj = setObj.getJSONObject("appearance")
        val itemsObj = setObj.getJSONObject("items")
        val parsedOverlay = DeviceOverlay(
            id = snippetObj.getString("id"),
            match = DeviceMatch(
                tvName = matchObj.optString("tvName").takeIf { it.isNotEmpty() },
                deviceCodename = matchObj.optString("deviceCodename").takeIf { it.isNotEmpty() },
            ),
            set = ProfilePatch(
                theme = HomeTheme.entries.first { it.value == appearanceObj.getString("theme") },
                items = buildMap {
                    val keys = itemsObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val itemObj = itemsObj.getJSONObject(k)
                        put(k, ItemPatch(label = FieldPatch.Set(itemObj.getString("label"))))
                    }
                },
            ),
        )

        // Commit the generated overlay snippet into the household fleet fixture and pull a new fingerprint.
        val updatedFleet = baseDoc.copy(
            meta = baseDoc.meta?.copy(revision = "2026-12-18.2"),
            devices = listOf(parsedOverlay),
        )
        val decision = ProfileSyncReconciler.decide(
            mode = ProfileSyncMode.AUTO,
            ledger = SyncLedger(
                appliedFingerprint = GitBlob.sha1("old".toByteArray()),
                dismissedFingerprint = null,
                sourceIdentity = githubSource.identity(),
            ),
            currentDoc = baseDoc,
            currentOverride = localOverride,
            remoteDoc = updatedFleet,
            remoteFingerprint = GitBlob.sha1("new-with-overlay".toByteArray()),
            identity = officeIdentity,
            emptyHome = false,
            panelSourcesChanged = false,
            holds = SyncHolds(),
            sourceIdentity = githubSource.identity(),
        )

        assertTrue("Expected AutoApply after committing overlay snippet, got $decision", decision is ReconcileDecision.AutoApply)
        val applied = decision as ReconcileDecision.AutoApply
        assertTrue("Expected local override to prune to empty, got ${applied.prunedOverride}", applied.prunedOverride.isEmpty)
        assertEquals(HomeTheme.HEARTH, FleetProfile.resolve(updatedFleet, officeIdentity).appearance.theme)
        assertEquals("Cinema", FleetProfile.resolve(updatedFleet, officeIdentity).labels["pkg:tv.example.movies"])
    }

    private fun assertThrowsIllegalArgument(block: () -> Unit) {
        try {
            block()
            fail("Expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
            // Expected.
        }
    }
}
