package com.example

import com.example.data.security.SmbSecurityValidator
import com.example.ui.util.Formatters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmbSecurityValidatorTest {
    @Test fun photosGoDirectlyToPhotos() {
        for (name in listOf("a.JPEG", "2026.01.jpg", "IMG_2.HEIC", "a.png")) {
            assertEquals("Фото", SmbSecurityValidator.mediaFolder(name))
        }
    }

    @Test fun videosGoDirectlyToVideos() {
        for (name in listOf("a.MP4", "clip.MOV", "a.webm", "a.mkv", "film.3gp")) {
            assertEquals("Видео", SmbSecurityValidator.mediaFolder(name))
            assertTrue(SmbSecurityValidator.validatePhotoFile(name, 3_000_000_000L) is SmbSecurityValidator.ValidationResult.Valid)
        }
    }


    @Test
    fun allowsPrivateLanAddressesAndLocalHostnames() {
        assertTrue(SmbSecurityValidator.validateLanHost("192.168.1.100") is SmbSecurityValidator.ValidationResult.Valid)
        assertTrue(SmbSecurityValidator.validateLanHost("10.0.0.12") is SmbSecurityValidator.ValidationResult.Valid)
        assertTrue(SmbSecurityValidator.validateLanHost("172.16.5.20") is SmbSecurityValidator.ValidationResult.Valid)
        assertTrue(SmbSecurityValidator.validateLanHost("HOME-PC") is SmbSecurityValidator.ValidationResult.Valid)
        assertTrue(SmbSecurityValidator.validateLanHost("myserver.local") is SmbSecurityValidator.ValidationResult.Valid)
    }

    @Test
    fun rejectsPublicIpsExternalDomainsAndLoopback() {
        assertTrue(SmbSecurityValidator.validateLanHost("8.8.8.8") is SmbSecurityValidator.ValidationResult.Invalid)
        assertTrue(SmbSecurityValidator.validateLanHost("127.0.0.1") is SmbSecurityValidator.ValidationResult.Invalid)
        assertTrue(SmbSecurityValidator.validateLanHost("localhost") is SmbSecurityValidator.ValidationResult.Invalid)
        assertTrue(SmbSecurityValidator.validateLanHost("example.com") is SmbSecurityValidator.ValidationResult.Invalid)
        assertTrue(SmbSecurityValidator.validateLanHost("172.32.0.1") is SmbSecurityValidator.ValidationResult.Invalid)
    }

    @Test
    fun blocksGuestAndEmptyCredentials() {
        assertTrue(SmbSecurityValidator.validateNonGuestCredentials("", "secret") is SmbSecurityValidator.ValidationResult.Invalid)
        assertTrue(SmbSecurityValidator.validateNonGuestCredentials("guest", "secret") is SmbSecurityValidator.ValidationResult.Invalid)
        assertTrue(SmbSecurityValidator.validateNonGuestCredentials("Anonymous", "secret") is SmbSecurityValidator.ValidationResult.Invalid)
        assertTrue(SmbSecurityValidator.validateNonGuestCredentials("backup", "") is SmbSecurityValidator.ValidationResult.Invalid)
        assertTrue(SmbSecurityValidator.validateNonGuestCredentials("backup", "S3cr3t!") is SmbSecurityValidator.ValidationResult.Valid)
    }

    @Test
    fun preventsPathTraversalAndSanitizesSeparators() {
        assertNull(SmbSecurityValidator.sanitizeRelativeSmbPath("../Windows"))
        assertNull(SmbSecurityValidator.sanitizeRelativeSmbPath("2026/../../secret"))
        assertNull(SmbSecurityValidator.sanitizeRelativeSmbPath("/etc/passwd"))
        assertNull(SmbSecurityValidator.sanitizeRelativeSmbPath("\\root\\bad"))
        assertEquals("2026\\12\\26", SmbSecurityValidator.sanitizeRelativeSmbPath("2026/12/26"))
        assertEquals("Mobile\\2026\\12", SmbSecurityValidator.sanitizeRelativeSmbPath("Mobile/2026\\12"))
    }

    @Test
    fun validatesAllowedPhotoExtensionsAndSizeLimits() {
        assertTrue(SmbSecurityValidator.validatePhotoFile("IMG_001.jpg", 2_500_000L) is SmbSecurityValidator.ValidationResult.Valid)
        assertTrue(SmbSecurityValidator.validatePhotoFile("IMG_002.HEIC", 4_100_000L) is SmbSecurityValidator.ValidationResult.Valid)
        assertTrue(SmbSecurityValidator.validatePhotoFile("script.exe", 1024L) is SmbSecurityValidator.ValidationResult.Invalid)
        assertTrue(SmbSecurityValidator.validatePhotoFile("empty.jpg", 0L) is SmbSecurityValidator.ValidationResult.Invalid)
        assertTrue(SmbSecurityValidator.validatePhotoFile("../hack.jpg", 1024L) is SmbSecurityValidator.ValidationResult.Invalid)
    }

    @Test
    fun formatsIntervalsAndSizes() {
        assertEquals("1 час", Formatters.formatInterval(60))
        assertEquals("1.0 МБ", Formatters.formatBytes(1024L * 1024L))
    }

    @Test
    fun splitsDomainAndUserCorrectly() {
        assertEquals("backup" to "PC", SmbSecurityValidator.splitDomainUser("PC\\backup", ""))
        assertEquals("backup" to null, SmbSecurityValidator.splitDomainUser("backup", ""))
        assertEquals("me@outlook.com" to null, SmbSecurityValidator.splitDomainUser("me@outlook.com", ""))
        assertEquals("backup" to "WORKGROUP", SmbSecurityValidator.splitDomainUser("backup", "WORKGROUP"))
        assertTrue(SmbSecurityValidator.validateNonGuestCredentials("PC\\guest", "secret") is SmbSecurityValidator.ValidationResult.Invalid)
    }
}
