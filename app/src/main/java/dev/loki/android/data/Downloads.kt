package dev.loki.android.data

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import dev.loki.android.api.FileShare
import dev.loki.android.api.FilesApi
import dev.loki.android.sync.LocalTree
import java.io.File
import java.io.IOException

/** Progress across a whole download: bytes done and bytes in total. */
typealias Progress = (Long, Long) -> Unit

/**
 * Downloads whole folders from shares. Every file is verified against its SHA-256
 * in the app's cache before it reaches the chosen location. Calls block.
 */
class Downloads(context: Context, private val api: FilesApi) {
    private val resolver: ContentResolver = context.contentResolver
    private val cache = File(context.cacheDir, "downloads")

    /**
     * Downloads the folder at [path] into a new folder of the same name inside the
     * directory [tree] the person chose, and returns its name. If the download
     * fails or is cancelled, the new folder is removed again.
     */
    fun downloadFolder(share: FileShare, path: String, tree: Uri, progress: Progress): String {
        val manifest = api.manifest(share.id, path)
        val name = safeName(path.substringAfterLast('/').ifEmpty { share.name })
        if (LocalTree(resolver, tree).child(name) != null) {
            throw IOException("A folder named $name is already there. Choose another place, or remove it first.")
        }
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val created = DocumentsContract.createDocument(resolver, parent, DocumentsContract.Document.MIME_TYPE_DIR, name)
            ?: throw IOException("Could not create $name there.")
        try {
            val local = LocalTree(resolver, tree, DocumentsContract.getDocumentId(created))
            val total = manifest.entries.sumOf { if (it.directory) 0 else it.size }
            var done = 0L
            for (entry in manifest.entries.sortedBy { it.path }) {
                if (entry.directory) {
                    local.mkdirs(entry.path)
                    continue
                }
                val staged = api.download(share.id, FilesApi.member(path, entry.path), cache, entry.file) { received, _ ->
                    progress(done + received, total)
                }
                try {
                    staged.inputStream().use { input -> local.write(entry.path) { out -> input.copyTo(out, BUFFER) } }
                } finally {
                    staged.delete()
                }
                done += entry.size
            }
        } catch (e: Throwable) {
            // The folder is new, so nothing of the person's is lost by removing it.
            runCatching { DocumentsContract.deleteDocument(resolver, created) }
            throw e
        }
        return name
    }

    companion object {
        private const val BUFFER = 64 * 1024

        /** A name every documents provider accepts. */
        fun safeName(name: String): String =
            name.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim().trimEnd('.').take(180).ifEmpty { "Download" }
    }
}
