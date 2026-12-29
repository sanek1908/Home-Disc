package com.example

import com.example.data.smb.UploadGuard
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class UploadGuardTest {
    @Test fun exactGeneratedNamesOnly() {
        for (dir in listOf("Фото", "Видео")) {
            val part = UploadGuard.newPart(dir)
            assertTrue(UploadGuard.owns(part))
            assertFalse(UploadGuard.owns(part + ".mp4"))
            assertFalse(UploadGuard.owns("..\\" + part))
            assertFalse(UploadGuard.owns(part.replace(".homedisc-", "")))
        }
        assertFalse(UploadGuard.owns("Видео\\other.part"))
    }

    @Test fun failedCopyLeavesDeleteFlagSet() = runBlocking {
        var delete = false
        try {
            UploadGuard.publish({ delete = it }, { throw IOException("offline") }, { fail() })
            fail()
        } catch (_: IOException) {}
        assertTrue(delete)
    }

    @Test fun cancelledUploadCannotPublish() = runBlocking {
        var delete = false
        val job = launch {
            UploadGuard.publish({ delete = it }, { cancel() }, { fail() })
        }
        job.join()
        assertTrue(job.isCancelled)
        assertTrue(delete)
    }

    @Test fun onlyVerifiedUploadIsRenamed() = runBlocking {
        val events = mutableListOf<String>()
        UploadGuard.publish({ events.add("delete=$it") }, { events.add("verified") }, { events.add("rename") })
        assertEquals(listOf("delete=true","verified","delete=false","rename"),events)
    }

    @Test fun lostRenameReplyDoesNotDeleteFinalFile() = runBlocking {
        var delete = false
        try {
            UploadGuard.publish({ delete = it }, {}, { throw IOException("lost reply") })
            fail()
        } catch (_: IOException) {}
        assertFalse(delete)
    }
}
