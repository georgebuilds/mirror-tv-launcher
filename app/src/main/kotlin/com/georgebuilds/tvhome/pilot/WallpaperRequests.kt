package com.georgebuilds.tvhome.pilot

/** The accepted image and the connection and screen lifetimes that authorize serving it. */
internal data class WallpaperSelection(val key: String, val connection: Long, val screen: Long)

/** Used under the sync commit lock. An explicit pull gets a fresh response even during a fetch. */
internal class WallpaperRequests {
    class Request(val selection: WallpaperSelection, val onlyMissing: Boolean) {
        val cancellation = OkHttpSyncTransport.CancellationHandle()
        internal var followUp = false
    }

    @Volatile private var current: Request? = null

    /** Screen events can cancel the old transport without taking the publication lock. */
    fun cancelBeforeScreen(screen: Long) {
        current?.takeIf { it.selection.screen < screen }?.cancellation?.cancel()
    }

    fun enqueue(selection: WallpaperSelection, manual: Boolean, onlyMissing: Boolean): Request? {
        val running = current
        if (running?.selection == selection) {
            if (manual) running.followUp = true
            return null
        }
        invalidate()
        return Request(selection, onlyMissing).also { current = it }
    }

    fun invalidateUnless(selection: WallpaperSelection?) {
        if (current?.selection != selection) invalidate()
    }

    fun invalidate() {
        current?.cancellation?.cancel()
        current = null
    }

    fun owns(request: Request): Boolean = current === request

    fun finish(request: Request): Boolean {
        if (!owns(request)) return false
        current = null
        return request.followUp
    }
}
