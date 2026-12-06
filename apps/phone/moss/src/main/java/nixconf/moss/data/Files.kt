package nixconf.moss.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import nixconf.moss.model.FileEntry

/**
 * File names in folders the user picked with Android's folder picker (decision 14B): no "All
 * files access", only the folders granted. Walked when the drawer opens (at most every 10 min),
 * never in the background; kept in memory only.
 */
class Files(private val context: Context) {
    private var at = 0L

    /** The folders' names, for Settings. */
    fun folderName(uri: Uri): String = try {
        val doc = DocumentsContract.buildDocumentUriUsingTree(uri, DocumentsContract.getTreeDocumentId(uri))
        context.contentResolver.query(doc, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: uri.lastPathSegment.orEmpty()
    } catch (e: Exception) {
        uri.lastPathSegment.orEmpty()
    }

    /** Keeps read access to a picked folder across reboots. */
    fun keep(uri: Uri) {
        context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    fun release(uri: Uri) {
        runCatching { context.contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    }

    fun stale(now: Long) = now - at > 10 * 60_000L

    /** Every file under [trees], [MAX_DEPTH] folders deep at most, [MAX_FILES] in all; dot names skipped. */
    suspend fun index(trees: List<Uri>, now: Long): List<FileEntry> = withContext(Dispatchers.IO) {
        at = now
        val out = ArrayList<FileEntry>()
        for (tree in trees) {
            val root = try {
                DocumentsContract.getTreeDocumentId(tree)
            } catch (e: Exception) {
                continue
            }
            walk(tree, root, folderName(tree), 0, out)
            if (out.size >= MAX_FILES) break
        }
        out
    }

    private fun walk(tree: Uri, docId: String, folder: String, depth: Int, out: MutableList<FileEntry>) {
        if (depth > MAX_DEPTH || out.size >= MAX_FILES) return
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
        val cols = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
        val subdirs = ArrayList<Pair<String, String>>()
        try {
            context.contentResolver.query(children, cols, null, null, null)?.use { c ->
                while (c.moveToNext() && out.size < MAX_FILES) {
                    val id = c.getString(0) ?: continue
                    val name = c.getString(1) ?: continue
                    if (name.startsWith(".")) continue
                    val mime = c.getString(2)
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        subdirs += id to name
                    } else {
                        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)
                        out += FileEntry(uri.toString(), name, folder, mime)
                    }
                }
            }
        } catch (e: Exception) {
            return // revoked or unreadable: skip this folder
        }
        for ((id, name) in subdirs) walk(tree, id, name, depth + 1, out)
    }

    companion object {
        const val MAX_DEPTH = 4
        const val MAX_FILES = 5000
    }
}
