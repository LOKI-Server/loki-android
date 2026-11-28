package dev.loki.android.sync

import java.io.IOException

/**
 * The synced folder could not be read: an SD card that is out, a folder that was
 * moved, or storage that is not mounted yet. A sync stops before it changes
 * anything, so a missing folder never looks like an empty one.
 */
class FolderUnavailableException(cause: Throwable? = null) :
    IOException("This folder can't be read right now. If it is on an SD card, check that the card is in. Nothing was synced or deleted.", cause)

/**
 * Decides when deletions found by a scan are too many to send without asking.
 * Losing a whole folder at once usually means the storage went away, not that
 * the person deleted every save.
 */
object DeletionGuard {
    /** Deleting this many files at once is always confirmed first. */
    const val MANY = 50

    /** Whether deleting [deleting] of the folder's [synced] files needs the person's say-so. */
    fun suspicious(deleting: Int, synced: Int): Boolean = when {
        deleting <= 0 -> false
        deleting >= MANY -> true
        // Every synced file is gone.
        synced >= 2 && deleting >= synced -> true
        // Most of a folder is gone.
        deleting >= 5 && deleting * 2 > synced -> true
        else -> false
    }

    /** What the person chose for files a sync found missing. */
    const val RESTORE = "restore"
    const val DELETE = "delete"
}
