package com.example

import com.example.data.preferences.SmbConnectionConfig
import com.example.data.security.SmbSecurityValidator as Validator
import com.example.data.smb.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.InetAddress

class TransferTest {
    @Test fun preservesOriginalOnCollision() = runBlocking {
        val choices = mutableListOf<String>()
        val target = TransferRules.target("моя.поездка.MOV") { candidate ->
            choices += candidate
            if (choices.size == 3) FileMatch.MISSING else FileMatch.DIFFERENT
        }
        assertEquals(listOf("моя.поездка.MOV", "моя.поездка_2.MOV", "моя.поездка_3.MOV"), choices)
        assertEquals(FileTarget("моя.поездка_3.MOV", false), target)
    }

    @Test fun repeatedUploadReturnsTheActualMatchingName() = runBlocking {
        assertEquals(FileTarget("a_2.jpg", true), TransferRules.target("a.jpg") {
            if (it == "a.jpg") FileMatch.DIFFERENT else FileMatch.SAME
        })
    }

    @Test fun boundedFileNameOnCollision() = runBlocking {
        val name = "a".repeat(251) + ".jpg"
        val target = TransferRules.target(name) { if (it == name) FileMatch.DIFFERENT else FileMatch.MISSING }
        assertEquals(255, target.name.length)
        assertTrue(target.name.endsWith("_2.jpg"))
    }

    @Test fun copiesMultipleBuffersWithoutLosingBytes() = runBlocking {
        val bytes = ByteArray(404103) { it.toByte() }
        val destination = ByteArrayOutputStream()
        var last = 0L
        val hash = TransferRules.digest(bytes.inputStream())
        TransferRules.copyChecked(bytes.inputStream(), destination, bytes.size.toLong(), hash) { n, total, _ ->
            assertTrue(n > last && n <= total)
            last = n
        }
        assertEquals(bytes.size.toLong(), last)
        assertArrayEquals(bytes, destination.toByteArray())
    }

    @Test fun doesNotAcceptTruncatedChangedOrEmptyCopies() = runBlocking {
        val bytes = byteArrayOf(1,2,3,4)
        val hash = TransferRules.digest(bytes.inputStream())
        for ((copy, length) in listOf(bytes to 3L, bytes to 5L, byteArrayOf(1,2,3,5) to 4L, byteArrayOf() to 0L)) {
            try {
                TransferRules.copyChecked(copy.inputStream(), ByteArrayOutputStream(), length, hash) { _,_,_ -> }
                fail("A changed copy must not be committed")
            } catch (_: TransferProblem) { }
        }
    }

    @Test fun seekingUsesABoundedReadAheadWindow() {
        val calls = mutableListOf<Long>()
        val movie = RemoteMovie(4_000_000_000L) { data, position, max ->
            calls.add(position)
            for (i in 0 until max) data[i] = ((position + i) % 247).toByte()
            max
        }
        val out = ByteArray(500)
        assertEquals(200, movie.read(0, out, 7, 200))
        assertEquals(200, movie.read(200, out, 3, 200))
        assertEquals(200.toByte(), out[3])
        assertEquals(1, calls.size)
        assertEquals(5, movie.read(3_999_999_995L, out, 0, 100))
        assertEquals(-1, movie.read(4_000_000_000L, out, 0, 100))
        assertEquals(12, movie.read(56, out, 0, 12))
        assertEquals(3, calls.size)
    }

    @Test fun albumAndCredentialScopeAreSeparated() {
        val pc = SmbConnectionConfig.home
        assertTrue(pc.sameLogin(pc.copy(domain = pc.domain.lowercase())))
        assertFalse(pc.sameLogin(pc.copy(host = "192.168.0.102")))
        assertFalse(pc.sameLogin(pc.copy(username = "photo")))
        assertNotEquals(pc.storageId, pc.copy(shareName = "Other").storageId)
        assertNotEquals(pc.storageId, pc.copy(destinationSubfolder = "Mobile").storageId)
        assertEquals(pc.storageId, pc.copy(hasSavedPassword = true, serverGuid = "server").storageId)
    }

    @Test fun disallowsNonLocalDestinationsAndWindowsDeviceNames() {
        assertFalse(Validator.isLocalAddress(InetAddress.getByName("127.0.0.1")))
        assertFalse(Validator.isLocalAddress(InetAddress.getByName("8.8.8.8")))
        assertTrue(Validator.isLocalAddress(InetAddress.getByName("192.168.1.25")))
        assertTrue(Validator.isLocalAddress(InetAddress.getByName("fd01::ac")))
        assertNull(Validator.sanitizeFileName("CON.jpg"))
        assertNull(Validator.sanitizeFileName("NUL.MP4"))
        assertEquals("Лето 2026.jpg", Validator.sanitizeFileName("Лето 2026.jpg"))
    }
}
