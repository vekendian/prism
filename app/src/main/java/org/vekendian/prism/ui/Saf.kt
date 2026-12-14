package org.vekendian.prism.ui

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import java.io.File

/**
 * Import helpers for the Storage Access Framework.
 *
 * The engine works on real paths, so a picked folder or document is mirrored
 * into app-private storage first. DocumentsContract is used directly, which
 * keeps the app free of the documentfile dependency.
 */
object Saf {

    /** Copies a picked folder tree into `cacheDir/<destName>`; returns its path. */
    fun copyTreeToLocal(context: Context, treeUri: Uri, destName: String): String? {
        return try {
            val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
            val destDir = File(context.cacheDir, destName)
            if (destDir.exists()) destDir.deleteRecursively()
            if (!destDir.mkdirs()) return null
            if (copyTreeRecursive(context, treeUri, rootDocId, destDir)) destDir.absolutePath else null
        } catch (e: Exception) {
            null
        }
    }

    private fun copyTreeRecursive(
        context: Context,
        treeUri: Uri,
        parentDocId: String,
        destDir: File
    ): Boolean {
        val resolver = context.contentResolver
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val cursor = resolver.query(
            childrenUri,
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE
            ),
            null, null, null
        ) ?: return false

        cursor.use {
            while (it.moveToNext()) {
                val docId = it.getString(0) ?: continue
                val name = it.getString(1) ?: continue
                val mime = it.getString(2)
                val isDir = DocumentsContract.Document.MIME_TYPE_DIR == mime
                val outFile = File(destDir, name)

                if (isDir) {
                    if (!outFile.exists() && !outFile.mkdirs()) return false
                    if (!copyTreeRecursive(context, treeUri, docId, outFile)) return false
                } else {
                    val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                    val input = resolver.openInputStream(docUri) ?: return false
                    input.use { source ->
                        outFile.outputStream().use { target -> source.copyTo(target) }
                    }
                }
            }
        }
        return true
    }

    /** Copies a picked document into a cache file, keeping a .zip suffix. */
    fun copyDocumentToLocal(context: Context, uri: Uri): File? {
        return try {
            val displayName = displayName(context, uri) ?: "import.zip"
            val fileName = if (displayName.lowercase().endsWith(".zip")) displayName else "$displayName.zip"
            val dest = File(context.cacheDir, "prism_import_${System.currentTimeMillis()}_$fileName")
            val input = context.contentResolver.openInputStream(uri) ?: return null
            input.use { source ->
                dest.outputStream().use { target -> source.copyTo(target) }
            }
            dest
        } catch (e: Exception) {
            null
        }
    }

    private fun displayName(context: Context, uri: Uri): String? = try {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    } catch (e: Exception) {
        null
    }
}
