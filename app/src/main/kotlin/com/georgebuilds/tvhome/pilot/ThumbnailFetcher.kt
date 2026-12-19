package com.georgebuilds.tvhome.pilot

import com.georgebuilds.tvhome.core.HomeProfile
import com.georgebuilds.tvhome.core.ThumbnailRules
import com.georgebuilds.tvhome.core.ThumbnailSource
import com.georgebuilds.tvhome.core.profilesync.HttpCall
import com.georgebuilds.tvhome.core.profilesync.HttpReply
import com.georgebuilds.tvhome.core.profilesync.ProviderStep
import com.georgebuilds.tvhome.core.profilesync.SyncAssetResolver
import com.georgebuilds.tvhome.core.profilesync.SyncAttempt
import com.georgebuilds.tvhome.core.profilesync.SyncHttp
import com.georgebuilds.tvhome.core.profilesync.SyncSecret
import com.georgebuilds.tvhome.core.profilesync.SyncSource
import com.georgebuilds.tvhome.core.profilesync.Validators
import java.util.concurrent.Executors
import java.util.concurrent.Future

/**
 * Non-blocking fetcher for custom app tile thumbnails.
 *
 * Security & policy invariants:
 * - Repo-relative assets (`assets/...`) fetch ONLY from the active [SyncSource] repo/origin,
 *   attaching [SyncSecret] strictly via [SyncAssetResolver].
 * - RFC 1918 LAN URLs fetch strictly UNAUTHENTICATED via [OkHttpSyncTransport] (`Proxy.NO_PROXY`,
 *   zero redirects, 512 KiB cap).
 * - Local phone-editor uploads (`local:<sha256>`) never touch the network.
 * - Caps concurrency to 2 workers and at most 64 assets per profile.
 */
internal class ThumbnailFetcher internal constructor(
    private val cache: ThumbnailCache,
    private val transport: (HttpCall) -> HttpReply,
    private val normalizer: (ByteArray) -> ByteArray = ThumbnailDecoder::normalizeToWebp,
    private val userAgent: String = SyncHttp.userAgent("1.0"),
    private val allowDebugLoopback: Boolean = false,
) {
    data class FetchSummary(
        val fetched: Int,
        val notModified: Int,
        val skipped: Int,
        val failed: Int,
    )

    private val coordinator = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "mirror-thumb-coord").apply { isDaemon = true }
    }

    private val pool = Executors.newFixedThreadPool(MAX_CONCURRENT) { runnable ->
        Thread(runnable, "mirror-thumb-fetch").apply { isDaemon = true }
    }

    /**
     * Fetches and normalizes every remote/LAN thumbnail referenced by [profile] asynchronously,
     * pruning unpinned cache entries afterward and invoking [onAnyUpdated] if at least one asset
     * was written to disk.
     */
    fun prefetchAsync(
        profile: HomeProfile,
        undoProfile: HomeProfile?,
        syncSource: SyncSource?,
        secretCopy: SyncSecret?,
        cacheSyncId: String? = syncSource?.identity(),
        onAnyUpdated: () -> Unit = {},
    ) {
        coordinator.execute {
            try {
                val summary = fetchBlocking(
                    profile = profile,
                    undoProfile = undoProfile,
                    syncSource = syncSource,
                    secret = secretCopy,
                    cacheSyncId = cacheSyncId,
                )
                if (summary.fetched > 0) {
                    onAnyUpdated()
                }
            } finally {
                secretCopy?.wipe()
            }
        }
    }

    /** Synchronous fetch entry point used by [prefetchAsync] and JVM unit tests. */
    fun fetchBlocking(
        profile: HomeProfile,
        undoProfile: HomeProfile?,
        syncSource: SyncSource?,
        secret: SyncSecret?,
        cacheSyncId: String? = syncSource?.identity(),
    ): FetchSummary {
        val syncId = cacheSyncId ?: syncSource?.identity()
        val uniqueSources = profile.thumbnails.values
            .map { it.source }
            .distinct()
            .take(ThumbnailRules.MAX_THUMBNAILS)

        val pinnedKeys = buildSet {
            for (spec in profile.thumbnails.values) {
                add(ThumbnailCache.cacheKeyFor(spec.source, syncId))
            }
            if (undoProfile != null) {
                for (spec in undoProfile.thumbnails.values) {
                    add(ThumbnailCache.cacheKeyFor(spec.source, syncId))
                }
            }
        }
        val pinnedLocalIds = buildSet {
            for (spec in profile.thumbnails.values) {
                val parsed = ThumbnailRules.parseSource(spec.source)
                if (parsed is ThumbnailSource.LocalAsset) add(parsed.id)
            }
            if (undoProfile != null) {
                for (spec in undoProfile.thumbnails.values) {
                    val parsed = ThumbnailRules.parseSource(spec.source)
                    if (parsed is ThumbnailSource.LocalAsset) add(parsed.id)
                }
            }
        }

        val futures = mutableListOf<Future<AssetOutcome>>()
        for (source in uniqueSources) {
            futures += pool.submit<AssetOutcome> {
                fetchSingle(source, syncSource, syncId, secret, pinnedKeys)
            }
        }

        var fetched = 0
        var notModified = 0
        var skipped = 0
        var failed = 0
        for (future in futures) {
            when (runCatching { future.get() }.getOrDefault(AssetOutcome.FAILED)) {
                AssetOutcome.FETCHED -> fetched++
                AssetOutcome.NOT_MODIFIED -> notModified++
                AssetOutcome.SKIPPED -> skipped++
                AssetOutcome.FAILED -> failed++
            }
        }
        cache.prune(pinnedKeys, pinnedLocalIds)
        return FetchSummary(fetched = fetched, notModified = notModified, skipped = skipped, failed = failed)
    }

    private enum class AssetOutcome { FETCHED, NOT_MODIFIED, SKIPPED, FAILED }

    private fun fetchSingle(
        rawSource: String,
        syncSource: SyncSource?,
        syncId: String?,
        secret: SyncSecret?,
        pinnedKeys: Set<String>,
    ): AssetOutcome {
        val parsed = ThumbnailRules.parseSource(rawSource) ?: return AssetOutcome.SKIPPED
        val cacheKey = ThumbnailCache.cacheKeyFor(rawSource, syncId)
        val existingMeta = cache.metaFor(cacheKey)
        val hasCachedFile = existingMeta != null && cache.hasCachedFile(cacheKey)
        val validators = if (hasCachedFile) {
            Validators(etag = existingMeta.etag, blobId = existingMeta.blobId)
        } else {
            Validators()
        }
        val nowMs = System.currentTimeMillis()

        return when (parsed) {
            is ThumbnailSource.LocalAsset -> AssetOutcome.SKIPPED
            is ThumbnailSource.LanUrl -> {
                // Strictly unauthenticated LAN fetch; never passes SyncSecret.
                val startStep = SyncAssetResolver.startLanThumbnail(
                    lanUrl = parsed.raw,
                    validators = validators,
                    userAgent = userAgent,
                    allowDebugLoopback = allowDebugLoopback,
                )
                val call = (startStep as? ProviderStep.Request)?.call ?: return AssetOutcome.FAILED
                val reply = runCatching { transport(call) }.getOrNull() ?: return AssetOutcome.FAILED
                val outcomeStep = SyncAssetResolver.nextLanThumbnail(reply, validators, nowMs)
                handleTerminalStep(outcomeStep, cacheKey, pinnedKeys)
            }
            is ThumbnailSource.RepoAsset -> {
                val source = syncSource ?: return AssetOutcome.SKIPPED
                val attempt = SyncAttempt(
                    secret = secret,
                    validators = validators,
                    userAgent = userAgent,
                    nowMs = nowMs,
                    allowDebugLoopback = allowDebugLoopback,
                )
                var step = SyncAssetResolver.startRepoAsset(source, parsed.raw, attempt)
                var hops = 0
                while (step is ProviderStep.Request && hops < 3) {
                    hops++
                    val call = step.call
                    val reply = runCatching { transport(call) }.getOrNull() ?: return AssetOutcome.FAILED
                    step = SyncAssetResolver.nextRepoAsset(source, parsed.raw, call, reply, attempt)
                }
                handleTerminalStep(step, cacheKey, pinnedKeys)
            }
        }
    }

    private fun handleTerminalStep(
        step: ProviderStep,
        cacheKey: String,
        pinnedKeys: Set<String>,
    ): AssetOutcome = when (step) {
        is ProviderStep.NotModified -> AssetOutcome.NOT_MODIFIED
        is ProviderStep.Fetched -> {
            val normalized = runCatching { normalizer(step.bytes) }.getOrNull() ?: return AssetOutcome.FAILED
            cache.putCached(
                cacheKey = cacheKey,
                webpBytes = normalized,
                etag = step.validators.etag,
                blobId = step.validators.blobId,
                pinnedKeys = pinnedKeys,
            )
            AssetOutcome.FETCHED
        }
        is ProviderStep.Failed, is ProviderStep.Request -> AssetOutcome.FAILED
    }

    companion object {
        private const val MAX_CONCURRENT = 2
    }
}
