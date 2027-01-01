package com.georgebuilds.tvhome.pilot

import com.georgebuilds.tvhome.core.profilesync.HttpCall
import com.georgebuilds.tvhome.core.profilesync.HttpReply
import com.georgebuilds.tvhome.core.profilesync.ProviderStep
import com.georgebuilds.tvhome.core.profilesync.SyncAssetResolver
import com.georgebuilds.tvhome.core.profilesync.SyncAttempt
import com.georgebuilds.tvhome.core.profilesync.SyncError
import com.georgebuilds.tvhome.core.profilesync.SyncHttp
import com.georgebuilds.tvhome.core.profilesync.SyncSource

internal fun fetchSyncImage(
    source: SyncSource,
    path: String,
    attempt: SyncAttempt,
    transport: (HttpCall) -> HttpReply,
    maxBytes: Int = SyncHttp.MAX_BYTES,
): ProviderStep {
    var step = SyncAssetResolver.startRepoAsset(source, path, attempt)
    repeat(3) {
        val call = (step as? ProviderStep.Request)?.call ?: return step
        val reply = runCatching { transport(call) }.getOrNull() ?: return ProviderStep.Failed(SyncError.Offline)
        step = SyncAssetResolver.nextRepoAsset(source, path, call, reply, attempt, maxBytes)
    }
    return step
}
