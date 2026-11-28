package dev.loki.android.sync

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeletionGuardTest {
    @Test fun everyday_deletions_go_through() {
        assertFalse(DeletionGuard.suspicious(0, 0))
        assertFalse(DeletionGuard.suspicious(0, 400))
        // Deleting the only save, or one of a few.
        assertFalse(DeletionGuard.suspicious(1, 1))
        assertFalse(DeletionGuard.suspicious(1, 3))
        assertFalse(DeletionGuard.suspicious(4, 6))
        assertFalse(DeletionGuard.suspicious(10, 100))
    }

    @Test fun losing_the_folder_is_held() {
        // An SD card that went away: everything vanishes.
        assertTrue(DeletionGuard.suspicious(2, 2))
        assertTrue(DeletionGuard.suspicious(312, 312))
        // Most of the folder.
        assertTrue(DeletionGuard.suspicious(5, 8))
        // Many files, whatever the share.
        assertTrue(DeletionGuard.suspicious(DeletionGuard.MANY, 10_000))
    }
}
