package dev.loki.android.sync

import android.content.Context
import dev.loki.android.api.ApiException
import dev.loki.android.api.CommitResult
import dev.loki.android.api.LocalChange
import dev.loki.android.api.RemoteChange
import dev.loki.android.api.SyncApi
import dev.loki.android.data.Entry
import dev.loki.android.data.Mapping
import dev.loki.android.data.Store
import dev.loki.android.data.SyncIndex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.security.DigestInputStream
import java.security.MessageDigest

data class Outcome(
    val downloaded: Int = 0,
    val uploaded: Int = 0,
    val removed: Int = 0,
    val conflicts: Int = 0,
    val errors: List<String> = emptyList(),
    /** Synced files missing here whose deletion waits for the person. */
    val held: Int = 0,
) {
    fun summary(): String {
        val parts = buildList {
            if (held > 0) add("$held missing here; not deleted anywhere until you choose")
            if (downloaded > 0) add("$downloaded received")
            if (uploaded > 0) add("$uploaded sent")
            if (removed > 0) add("$removed removed")
            if (conflicts > 0) add("$conflicts conflict${if (conflicts == 1) "" else "s"} kept on the server")
            if (errors.isNotEmpty()) add("${errors.size} skipped: ${errors.first()}")
        }
        return if (parts.isEmpty()) "Up to date" else parts.joinToString(" · ")
    }
}

/**
 * Two-way sync of one server folder with one local directory.
 *
 * 1. Scan: files whose size or mtime moved since the last sync are hashed; files
 *    still being written (changed in the last few seconds) wait for the next pass.
 * 2. Pull: apply the server's change feed. A path changed on both sides keeps the
 *    local file and is pushed in step 3.
 * 3. Push: upload new content and commit it against the version last seen. Edits
 *    to synced files win with `overwrite` (the server keeps the other version as a
 *    conflict); files this device never synced use `stash`, so a stale directory
 *    can never replace newer saves.
 *
 * Nothing is lost on either path: the server keeps every displaced version.
 */
class SyncEngine(private val context: Context, private val store: Store) {

    suspend fun syncAll(): Map<String, Outcome> = lock.withLock {
        withContext(Dispatchers.IO) {
            store.mappings().associate { it.folderId to syncRecording(it) }
        }.also { synced.value++ }
    }

    suspend fun sync(folderId: String): Outcome? = lock.withLock {
        withContext(Dispatchers.IO) { store.mapping(folderId)?.let { syncRecording(it) } }
            .also { synced.value++ }
    }

    /**
     * Whether any mapped folder has a settled local change since its last sync:
     * a file added, removed, or with a new size or mtime. Only lists directories,
     * so it is cheap enough to ask every few seconds.
     */
    suspend fun localChanges(): Boolean = withContext(Dispatchers.IO) {
        if (lock.isLocked) return@withContext false
        val now = System.currentTimeMillis()
        store.mappings().any { mapping ->
            runCatching {
                val index = SyncIndex.load(store.indexFile(mapping.folderId))
                val local = LocalTree(context.contentResolver, mapping.treeUri).scan()
                val settled = local.values.filter { now - it.mtime >= SETTLE_MS }
                // Missing files already waiting for a decision do not count as new changes.
                val missing = index.entries.count { (path, e) -> e.hash != null && path !in local }
                settled.any { file -> index.entries[file.path].let { it?.hash == null || it.size != file.size || it.mtime != file.mtime } } ||
                    (missing > 0 && missing != mapping.held)
            }.getOrDefault(false)
        }
    }

    private fun syncRecording(mapping: Mapping): Outcome {
        val outcome = try {
            syncFolder(mapping)
        } catch (e: ApiException) {
            val message = when (e.code) {
                "unknown_folder" -> "This folder was deleted on the server."
                "unauthorized" -> "This device was signed out. Pair it again."
                else -> e.message ?: "Sync failed."
            }
            store.recordResult(mapping.copy(lastSync = System.currentTimeMillis(), lastResult = message, failed = true))
            return Outcome(errors = listOf(message))
        } catch (e: Exception) {
            val message = when (e) {
                is SecurityException -> "Access to the local folder was lost. Choose it again."
                is FolderUnavailableException -> e.message!!
                is IOException -> "Could not reach the server: ${e.message}"
                else -> e.message ?: e.toString()
            }
            store.recordResult(mapping.copy(lastSync = System.currentTimeMillis(), lastResult = message, failed = true))
            return Outcome(errors = listOf(message))
        }
        if (outcome.held > 0 && mapping.held == 0) Alerts.missingFiles(context, outcome.held)
        store.recordResult(
            mapping.copy(lastSync = System.currentTimeMillis(), lastResult = outcome.summary(), failed = outcome.errors.isNotEmpty() || outcome.held > 0, held = outcome.held),
            applied = mapping.decision,
        )
        return outcome
    }

    private fun syncFolder(mapping: Mapping): Outcome {
        val api = store.api()
        val maxFile = runCatching { api.quota().maxFileBytes }.getOrDefault(Long.MAX_VALUE)
        val tree = LocalTree(context.contentResolver, mapping.treeUri)
        val indexFile = store.indexFile(mapping.folderId)
        val index = SyncIndex.load(indexFile)
        // Stopping, re-choosing, or signing out mid-sync deletes the index; never write it back.
        fun saveIndex() { store.whileCurrent(mapping) { index.save(indexFile) } }
        val run = Run(api, tree, index, context.cacheDir)

        // 1. Scan.
        var local = tree.scan()
        run.local = local
        val now = System.currentTimeMillis()
        val hashes = mutableMapOf<String, String>()
        val dirty = mutableSetOf<String>()
        val unsettled = mutableSetOf<String>()
        for ((path, file) in local) {
            val known = index.entries[path]
            if (known?.hash != null && known.size == file.size && known.mtime == file.mtime) continue
            if (now - file.mtime < SETTLE_MS) {
                unsettled += path
                continue
            }
            val hash = tree.hash(file)
            hashes[path] = hash
            if (hash == known?.hash) {
                index.entries[path] = known.copy(size = file.size, mtime = file.mtime)
            } else {
                dirty += path
            }
        }
        if (mapping.decision == DeletionGuard.RESTORE) {
            // Forget the missing files so the full feed brings them back here.
            index.entries.entries.removeAll { (path, e) -> e.hash != null && path !in local }
            index.cursor = 0
        }
        val deleted = index.entries.filter { (path, e) -> e.hash != null && path !in local }.keys.toMutableSet()
        val synced = index.entries.count { it.value.hash != null }
        val hold = mapping.decision != DeletionGuard.DELETE && DeletionGuard.suspicious(deleted.size, synced)

        // 2. Pull.
        var since = index.cursor
        do {
            val feed = api.changes(mapping.folderId, since)
            if (feed.reset) {
                // The server was restored: versions are unknown, contents still compare.
                index.entries.replaceAll { _, e -> e.copy(version = 0) }
            }
            for (change in feed.changes) {
                val path = change.path
                val known = index.entries[path]
                if ((known != null && known.version == change.version) || path in unsettled) continue
                when (path) {
                    in dirty -> if (hashes[path] == change.hash) {
                        val file = local.getValue(path)
                        index.entries[path] = Entry(change.version, change.hash, file.size, file.mtime)
                        dirty -= path
                    }
                    in deleted -> {
                        deleted -= path
                        if (change.hash == null) index.entries[path] = Entry(change.version, null, 0, 0) else run.download(change)
                    }
                    else -> when {
                        // A save written since the scan outlives the deletion; the next pass sends it.
                        change.hash == null && run.changedSinceScan(path) -> Unit
                        change.hash == null -> {
                            if (path in local) {
                                tree.delete(path)
                                run.removed++
                            }
                            index.entries[path] = Entry(change.version, null, 0, 0)
                        }
                        path in local && known?.hash == change.hash -> index.entries[path] = known.copy(version = change.version)
                        else -> run.download(change)
                    }
                }
            }
            since = feed.seq
            index.cursor = since
            saveIndex()
        } while (feed.more)
        local = tree.scan()
        run.local = local

        // 3. Push.
        val overwrite = mutableListOf<LocalChange>()
        val stash = mutableListOf<LocalChange>()
        val deletes = mutableListOf<LocalChange>()
        for (path in dirty) {
            val file = local[path] ?: continue
            val hash = hashes.getValue(path)
            if (file.size > maxFile) {
                run.errors += "$path is larger than this server allows"
                continue
            }
            try {
                if (!api.hasBlob(hash)) api.uploadBlob(hash, file.size) { tree.open(file) }
            } catch (e: ApiException) {
                // Changed while uploading, too large, or over quota: try again next pass.
                run.errors += "$path: ${e.message}"
                continue
            }
            val known = index.entries[path]
            val change = LocalChange(path, known?.version ?: 0, hash, file.size, file.mtime / 1000)
            if (known?.hash != null) overwrite += change else stash += change
        }
        // Too many files gone at once: keep them on the server until the person decides.
        if (hold) run.held = deleted.size
        else for (path in deleted) {
            deletes += LocalChange(path, index.entries.getValue(path).version, null, 0, now / 1000)
        }
        for ((changes, mode) in listOf(overwrite to "overwrite", stash to "stash", deletes to "reject")) {
            for (batch in changes.chunked(500)) {
                val sent = batch.associateBy { it.path }
                for (result in api.commit(mapping.folderId, batch, mode)) {
                    val change = sent.getValue(result.path)
                    when (result) {
                        is CommitResult.Ok -> {
                            index.entries[result.path] = if (change.hash == null) {
                                Entry(result.version, null, 0, 0)
                            } else {
                                val file = local.getValue(result.path)
                                Entry(result.version, change.hash, file.size, file.mtime)
                            }
                            run.uploaded++
                        }
                        is CommitResult.Stashed -> {
                            run.conflicts++
                            result.current?.takeIf { it.hash != null }?.let { run.download(it) }
                        }
                        // A deletion raced a newer edit; the next pull brings the edit back.
                        is CommitResult.Conflict -> Unit
                        is CommitResult.Rejected -> run.errors += "${result.path}: ${result.error}"
                    }
                }
                saveIndex()
            }
        }
        // Overwrites that displaced a newer server version count as conflicts too.
        run.conflicts += overwrite.count { index.entries[it.path]?.version?.let { v -> v > it.baseVersion + 1 } == true }
        saveIndex()
        return Outcome(run.downloaded, run.uploaded, run.removed, run.conflicts, run.errors, run.held)
    }

    private class Run(val api: SyncApi, val tree: LocalTree, val index: SyncIndex, val cache: File) {
        /** The directory as last scanned; a download may only replace what this describes. */
        var local: Map<String, LocalFile> = emptyMap()
        var downloaded = 0
        var uploaded = 0
        var removed = 0
        var conflicts = 0
        var held = 0
        val errors = mutableListOf<String>()

        /**
         * Writes a server version locally. It is received into the app's cache and
         * checked against its hash first, so a damaged transfer never touches a save.
         */
        /** Whether an emulator saved, created, or removed [path] since the last scan. */
        fun changedSinceScan(path: String): Boolean {
            val seen = local[path] ?: return tree.current(path) != null
            val now = tree.stat(seen) ?: return true
            return now.size != seen.size || now.mtime != seen.mtime
        }

        fun download(change: RemoteChange) {
            val hash = change.hash ?: return
            val staged = File.createTempFile("blob", null, cache)
            try {
                val digest = MessageDigest.getInstance("SHA-256")
                api.downloadBlob(hash) { input -> staged.outputStream().use { DigestInputStream(input, digest).copyTo(it, 64 * 1024) } }
                val received = digest.digest().joinToString("") { "%02x".format(it) }
                if (received != hash) throw IOException("${change.path} arrived damaged; it will be fetched again.")
                // Never replace a save written mid-sync: the next pass resolves it as
                // a conflict. Checked at the last moment, leaving only a brief window.
                if (changedSinceScan(change.path)) return
                val file = tree.write(change.path) { out -> staged.inputStream().use { it.copyTo(out, 64 * 1024) } }
                index.entries[change.path] = Entry(change.version, hash, file.size, file.mtime)
                downloaded++
            } finally {
                staged.delete()
            }
        }
    }

    companion object {
        /** Emulators write saves in bursts; wait until a file has been still this long. */
        const val SETTLE_MS = 3_000L
        private val lock = Mutex()

        /** Counts finished syncs, wherever they ran, so the screen can show the results. */
        val synced = MutableStateFlow(0L)
    }
}
