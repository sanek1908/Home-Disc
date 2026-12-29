package com.example.data.smb

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import java.io.EOFException
import java.io.IOException

/** Small read-ahead window avoids turning every decoder request into a network round trip. */
class RemoteMovie(val length: Long, private val fetch: (ByteArray, Long, Int) -> Int) {
    private val cache = ByteArray(256 * 1024)
    private var start = -1L
    private var size = 0

    @Synchronized
    fun read(at: Long, out: ByteArray, offset: Int, count: Int): Int {
        if (count == 0) return 0
        if (at >= length) return -1
        if (at < 0L) throw IOException("Некорректная позиция видео")
        if (at < start || at >= start + size) {
            val max = minOf(cache.size.toLong(), length - at).toInt()
            size = 0
            val got = try { fetch(cache, at, max) }
            catch (e: Exception) { throw IOException("Прервано чтение видео", e) }
            if (got <= 0 || got > max) throw EOFException()
            size = got
            start = at
        }
        val index = (at - start).toInt()
        val n = minOf(size - index, count)
        cache.copyInto(out, offset, index, index + n)
        return n
    }
}

@UnstableApi
class MovieSource(private val movie: RemoteMovie) : BaseDataSource(true) {
    private var opened: DataSpec? = null
    private var position = 0L
    private var remaining = 0L

    override fun getUri(): Uri? = opened?.uri

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        position = dataSpec.position
        if (position !in 0..movie.length) throw EOFException()
        remaining = movie.length - position
        if (dataSpec.length != C.LENGTH_UNSET.toLong()) remaining = minOf(remaining, dataSpec.length)
        opened = dataSpec
        transferStarted(dataSpec)
        return remaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        val size = movie.read(position, buffer, offset, minOf(remaining, length.toLong()).toInt())
        if (size <= 0) throw EOFException()
        position += size
        remaining -= size
        bytesTransferred(size)
        return size
    }

    override fun close() {
        if (opened != null) {
            opened = null
            remaining = 0L
            transferEnded()
        }
    }
}
