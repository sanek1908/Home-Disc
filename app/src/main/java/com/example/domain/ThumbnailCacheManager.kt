package com.example.domain

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import com.example.data.preferences.SmbConnectionConfig
import com.example.data.smb.SmbClientGateway
import com.example.data.smb.SmbRemoteItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest


import com.example.data.preferences.Login
import com.example.data.security.SmbSecurityValidator
import com.example.data.smb.TransferProblem
import com.example.data.smb.TransferRules
import java.io.OutputStream
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

class ThumbnailCacheManager(private val context: Context, private val smbGateway: SmbClientGateway) {
    private val thumbsDir = File(context.cacheDir, "smb_thumbs")
    private val originalsDir = File(context.cacheDir, "smb_originals")
    private val slots = Semaphore(3)
    private val locks = Array(32) { Mutex() }
    private val writes = AtomicInteger()

    private fun cacheKey(config: SmbConnectionConfig, item: SmbRemoteItem): String {
        val raw = "${config.storageId}|${config.serverGuid}|${item.relativePath}|${item.sizeBytes}|${item.lastModifiedMillis}"
        return MessageDigest.getInstance("SHA-256").digest(raw.toByteArray()).take(16).joinToString("") { "%02x".format(it) }
    }

    private fun mutex(key: String) = locks[key.hashCode() and 31]
    private fun original(key: String, item: SmbRemoteItem) =
        File(originalsDir, "$key.${item.name.substringAfterLast('.').lowercase()}")

    private suspend fun originalLocked(
        key: String, login: Login, item: SmbRemoteItem, progress: (Long) -> Unit, previewTarget: File? = null
    ): File {
        val file = original(key, item)
        if (file.isFile && file.length() == item.sizeBytes && file.length() > 0) {
            file.setLastModified(System.currentTimeMillis())
            return file
        }
        trim(originalsDir, (192L * 1024 * 1024 - item.sizeBytes).coerceAtLeast(0L), file)
        return smbGateway.downloadFile(login, item, file, progress, previewTarget)
    }

    suspend fun getOrFetchThumbnail(login: Login, item: SmbRemoteItem): File = withContext(Dispatchers.IO) {
        val key = cacheKey(login.config, item)
        val thumb = File(thumbsDir, "$key.jpg")
        if (thumb.isFile && thumb.length() > 0L) return@withContext thumb
        slots.withPermit {
            mutex(key).withLock {
                if (thumb.isFile && thumb.length() > 0L) return@withLock thumb
                thumbsDir.mkdirs()
                val tmp = File.createTempFile("preview", ".tmp", thumbsDir)
                try {
                    if (item.sizeBytes > SmbSecurityValidator.MAX_PHOTO_SIZE_BYTES)
                        throw TransferProblem("Слишком большой файл для миниатюры.")
                    val source = originalLocked(key, login, item, {}, tmp)
                    if (source != tmp) createDownsampledThumbnail(source, tmp, 400)
                    currentCoroutineContext().ensureActive()
                    if (!tmp.renameTo(thumb)) throw IOException("Кэш недоступен")
                    if (writes.incrementAndGet() % 20 == 1) trim(thumbsDir, 48L * 1024 * 1024, thumb)
                    thumb
                } finally { tmp.delete() }
            }
        }
    }

    suspend fun getOrFetchOriginal(
        login: Login, item: SmbRemoteItem, progress: (Long) -> Unit = {}
    ): File = withContext(Dispatchers.IO) {
        val key = cacheKey(login.config, item)
        mutex(key).withLock { originalLocked(key, login, item, progress) }
    }

    suspend fun saveOriginalToDeviceGallery(
        login: Login, item: SmbRemoteItem, progress: (Long) -> Unit = {}
    ): String = withContext(Dispatchers.IO) {
        require(SmbSecurityValidator.sanitizeFileName(item.name) == item.name)
        val video = SmbSecurityValidator.videoMime(item.name)
        val folder = if (video != null) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES
        val mime = video ?: android.webkit.MimeTypeMap.getSingleton()
            .getMimeTypeFromExtension(item.name.substringAfterLast('.').lowercase()) ?: "image/jpeg"
        val local = original(cacheKey(login.config, item), item)
        val root = context.getExternalFilesDir(null)
        if (root != null && item.sizeBytes > android.os.StatFs(root.path).availableBytes - 8L * 1024 * 1024)
            throw TransferProblem("На телефоне мало места. Освободите место и повторите.")
        suspend fun copyInto(out: OutputStream) {
            val cached = if (local.isFile && local.length() == item.sizeBytes)
                runCatching { local.inputStream() }.getOrNull() else null
            if (cached == null) smbGateway.downloadInto(login, item, out, progress)
            else cached.use {
                TransferRules.copyChecked(it, out, item.sizeBytes, null) { written, _, _ -> progress(written) }
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, item.name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, "$folder/Home Disc")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val collection = if (video != null) MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            val uri = resolver.insert(collection, values) ?: throw TransferProblem("Не удалось создать файл в галерее.")
            try {
                val out = resolver.openOutputStream(uri) ?: throw TransferProblem("Нет доступа к памяти телефона.")
                out.use { copyInto(it) }
                currentCoroutineContext().ensureActive()
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                if (resolver.update(uri, values, null, null) < 1) throw TransferProblem("Не удалось показать файл в галерее.")
            } catch (e: Exception) {
                runCatching { resolver.delete(uri, null, null) }
                throw e
            }
            "$folder/Home Disc"
        } else {
            val dir = File(context.getExternalFilesDir(folder) ?: throw IOException(), "Home Disc")
            dir.mkdirs()
            val name = TransferRules.target(item.name) { candidate ->
                if (File(dir, candidate).exists()) com.example.data.smb.FileMatch.DIFFERENT else com.example.data.smb.FileMatch.MISSING
            }.name
            val dest = File(dir, name)
            if (!dest.createNewFile()) throw TransferProblem("Не удалось сохранить файл. Повторите.")
            try {
                dest.outputStream().use { copyInto(it) }
                currentCoroutineContext().ensureActive()
                dest.absolutePath
            } catch (e: Exception) {
                dest.delete()
                throw e
            }
        }
    }

    private fun trim(dir: File, max: Long, except: File) {
        val files = dir.listFiles()?.filter { it.isFile && it != except && !it.name.endsWith(".tmp") } ?: return
        var total = files.sumOf { it.length() }
        if (total <= max) return
        for (f in files.sortedBy { it.lastModified() }) {
            if (total <= max) break
            val bytes = f.length()
            if (f.delete()) total -= bytes
        }
    }

    suspend fun calculateCacheSizeBytes() = withContext(Dispatchers.IO) {
        listOf(thumbsDir, originalsDir).sumOf { dir ->
            dir.listFiles()?.sumOf { it.length() } ?: 0L
        }
    }

    suspend fun clearCache() = withContext(Dispatchers.IO) {
        listOf(thumbsDir, originalsDir).forEach { dir ->
            dir.listFiles()?.filter { it.isFile }?.forEach { it.delete() }
        }
    }

    private fun createDownsampledThumbnail(sourceFile: File, targetFile: File, maxEdgePx: Int) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(sourceFile.absolutePath, bounds)
        var sampleSize = 1
        val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
        if (maxDim > maxEdgePx) {
            while ((maxDim / (sampleSize * 2)) >= maxEdgePx) {
                sampleSize *= 2
            }
        }
        val decodeOptions = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        val rawBitmap = BitmapFactory.decodeFile(sourceFile.absolutePath, decodeOptions)
            ?: throw java.io.IOException("Нет миниатюры")

        val oriented = applyExifOrientation(rawBitmap, sourceFile)
        FileOutputStream(targetFile).use { out ->
            check(oriented.compress(Bitmap.CompressFormat.JPEG, 82, out))
        }
        if (oriented !== rawBitmap) {
            rawBitmap.recycle()
        }
        oriented.recycle()
    }

    private fun applyExifOrientation(bitmap: Bitmap, file: File): Bitmap {
        val orientation = runCatching {
            ExifInterface(file.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.preScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.preScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { matrix.postRotate(90f); matrix.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_TRANSVERSE -> { matrix.postRotate(-90f); matrix.postScale(-1f, 1f) }
            else -> return bitmap
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }
}
