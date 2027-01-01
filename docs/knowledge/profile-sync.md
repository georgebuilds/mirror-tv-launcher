---
type: reference
title: "Profile Sync core domain and protocols"
description: "Pure JVM Profile Sync sources, providers, shared URL policy, git blob fingerprinting, scheduling math, and QR-fragment token sealing."
tags: [android-tv, profile-sync, gitops, security]
---

# Profile Sync core domain and protocols

The `com.georgebuilds.tvhome.core.profilesync` package in `:core` defines the pure JVM domain types, validation rules, provider step machines, backoff math, and LAN token-sealing primitives for pull-based **Profile Sync**. Because `:core` stays free of Android, OkHttp, and JSON-parser dependencies while enforcing 100% JaCoCo line and branch coverage, all protocol logic is verified independently before app transport, Keystore storage, reconciliation, and UI land in subsequent changes. See [pilot architecture](pilot.md) and [offline layout profiles](layout-profile.md) for the surrounding launcher design.

## Source abstraction and credential isolation

A remote source is represented by the sealed `SyncSource` hierarchy and `SyncSourceKind` (`github`, `gitlab`, `http`):

- `GitHubSource(owner, repo, ref, path)`: pulls a raw file from `https://api.github.com`.
- `GitLabSource(baseUrl = "https://gitlab.com", project, ref, path)`: pulls from GitLab.com or a self-hosted HTTPS GitLab instance.
- `HttpSource(url, auth = HttpAuth.None)`: pulls from any HTTPS URL or an unauthenticated private RFC 1918 LAN HTTP endpoint.

`SyncSource` never carries credentials. Every source exposes a credential-free `label()` for display, a canonical `identity()` for reconciliation ledger scoping, and a canonical `credentialScope()` for Android Keystore AAD binding. For `HttpSource`, query parameter values are redacted in `label()` and replaced by a short SHA-256 digest in `identity()` so signed URL tokens are never persisted or displayed.

Tokens travel separately inside `SyncSecret`, backed by a wipeable `CharArray` whose `toString()` always returns `"SyncSecret(***)"`. `SyncRedaction.credentialKind()` inspects only well-known prefixes (`github_pat_`, `ghp_`, `glpat-`, or `other`) so metadata can record token type without retaining any secret characters. `HttpCall.toString()` omits all headers and redacts query values and userinfo via `SyncRedaction.url()`.

`HttpAuth` supports `None`, `Bearer` (`Authorization: Bearer <secret>`), and `Header(name)`. Custom header names must consist of RFC 7230 token characters (1 to 64 characters) and must not match the transport denylist (`host`, `cookie`, `content-length`, `transfer-encoding`, `connection`, `accept-encoding`, `user-agent`, or any `if-*` header, case-insensitively).

`SyncSourceRules` validates GitHub owners (`[A-Za-z0-9](?:[A-Za-z0-9-]{0,38})`), repository names (`[A-Za-z0-9._-]{1,100}`, excluding `.` and `..`), Git refs (1 to 255 characters without `..`, whitespace, ISO control characters, `~^:?*[\`, or a leading `-`), relative `.json` paths (1 to 512 characters without empty, `.`, or `..` segments), and GitLab project IDs or `group/.../project` paths. `SyncSourceRules.parseBlobUrl()` parses pasted GitHub and GitLab `/blob/` URLs into validated source fields.

## Shared URL policy (`RemoteUrlPolicy`)

`RemoteUrlPolicy` in `:core` centralizes URL validation for both Profile Sync sources and LAN panel endpoints (`PanelJson.source` delegates to `RemoteUrlPolicy.panelSource()` while preserving exact panel validation rules and messages):

- `https://` is permitted to public DNS names (at least two LDH labels, non-numeric TLD, at most 253 characters) or reachable unicast IPv4 literals (rejecting `0.0.0.0/8`, link-local `169.254.0.0/16`, and `224.0.0.0/4` and above).
- `http://` is permitted only to canonical RFC 1918 IPv4 literals via `PrivateIpv4` (`10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`).
- Credentials are never permitted over plain `http://`: any credentialed source or `HttpSource` with `HttpAuth != None` requires `https://`.
- Userinfo (`user@host`), fragments (`#...`), and `.` or `..` path segments are always rejected. Query strings are allowed only when explicitly opted in (`HttpSource`).
- Loopback (`127.0.0.0/8`, `localhost`, `*.localhost`) is rejected unless the caller enables `allowDebugLoopback` for local instrumentation servers.

## Pluggable providers and step engine

Each provider implements `SyncProvider<S>` as a pure state machine returning `ProviderStep` (`Request`, `NotModified`, `Fetched`, or `Failed`). `SyncProviders` dispatches by `SyncSource` subtype, and `SyncEngine.run()` executes at most 3 HTTP steps against an injected transport callback:

- **GitHub (`GitHubProvider`)**: sends `GET https://api.github.com/repos/{owner}/{repo}/contents/{encodedPath}?ref={encodedRef}` with `User-Agent`, `Accept: application/vnd.github.raw+json`, `X-GitHub-Api-Version: 2022-11-28`, optional `Authorization: Bearer <token>`, and optional `If-None-Match`.
- **GitLab (`GitLabProvider`)**: uses a two-step flow. Step 1 sends `HEAD {baseUrl}/api/v4/projects/{encodedProject}/repository/files/{encodedPath}?ref={encodedRef}` with optional `PRIVATE-TOKEN` and `If-None-Match`. If the reply is `304` or `X-Gitlab-Blob-Id` matches the stored `Validators.blobId`, it short-circuits to `NotModified`; otherwise Step 2 sends `GET .../raw?ref={encodedRef}`.
- **Generic HTTP(S) (`HttpProvider`)**: sends `GET {url}` with optional `If-None-Match`, `If-Modified-Since`, and configured `HttpAuth`.

Shared HTTP rules in `SyncHttp` enforce the 512 KiB body cap (`MAX_BYTES`, matching `LayoutProfile`), reject redirects (`301`, `302`, `303`, `307`, `308` map to `SyncError.Redirected` so credentials cannot leak cross-host), and map `401` to `Auth`, `403`/`429` with `Retry-After` or exhausted `X-RateLimit-Remaining` / `RateLimit-Remaining` to `RateLimited` (clamped to 24 hours; non-rate-limit `403` maps to `Auth`), `404`/`410` to `NotFound`, and other non-success codes to `Server`. Error bodies are ignored and never retained.

## Provider-agnostic fingerprint (`GitBlob`)

`GitBlob.sha1(bytes)` computes the standard Git blob SHA-1 digest (`sha1("blob <length>\u0000" + bytes)`) in lowercase hex, with `GitBlob.short()` returning the first 7 characters. This matches both GitHub's blob SHA and GitLab's `X-Gitlab-Blob-Id`, allowing consistent change detection and commit lookup (`git log --find-object`) across every provider. The empty byte array hashes to `e69de29bb2d1d6434b8b29ae775ad8c2e48c5391`.

## Scheduling and backoff math

`SyncSchedule` and `SyncBackoff` compute pure millisecond timings without reading a system clock:

- Allowed periodic intervals (`INTERVAL_MINUTES`): `0` (wake and resume only), `5`, `15` (default), `30`, and `60` minutes.
- Home resume debounce: 2 minutes (`RESUME_DEBOUNCE_MS`). Manual **Sync now** floor: 10 seconds (`MANUAL_FLOOR_MS`).
- Wake retry ladder after `SCREEN_ON`: 10 s initial wait for Wi-Fi re-association, followed by 30 s and 90 s offline retries (`WAKE_DELAYS_MS`).
- Failure backoff (`SyncBackoff.afterFailure()`):
  - `Offline`, `Timeout`, and `Server` climb `1, 2, 4, 8, 16, 32, 60` minutes with +-20% jitter from an injected uniform random value in `[0, 1)`.
  - `RateLimited` waits until `max(untilMs, nowMs)`.
  - `Auth`, `NotFound`, and `Redirected` wait `4x` the configured interval (or 60 minutes when wake-only).
  - `Invalid` and `TooLarge` wait for the next regular interval (or `null` when wake-only).
  - `NeedsCredential` returns `null` until the user updates the token.

## QR-fragment LAN token seal (`SyncSeal`)

Because the **Edit on your phone** LAN page is served over plain HTTP, browsers do not expose `crypto.subtle`. `SyncSeal` provides a pure JVM Encrypt-then-MAC primitive using `javax.crypto.Mac("HmacSHA256")` to protect read-only tokens against passive LAN sniffing:

- The TV generates a 128-bit key (`KEY_BYTES = 16`), encodes it as 22 canonical unpadded base64url characters, and appends `#k=<key>` to the QR URL fragment (never transmitted over HTTP).
- Wire format (version 1), encoded as canonical unpadded base64url: `nonce (16 bytes) || ciphertext (n bytes) || tag (32 bytes)`, with `n <= 4096`.
- Keystream block `i` (0-based): `HMAC-SHA256(key, "ctr" || nonce || uint32be(i))`, XORed with the plaintext.
- Authentication tag: `HMAC-SHA256(key, "mac" || nonce || ciphertext)`, verified in constant time with `MessageDigest.isEqual()`.
- `SyncSeal.unsealSecret()` decodes strict UTF-8 directly into a `SyncSecret` and wipes intermediate buffers.
- Deterministic cross-runtime test vectors live in `core/src/test/resources/profilesync/seal-vectors.tsv` so the browser JavaScript implementation can verify byte-identical sealing and unsealing.

## Device-local credential storage (`SecretBox`)

`:app` stores read-only sync tokens strictly device-local in `SecretBox` with zero added runtime dependencies:

- Lazily generates an AndroidKeyStore AES-256 GCM key (`alias = "mirror.sync.credential.v1"`, `PURPOSE_ENCRYPT | PURPOSE_DECRYPT`, `BLOCK_MODE_GCM`, `ENCRYPTION_PADDING_NONE`, randomized encryption enabled, with no user-authentication or lock-screen requirement so lockscreen-free TVs work reliably).
- Encrypts with `AES/GCM/NoPadding`, provider-generated 12-byte IV, 128-bit authentication tag, and GCM AAD bound to `"mirror-sync-v1|" + sourceIdentity` (`SyncSource.credentialScope()`) so ciphertext cannot be replayed against a different source.
- Writes `0x01 || iv (12 bytes) || ciphertext+tag` atomically via `android.util.AtomicFile` to `noBackupFilesDir/sync/credential.bin` with private `0600` file mode inside a `0700` directory.
- Decrypts into a strict UTF-8 `CharArray` wrapped in `SyncSecret` and wipes intermediate plaintext, IV, and ciphertext byte buffers.
- Reports `ProtectionLevel` (`HARDWARE`, `SOFTWARE`, or `UNKNOWN`) using `KeyInfo.securityLevel` on API 31+ (`TRUSTED_ENVIRONMENT`, `STRONGBOX`, `SOFTWARE`) and `KeyInfo.isInsideSecureHardware` on API 26 to 30.
- Enforces zero plaintext fallback: key-generation failures return `SaveResult.KeyUnavailable` without writing anything, and decryption failures (missing alias, invalidated key, AAD mismatch, or corrupt blob) delete both `credential.bin` and the Keystore alias and return `ReadResult.NeedsReentry`. `clear()` deletes both the blob file and Keystore alias.

## Device-local config store and hardened backup rules

`ProfileSyncConfigStore` isolates non-secret sync configuration from `HomeProfile` and `LayoutStore`:

- Persists JSON schema version `1` (`v`, `enabled`, `mode`, `intervalMinutes`, `source`, `credential`) in dedicated SharedPreferences `"sync"`. Credential metadata records only `state` (`none`, `stored`, `needs_reentry`), prefix-detected `kind`, and `savedAt`, never any characters of the token. Corrupt payloads or unsupported schema versions degrade safely to an unconfigured default.
- Manages the staged remote profile body at `noBackupFilesDir/sync/staged.json` with atomic temp-file fsync+rename writes, 512 KiB (`SyncHttp.MAX_BYTES`) enforcement on both write and read, and clean removal.
- Both `app/src/main/res/xml/pilot_data_extraction.xml` (`<cloud-backup>` and `<device-transfer>`) and `app/src/main/res/xml/pilot_backup_rules.xml` (`android:fullBackupContent`) exclude `sharedpref`, `file`, `database`, `root`, and `external` alongside `android:allowBackup="false"`. `scripts/check-variant-apks.py` asserts these packaged backup exclusion rules and the exact `{INTERNET, ACCESS_LOCAL_NETWORK}` permission set across all four debug and release APKs.

## OkHttp sync transport (`OkHttpSyncTransport`)

`OkHttpSyncTransport` bridges `:core`'s `SyncEngine` to OkHttp 5.3.2 without adding dependencies or `android.util.Log` calls:

- Uses a dedicated `OkHttpClient` with `followRedirects(false)`, `followSslRedirects(false)`, `retryOnConnectionFailure(false)`, 5 s connect / 10 s read / 15 s call timeouts, `ConnectionPool(0, 1, SECONDS)`, no disk cache, and no logging interceptors.
- Routes RFC 1918 LAN targets and loopback directly via `Proxy.NO_PROXY`, while delegating public HTTPS hosts to the system `ProxySelector`.
- Enforces the 512 KiB body cap on `200` responses via `Content-Length` and streaming `source.request(MAX_BYTES + 1L)` after OkHttp's transparent gzip decompression. Non-200 and `HEAD` responses never read or retain server response bodies.
- Maps transport failures cleanly to `SyncError.Timeout`, `SyncError.Offline`, and `SyncError.TooLarge` via `SyncTransportFailure` without capturing raw exception text or server bodies, and supports immediate per-call cancellation (`CancellationHandle`) as well as `cancelAll()` for screen-off and disconnect flows.

## Override-layer reconciliation (`ProfileSyncReconciler`)

`ProfileSyncReconciler` in `:core` implements the pure state machine over the [device-local override layer](fleet-profile.md) at 100% JaCoCo line and branch coverage:

- **Noop guards**: returns `Noop` when `remoteFingerprint` matches `appliedFingerprint` (so **Undo last change** sticks and validator churn is ignored) or `dismissedFingerprint` (so skipped updates do not nag until a newer commit arrives). Changing the source identity resets ledger scoping so the new source goes through first-sync review.
- **UI holds**: returns `Defer` whenever `ProfileScreen` is resumed, Preview is open, the phone-editor LAN server is listening, or Home Hold-OK reorder is active, replaying the fetched update automatically once holds clear.
- **Key-aware conflict detection and convergence**: prunes `currentOverride` against `FleetProfile.resolve(remoteDoc, identity)` first so commits that adopt a TV's local overrides converge cleanly without false conflicts, then intersects `FleetProfile.changedKeys(currentResolved, remoteResolved)` with the remaining overridden keys (evaluating `ITEMS` per individual target key across `label`, `thumbnail`, and `showLabel`).
- **Mandatory staging guards**: stages instead of auto-applying for `FIRST_SYNC` (`appliedFingerprint == null`), `CONFLICTING_OVERRIDES`, `EMPTY_HOME`, `PANEL_SOURCES_CHANGED` (any added panel or modified panel `source` URL), `THUMBNAIL_SOURCES_CHANGED` (any added or changed LAN thumbnail URL), and `REVIEW_MODE`. Clean, non-conflicting updates in `Automatic` mode return `AutoApply(prunedOverride)` and trigger non-blocking background `ThumbnailFetcher` sync for custom tile thumbnails via `SyncAssetResolver` (keeping `SyncSecret` strictly isolated to repo-relative sync assets and never sending credentials to RFC 1918 LAN URLs).
- **Home wallpaper**: Fetches the active profile's `appearance.wallpaper.source` via the same repo or origin, credential, path, and redirect rules as repo-relative thumbnails. Mirror fetches it after applying a profile or using **Sync now**, and tries missing images on Home when sync is enabled. **Sync now** picks up changed image bytes at the same path. A conditional background pull that finds the profile unchanged leaves the cached image in place. Wallpaper uses the existing profile approval and conflict rules.
- **Three conflict choices and overlay snippets**: `resolveConflictChoice()` implements `Use the repo version` (drop conflicting keys, keep non-conflicting overrides, prune), `Keep my changes on top` (apply remote document and keep pruned override), and `Not now` (record `dismissedFingerprint`). `overlaySnippetJson()` emits a ready-to-paste matched `DeviceOverlay` JSON object (or base patch JSON when no overlay matches) for promoting local drift back into Git.

## Atomic sync ledger and coordinator (`LayoutStore` & `ProfileSyncCoordinator`)

`LayoutStore` stores the Profile Sync ledger inside the existing `"layout"` SharedPreferences file under its process-wide `transaction {}` lock so profile updates and ledger commits happen atomically in one `commit()` (with full rollback on disk write failure):

- Ledger keys: `sync/applied` (`{fingerprint, at, sourceIdentity}`), `sync/validators` (`{etag, lastModified, blobId, sourceIdentity}`), `sync/dismissed` (fingerprint string), `sync/status` (enums, timestamps, and short blob refs only; never server error bodies or tokens), and `sync/staged` (`{fingerprint, fetchedAt, reason, conflicts, conflictingLabelKeys, sourceIdentity}`; the staged body lives in `noBackupFilesDir/sync/staged.json`).
- `applyRemote()` performs compare-and-set over `StoredSlot`, arms single-level Undo with the previous `{document, override}`, bumps the panel cache revision, records `sync/applied`, and clears `sync/dismissed` and `sync/staged` atomically.
- Couch edits (`saveOrder`, `saveAppearance`, `saveVisibility`, `saveAmbient`) and phone editor sends (`applyPatch`) persist into `active.override` without rewriting `active.document` when Profile Sync is enabled (keeping `active.document` aligned with the remote Git blob and pruning overrides that return to remote values), while continuing to fold eagerly when Profile Sync is off. `discardOverrides()`, `resolveSyncDisable()`, and `clearSyncLedger()` handle override cleanup and disconnect atomically.

`ProfileSyncCoordinator` is a lazy `applicationContext` singleton running on a dedicated `HandlerThread` with zero new permissions, no WorkManager, and no foreground service:

- **Triggers**: `HomeScreen.onResume` (2-minute debounce with coalescing), dynamic `ACTION_SCREEN_ON` / `ACTION_SCREEN_OFF` receiver (10 s wake delay for Wi-Fi re-association after Android 14 Energy Mode standby with 30 s and 90 s offline retries before `SyncBackoff`; `SCREEN_OFF` cancels in-flight calls and timers), interactive-only `Handler.postDelayed` periodic ticks (`0` wake-only, `5`, `15`, `30`, `60` min), and manual **Sync now** (10 s floor, unconditional fetch without `If-None-Match`).
- **Cancellation and disconnect**. Each pull owns a connection version. Fetch and reconciliation run outside the commit lock. The coordinator checks that version under the same lock it uses to commit validators, staged updates, replay state, status, and remote applies. Disconnect invalidates the version before cleanup, so a late result cannot write after disconnect or after reconnecting to the same source. Screen-off cancellation can preserve a fetched update for replay within the current connection. Staged choices also check the connection, staged update, and reviewed local layout. Disconnect records the Keep or Discard choice before cleanup and resolves those overrides in the same layout write that records completion for that disconnect. If credential or config cleanup fails, **Retry Disconnect** preserves later edits and their Undo while finishing cleanup. Disconnect folds any surviving overrides into the active and Undo documents. The recorded boundary and the original choice survive a restart.
- **Permissions and validation**: enforces `ACCESS_LOCAL_NETWORK` on API 37+ only for plain `http://` RFC 1918 sources (never requesting it for HTTPS-only sources), validates every fetched payload strictly via `LayoutProfile.read()` before reconciling (leaving Home unchanged on invalid files), and exposes a strictly `FLAG_DEBUGGABLE`-gated `files/debug-sync-seed.json` hook for emulator and instrumentation verification.

## TV UI surfaces (`HomeScreen`, `HomeView`, `ProfileScreen`)

Profile Sync defaults strictly to **Off** across both `foss` and `play` flavors:

- **Home**: silent on the happy path; displays an application-context Toast (`Home updated from <Provider>. Undo in Layout profile.`) when a remote update auto-applies while Home is resumed, and adds a quiet secondary line on the **Layout profile** rail control when an update is staged (`Update waiting`) or requires user action (`Sync needs attention`) without altering D-pad focus contracts.
- **Layout profile (`PROFILE SYNC` section)**: pure D-pad controls with zero on-TV token typing and `ACCESSIBILITY_LIVE_REGION_POLITE` on the status line: **Sync source** (opens **Edit on your phone** directly on the **Profile Sync** tab via `#tab=sync&k=<key>`), **Status** (fleet name, `meta.revision`, short blob SHA, and calm actionable error guidance), **Sync now**, **Review update** (staged Preview with fleet header, conflict list, `Use the repo version`, `Keep my changes on top`, `Not now`, and `See on Home`), **Unsynced changes on this TV** (`Discard my changes` and `Copy as overlay on phone`, opening the phone editor on the **Profile Sync** tab), **Mode** (`Automatic` / `Always review`), **Check every** (`Wake only` / `5 min` / `15 min` / `30 min` / `60 min`), **Pause sync** (asks once to keep or discard overrides when dirty), and **Disconnect** (clears `SecretBox`, config, and `sync/` ledger while keeping the active Home layout).

## Phone editor `Profile Sync` tab and LAN routes

**Connect preview on TV.** On a phone handoff, Layout profile checks the source on a separate network worker. The existing timeout still applies and local layout actions remain available while checking. The review records the current stored layout slot and TV identity when it opens. A newer request, dismissal, leaving the screen, or a change to the connection, credential status, or staged update invalidates the preview. Apply requires those inputs to match and rechecks them under the coordinator's commit lock. A stored layout change requires a fresh review even when Home looks the same. When the screen resumes during an authorized Apply, its menu refreshes when the save settles.

**Edit on your phone** adds a fourth **Profile Sync** tab backed by session-authenticated LAN endpoints under `/t/<token>/profile-sync*` (`LanTransferHttp` in `:core` and `ProfileSyncLanHandler` / `LanTransferServer` in `:app`), preserving `Host`, `Origin`, `Sec-Fetch-Site`, idle-window extension, validation error limits, and an 8 KiB POST body cap:

- **QR-fragment seal transport**: each LAN session generates a fresh 128-bit `SyncSeal` key and appends `#k=<22-char base64url>` (or `#tab=sync&k=<key>` when launched from **Sync source** or **Copy as overlay on phone**; at most 87 bytes, within `QrCode`'s 106-byte Version 6-M limit). The browser's first-party `sync-seal.js` (SHA-256 + HMAC-SHA256 CTR Encrypt-then-MAC, verified byte-for-byte against `core/src/test/resources/profilesync/seal-vectors.tsv` without `crypto.subtle`) strips `location.hash` immediately via `history.replaceState` and keeps the seal key in `sessionStorage` only. When a phone joins via the typed 8-character code without the QR fragment key, token entry stays disabled (`Scan the QR code on the TV to send a token`) while public repositories and unauthenticated LAN HTTP sources remain usable.
- **Routes**:
  - `GET /t/<token>/profile-sync.json`: returns configured state, source, write-only credential metadata (`state`, `kind`, `savedAt`, `protection`), status, `thisTv` (`tvName`, `deviceCodename`, `matchedOverlay`), `unsyncedKeys`, `overlaySnippet`, and `sealing: true`, never including secret characters.
  - `POST /t/<token>/profile-sync/test` (non-terminal): unseals any submitted token, validates and fetches live without saving, and returns `{ok, http, error, fingerprintShort, bytes, changes, unavailable}` using the same Kotlin comparison as **Preview layout**. The test compares the current TV layout with the fetched profile resolved for the requested TV name and retains all local overrides that still differ from the fetched values. Staged TV review previews the repo choice by dropping conflicting overrides. The test leaves the layout and sync settings intact and sends no secrets in the response.
  - `POST /t/<token>/profile-sync/save` (terminal handoff): unseals any submitted token strictly in memory, closes the LAN session, and opens the on-TV trust-approval Preview (`Connect this TV to <source label>?`) so `SecretBox`, `ProfileSyncConfigStore`, `tvName`, and the initial remote profile commit atomically only on explicit remote **Apply** (and wipe the in-memory secret on **Cancel** or Activity destruction).
  - `POST /t/<token>/profile-sync/now` (non-terminal): triggers an immediate manual sync check from the phone and returns `{state, fingerprintShort, error}`.
  - `POST /t/<token>/profile-sync/disconnect` (non-terminal): disconnects immediately (supporting `keepChanges`), clearing `SecretBox`, config, and `sync/*` ledger while keeping Home unchanged.
- **Phone controls and `Copy as overlay`**: includes provider selection (`Off`, `GitHub`, `GitLab`, `HTTPS URL` with helper text `or a private LAN address (http://192.168.x.x)`), smart GitHub/GitLab `/blob/` URL paste parsing, live-validated `This TV name` (`tvName`) beside read-only `Device codename`, write-only `Read-only access token (saved on this TV only)` with `Replace`/`Remove` actions, mode/interval selectors, **Test connection**, **Save to TV**, **Sync now**, **Disconnect**, and an **Unsynced changes on this TV** card with one-tap **Copy as overlay** (including a plain-HTTP clipboard fallback). Committing the generated overlay snippet into the household fleet file prunes local overrides to empty on the next pull.
