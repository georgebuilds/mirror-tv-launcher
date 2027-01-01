package com.georgebuilds.tvhome.pilot

import com.georgebuilds.tvhome.core.profilesync.HttpCall
import com.georgebuilds.tvhome.core.profilesync.SyncTransportFailure
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class WallpaperRequestsTest {
    @Test fun invalidationCancelsEvenBeforeAnObsoleteCallAttaches() {
        val requests = WallpaperRequests()
        val active = WallpaperSelection("wallpaper", 2, 3)
        for (replacement in listOf(active.copy(connection = 4), active.copy(screen = 4), active.copy(key = "new"), null)) {
            val obsolete = checkNotNull(requests.enqueue(active, manual = false, onlyMissing = true))
            requests.invalidateUnless(replacement)
            assertFalse(requests.owns(obsolete))
            assertTrue(obsolete.cancellation.isCancelled)
            assertThrows(SyncTransportFailure::class.java) {
                OkHttpSyncTransport().execute(HttpCall("GET", "https://example.test/image.webp", emptyList()), obsolete.cancellation)
            }
        }
    }

    @Test fun overlappingManualPullsGetOneForcedFollowUp() {
        val requests = WallpaperRequests()
        val selection = WallpaperSelection("wallpaper", 2, 3)
        val missing = checkNotNull(requests.enqueue(selection, manual = false, onlyMissing = true))
        repeat(2) {
            assertNull(requests.enqueue(selection, manual = false, onlyMissing = true))
            assertNull(requests.enqueue(selection, manual = true, onlyMissing = false))
        }
        assertTrue(requests.finish(missing))
        assertFalse(requests.finish(missing))
        val followUp = checkNotNull(requests.enqueue(selection, manual = true, onlyMissing = false))
        assertFalse(followUp.onlyMissing)
        assertFalse(requests.finish(followUp))
    }
}
