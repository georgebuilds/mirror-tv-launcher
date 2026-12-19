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
