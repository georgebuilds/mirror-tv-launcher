package com.georgebuilds.tvhome.pilot

import com.georgebuilds.tvhome.core.HomeWallpaper
import com.georgebuilds.tvhome.core.profilesync.HttpCall
import com.georgebuilds.tvhome.core.profilesync.HttpReply
import com.georgebuilds.tvhome.core.profilesync.ProviderStep
import com.georgebuilds.tvhome.core.profilesync.SyncAttempt
import com.georgebuilds.tvhome.core.profilesync.SyncSource

internal class WallpaperFetcher(
    private val cache: WallpaperCache,
    private val transport: (HttpCall) -> HttpReply,
) {
    fun fetch(
        source: SyncSource,
        wallpaper: HomeWallpaper,
        attempt: SyncAttempt,
        publish: (() -> Boolean) -> Boolean = { it() },
    ): Boolean {
        val result = fetchSyncImage(source, wallpaper.source, attempt, transport, WallpaperDecoder.MAX_BYTES)
        val bytes = (result as? ProviderStep.Fetched)?.bytes ?: return false
        if (ThumbnailDecoder.detectFormat(bytes, WallpaperDecoder.MAX_BYTES) == null) return false
        return runCatching {
            cache.stage(WallpaperCache.key(WallpaperCache.sourceKey(source), wallpaper.source), bytes, publish)
        }.getOrDefault(false)
    }
}
