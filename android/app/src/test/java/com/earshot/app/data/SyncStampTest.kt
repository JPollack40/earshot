package com.earshot.app.data

import org.junit.Assert.assertEquals
import org.junit.Test

class SyncStampTest {
    private val now = 1_800_000_000_000

    @Test fun `episodes read when subscribing are older than any real change`() {
        assertEquals(SyncStamp.UNTOUCHED, SyncStamp.forNewEpisode(share = true, inInbox = false, subscribing = true, now = now))
    }

    @Test fun `the newest one put in New Episodes counts as changed now`() {
        assertEquals(now, SyncStamp.forNewEpisode(share = true, inInbox = true, subscribing = true, now = now))
    }

    @Test fun `new episodes found by a refresh count as changed now`() {
        assertEquals(now, SyncStamp.forNewEpisode(share = true, inInbox = false, subscribing = false, now = now))
    }

    @Test fun `episodes that are not uploaded have no time`() {
        assertEquals(0L, SyncStamp.forNewEpisode(share = false, inInbox = false, subscribing = true, now = now))
    }
}
