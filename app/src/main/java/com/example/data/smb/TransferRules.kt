package com.example.data.smb

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

enum class FileMatch { MISSING, SAME, DIFFERENT }
data class FileTarget(val name: String, val existing: Boolean)

object TransferRules {
    suspend fun target(original: String, inspect: suspend (String) -> FileMatch): FileTarget {
        val stem = original.substringBeforeLast('.')
        val ext = original.substringAfterLast('.')
        for (index in 1..9999) {
            currentCoroutineContext().ensureActive()
            val suffix = "_$index.$ext"
            val name = if (index == 1) original else stem.take(255 - suffix.length) + suffix
            when (inspect(name)) {
                FileMatch.MISSING -> return FileTarget(name, false)
                FileMatch.SAME -> return FileTarget(name, true)
                FileMatch.DIFFERENT -> continue
            }
        }
        throw TransferProblem("Слишком много одноимённых файлов. Переименуйте файл на телефоне.")
    }

    private fun MessageDigest.hex() = digest().joinToString("") { "%02x".format(it) }

    suspend fun digest(source: InputStream): String {
        val sha = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(128 * 1024)
        val context = currentCoroutineContext()
        while (true) {
            context.ensureActive()
            val n = source.read(buffer)
            if (n < 0) break
            sha.update(buffer, 0, n)
        }
        return sha.hex()
    }

    suspend fun copyChecked(
        source: InputStream, output: OutputStream, expected: Long, expectedHash: String?,
        onProgress: (Long, Long, Long) -> Unit
    ) {
        val sha = expectedHash?.let { MessageDigest.getInstance("SHA-256") }
        val buffer = ByteArray(128 * 1024)
        val context = currentCoroutineContext()
        val start = System.nanoTime()
        var last = start
        var bytes = 0L
        while (true) {
            context.ensureActive()
            val n = source.read(buffer)
            if (n == -1) break
            if (bytes + n > expected) throw TransferProblem("Файл изменился. Обновите список и повторите.")
            output.write(buffer, 0, n)
            sha?.update(buffer, 0, n)
            bytes += n
            val now = System.nanoTime()
            if (now - last >= 200_000_000L || bytes == expected) {
                val speed = (bytes * 1.0e9 / (now - start).coerceAtLeast(1_000_000L)).toLong()
                onProgress(bytes, expected, speed)
                last = now
            }
        }
        output.flush()
        if (bytes == 0L || bytes != expected || (sha != null && sha.hex() != expectedHash))
            throw TransferProblem("Файл изменился или прочитан не полностью. Повторите отправку.")
    }
}
