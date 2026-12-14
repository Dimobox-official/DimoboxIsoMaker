package com.dimobox.isomaker

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns

/** Чтение выбранных пользователем файлов и папок через Storage Access Framework. */
object DocScanner {

    fun scanFile(ctx: Context, uri: Uri): IsoNode {
        var name: String? = null
        var size = -1L
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                name = c.getString(0)
                if (!c.isNull(1)) size = c.getLong(1)
            }
        }
        if (size < 0) size = measure(ctx, uri)
        return IsoNode(name ?: uri.lastPathSegment?.substringAfterLast('/') ?: "file", false, uri, size)
    }

    private fun measure(ctx: Context, uri: Uri): Long {
        try {
            ctx.contentResolver.openAssetFileDescriptor(uri, "r")?.use { if (it.length >= 0) return it.length }
        } catch (_: Exception) { }
        var total = 0L
        ctx.contentResolver.openInputStream(uri)?.use { inp ->
            val buf = ByteArray(1 shl 16)
            while (true) { val n = inp.read(buf); if (n < 0) break; total += n }
        }
        return total
    }

    fun scanTree(ctx: Context, treeUri: Uri, onProgress: (Int) -> Unit = {}): IsoNode {
        val rootId = DocumentsContract.getTreeDocumentId(treeUri)
        var rootName = "folder"
        ctx.contentResolver.query(
            DocumentsContract.buildDocumentUriUsingTree(treeUri, rootId),
            arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null
        )?.use { if (it.moveToFirst()) rootName = it.getString(0) ?: rootName }
        val root = IsoNode(rootName, true)
        var count = 0
        fun walk(node: IsoNode, docId: String) {
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
            val proj = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE,
            )
            val subdirs = ArrayList<Pair<IsoNode, String>>()
            ctx.contentResolver.query(childrenUri, proj, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getString(0)
                    val name = c.getString(1) ?: id
                    val isDir = c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR
                    if (isDir) {
                        val d = IsoNode(name, true)
                        node.children.add(d)
                        subdirs.add(d to id)
                    } else {
                        val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id)
                        val size = if (c.isNull(3)) measure(ctx, uri) else c.getLong(3)
                        node.children.add(IsoNode(name, false, uri, size))
                        if (++count % 50 == 0) onProgress(count)
                    }
                }
            }
            for ((d, id) in subdirs) walk(d, id)
        }
        walk(root, rootId)
        return root
    }
}
