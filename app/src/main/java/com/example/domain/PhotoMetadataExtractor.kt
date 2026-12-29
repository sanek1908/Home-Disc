package com.example.domain

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.OpenableColumns
import com.example.data.security.SmbSecurityValidator
import com.example.data.smb.TransferProblem
import com.example.data.smb.TransferRules
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.FileNotFoundException

data class LocalPhotoMetadata(
    val uri: String, val fileName: String, val sizeBytes: Long, val lastModifiedMillis: Long
)

/** Called on the IO dispatcher. No EXIF read is needed to choose Фото or Видео. */
class PhotoMetadataExtractor(context: Context) {
    private val resolver = context.contentResolver

    fun extractMetadata(uri: Uri): LocalPhotoMetadata {
        var name: String? = null
        var size = 0L
        var modified = 0L
        // Some Android photo pickers do not implement DocumentsContract columns.
        fun query(fields: Array<String>) {
            resolver.query(uri, fields, null, null, null)?.use { cursor ->
                if (!cursor.moveToFirst()) return
                fun text(field: String) = cursor.getColumnIndex(field).takeIf { it >= 0 }?.let(cursor::getString)
                name = text(OpenableColumns.DISPLAY_NAME)
                size = text(OpenableColumns.SIZE)?.toLongOrNull() ?: 0L
                modified = text(Document.COLUMN_LAST_MODIFIED)?.toLongOrNull() ?: 0L
            }
        }
        try {
            query(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE, Document.COLUMN_LAST_MODIFIED))
        } catch (_: IllegalArgumentException) {
            query(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE))
        }
        if (size <= 0L) size = resolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: 0L
        val safeName = name?.takeIf { it.isNotBlank() } ?: run {
            val ext = android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(resolver.getType(uri))
                ?: throw TransferProblem("Не удалось определить тип файла.")
            "Media_${System.currentTimeMillis()}.$ext"
        }
        return LocalPhotoMetadata(uri.toString(), safeName, size, modified)
    }

    /** One query per directory instead of separate provider calls for every property. */
    suspend fun visitAlbum(tree: Uri, accept: suspend (List<LocalPhotoMetadata>) -> Unit) {
        val folders = ArrayDeque<String>()
        val seen = hashSetOf<String>()
        folders.add(DocumentsContract.getTreeDocumentId(tree))
        val fields = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED)
        val batch = mutableListOf<LocalPhotoMetadata>()
        val context = currentCoroutineContext()
        while (folders.isNotEmpty()) {
            context.ensureActive()
            val id = folders.removeFirst()
            if (!seen.add(id)) continue
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id)
            val cursor = resolver.query(children, fields, null, null, null)
                ?: throw FileNotFoundException("Альбом недоступен")
            cursor.use {
                val idColumn = it.getColumnIndexOrThrow(Document.COLUMN_DOCUMENT_ID)
                val nameColumn = it.getColumnIndexOrThrow(Document.COLUMN_DISPLAY_NAME)
                val mimeColumn = it.getColumnIndexOrThrow(Document.COLUMN_MIME_TYPE)
                val sizeColumn = it.getColumnIndex(Document.COLUMN_SIZE)
                val dateColumn = it.getColumnIndex(Document.COLUMN_LAST_MODIFIED)
                while (it.moveToNext()) {
                    context.ensureActive()
                    val child = it.getString(idColumn) ?: continue
                    val name = it.getString(nameColumn) ?: continue
                    if (name.startsWith('.')) continue
                    if (it.getString(mimeColumn) == Document.MIME_TYPE_DIR) {
                        folders.add(child)
                    } else if (SmbSecurityValidator.isSupportedPhotoName(name)) {
                        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, child)
                        val length = if (sizeColumn >= 0 && !it.isNull(sizeColumn)) it.getLong(sizeColumn) else -1
                        val time = if (dateColumn >= 0 && !it.isNull(dateColumn)) it.getLong(dateColumn) else 0
                        // Ignore a camera file while the provider still reports zero bytes.
                        if (length == 0L) continue
                        batch.add(if (length < 0L) extractMetadata(uri) else
                            LocalPhotoMetadata(uri.toString(), name, length, time))
                        if (batch.size == 128) {
                            accept(batch.toList())
                            batch.clear()
                        }
                    }
                }
            }
        }
        if (batch.isNotEmpty()) accept(batch)
    }

    suspend fun computeSha256(uri: Uri): String {
        val input = resolver.openInputStream(uri) ?: throw FileNotFoundException()
        return input.use { TransferRules.digest(it) }
    }
}
