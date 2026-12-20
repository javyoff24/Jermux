package com.example.core.terminal

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import java.io.File

/**
 * Zero-permission Storage Access Framework (SAF) helper for `jermux setup-storage`
 * and `jermux storage list|import <name>`. Complies with Google Play storage policy
 * (no READ_EXTERNAL_STORAGE / MANAGE_EXTERNAL_STORAGE needed).
 */
class ShellStorageTools(
    private val context: Context?,
    private val homeDir: File
) {
    private val uriFile = File(homeDir, ".jermux_storage_uri")
    private val storageLinkDir = File(homeDir, "storage/shared")

    fun saveTreeUri(uri: Uri) {
        val ctx = context ?: return
        runCatching {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            ctx.contentResolver.takePersistableUriPermission(uri, flags)
        }
        uriFile.writeText(uri.toString(), Charsets.UTF_8)
        storageLinkDir.mkdirs()
    }

    fun getLinkedUri(): Uri? {
        if (!uriFile.exists()) return null
        val raw = runCatching { uriFile.readText(Charsets.UTF_8).trim() }.getOrNull().orEmpty()
        return raw.takeIf { it.isNotEmpty() }?.let { runCatching { Uri.parse(it) }.getOrNull() }
    }

    fun listShared(emit: (String, LineKind) -> Unit) {
        val ctx = context ?: run {
            emit("storage: Android context unavailable.", LineKind.STDERR); return
        }
        val treeUri = getLinkedUri() ?: run {
            emit("No shared folder linked yet. Run: jermux setup-storage", LineKind.SYSTEM); return
        }
        runCatching {
            val docId = DocumentsContract.getTreeDocumentId(treeUri)
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
            val proj = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE
            )
            val items = mutableListOf<String>()
            ctx.contentResolver.query(childrenUri, proj, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val name = c.getString(1) ?: continue
                    val mime = c.getString(2).orEmpty()
                    val size = c.getLong(3)
                    val isDir = mime == DocumentsContract.Document.MIME_TYPE_DIR
                    items.add(if (isDir) "\u001B[1;34m$name/\u001B[0m" else "$name (${size / 1024} KB)")
                }
            }
            if (items.isEmpty()) emit("(shared folder is empty)", LineKind.STDOUT)
            else items.sorted().forEach { emit("  $it", LineKind.STDOUT) }
        }.onFailure { err ->
            emit("storage list failed: ${err.message}. Try 'jermux setup-storage' again.", LineKind.STDERR)
        }
    }

    fun importFile(fileName: String, destDir: File, emit: (String, LineKind) -> Unit) {
        val ctx = context ?: run {
            emit("storage: Android context unavailable.", LineKind.STDERR); return
        }
        val treeUri = getLinkedUri() ?: run {
            emit("No shared folder linked yet. Run: jermux setup-storage", LineKind.SYSTEM); return
        }
        runCatching {
            val docId = DocumentsContract.getTreeDocumentId(treeUri)
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
            val proj = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME
            )
            var foundId: String? = null
            ctx.contentResolver.query(childrenUri, proj, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    if (c.getString(1) == fileName) {
                        foundId = c.getString(0)
                        break
                    }
                }
            }
            val targetDocId = foundId ?: error("'$fileName' not found in linked shared folder")
            val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, targetDocId)
            val outFile = File(destDir, fileName.substringAfterLast('/'))
            ctx.contentResolver.openInputStream(docUri)?.use { input ->
                outFile.outputStream().buffered().use { out -> input.copyTo(out) }
            } ?: error("Cannot open '$fileName'")
            emit("\u001B[32mImported ${outFile.name} (${outFile.length() / 1024} KB) -> ${outFile.parentFile?.name}/\u001B[0m", LineKind.STDOUT)
        }.onFailure { err ->
            emit("storage import failed: ${err.message}", LineKind.STDERR)
        }
    }
}
