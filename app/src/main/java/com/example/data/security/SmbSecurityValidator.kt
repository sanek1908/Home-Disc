package com.example.data.security

/**
 * Enforces strict home-LAN boundaries, non-guest SMB authentication,
 * path-traversal protection, and image file validation.
 */
object SmbSecurityValidator {

    const val MAX_PHOTO_SIZE_BYTES: Long = 250L * 1024L * 1024L // 250 MB safety cap

    private val videoTypes = mapOf(
        "mp4" to "video/mp4", "mov" to "video/quicktime", "m4v" to "video/mp4",
        "webm" to "video/webm", "mkv" to "video/x-matroska", "3gp" to "video/3gpp",
        "avi" to "video/x-msvideo", "3g2" to "video/3gpp2"
    )
    fun videoMime(name: String) = videoTypes[name.trim().substringAfterLast('.', "").lowercase()]
    fun isVideo(name: String) = videoMime(name) != null
    fun mediaFolder(name: String): String {
        require(isSupportedPhotoName(name))
        return if (isVideo(name)) "Видео" else "Фото"
    }

    val ALLOWED_IMAGE_EXTENSIONS: Set<String> = setOf(
        "jpg", "jpeg", "png", "heic", "heif", "webp", "bmp", "gif"
    )

    private val RESERVED_DEVICE_NAME = Regex("(?i)(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])")
    private val IPV4_REGEX = Regex("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$")
    private val LOCAL_HOSTNAME_REGEX = Regex("^[A-Za-z0-9][A-Za-z0-9_-]{0,62}(\\.(local|lan|home))?$", RegexOption.IGNORE_CASE)
    private val SHARE_NAME_REGEX = Regex("^[A-Za-z0-9А-Яа-яЁё _.-]{1,80}$")
    private val FORBIDDEN_WIN_CHARS = setOf('<', '>', ':', '"', '|', '?', '*')

    sealed class ValidationResult {
        data object Valid : ValidationResult()
        data class Invalid(val message: String) : ValidationResult()
    }

    /**
     * Permits only RFC 1918 private IPv4 addresses, link-local addresses,
     * IPv6 ULA/link-local addresses, or local NetBIOS/mDNS hostnames.
     * Blocks public internet IPs, external FQDNs, and loopback addresses.
     */
    fun validateLanHost(rawHost: String): ValidationResult {
        val host = rawHost.trim()
        if (host.isEmpty()) {
            return ValidationResult.Invalid("Укажите IP-адрес или имя Windows-компьютера")
        }
        if (host.contains("..") || host.contains('/') || host.contains('\\') || host.contains(':')) {
            // Allow IPv6 ULA/link-local only when bracketless hex/colons
            if (isPrivateIpv6(host)) return ValidationResult.Valid
            return ValidationResult.Invalid("Некорректный формат адреса сервера")
        }
        if (host.equals("localhost", ignoreCase = true)) {
            return ValidationResult.Invalid("Адрес localhost запрещен — укажите IP домашнего ПК")
        }

        val ipv4Match = IPV4_REGEX.matchEntire(host)
        if (ipv4Match != null) {
            val octets = ipv4Match.groupValues.drop(1).mapNotNull { it.toIntOrNull() }
            if (octets.size != 4 || octets.any { it !in 0..255 }) {
                return ValidationResult.Invalid("Некорректный IPv4-адрес")
            }
            val (a, b, _, _) = octets
            val isPrivate = (a == 10) ||
                (a == 172 && b in 16..31) ||
                (a == 192 && b == 168) ||
                (a == 169 && b == 254)
            return if (isPrivate) {
                ValidationResult.Valid
            } else {
                ValidationResult.Invalid("Разрешены только адреса домашней сети (192.168.x.x, 10.x.x.x, 172.16-31.x.x)")
            }
        }

        return if (LOCAL_HOSTNAME_REGEX.matches(host) && !host.all { it.isDigit() }) {
            ValidationResult.Valid
        } else {
            ValidationResult.Invalid("Внешние домены запрещены. Используйте локальный IP или имя ПК (например, HOME-PC)")
        }
    }

    fun isLocalAddress(address: java.net.InetAddress): Boolean {
        if (address.isLoopbackAddress || address.isAnyLocalAddress || address.isMulticastAddress) return false
        if (address is java.net.Inet4Address) return address.isSiteLocalAddress || address.isLinkLocalAddress
        return address.isLinkLocalAddress || ((address.address[0].toInt() and 0xfe) == 0xfc)
    }

    private fun isPrivateIpv6(host: String): Boolean {
        if (':' !in host || !host.all { it in "0123456789abcdefABCDEF:" }) return false
        return runCatching { isLocalAddress(java.net.InetAddress.getByName(host)) }.getOrDefault(false)
    }

    fun validateShareName(rawShare: String): ValidationResult {
        val share = rawShare.trim()
        if (share.isEmpty()) {
            return ValidationResult.Invalid("Укажите имя SMB-ресурса (например, Photos)")
        }
        if (share.contains("..") || share.contains('/') || share.contains('\\')) {
            return ValidationResult.Invalid("Имя ресурса не должно содержать «..» или слэши")
        }
        if (share.endsWith('.') || !SHARE_NAME_REGEX.matches(share)) {
            return ValidationResult.Invalid("Имя ресурса содержит недопустимые символы")
        }
        return ValidationResult.Valid
    }

    fun splitDomainUser(rawUser: String, rawDomain: String): Pair<String, String?> {
        val trimmedUser = rawUser.trim()
        val trimmedDomain = rawDomain.trim().ifBlank { null }
        return if (trimmedUser.contains('\\')) {
            val domainPart = trimmedUser.substringBeforeLast('\\').trim().ifBlank { null }
            val userPart = trimmedUser.substringAfterLast('\\').trim()
            userPart to (domainPart ?: trimmedDomain)
        } else {
            trimmedUser to trimmedDomain
        }
    }

    fun validateNonGuestCredentials(rawUser: String, password: String): ValidationResult {
        val (user, _) = splitDomainUser(rawUser, "")
        if (user.isEmpty()) {
            return ValidationResult.Invalid("Гостевой вход запрещен — укажите имя пользователя (например, backup)")
        }
        if (user.equals("guest", ignoreCase = true) || user.equals("anonymous", ignoreCase = true)) {
            return ValidationResult.Invalid("Гостевой доступ SMB отключен из соображений безопасности")
        }
        if (password.isEmpty()) {
            return ValidationResult.Invalid("Укажите пароль учетной записи Windows")
        }
        return ValidationResult.Valid
    }

    /**
     * Validates and normalizes a relative SMB path (using Windows backslashes).
     * Rejects path traversal (".."), absolute roots, null bytes, and forbidden characters.
     */
    fun sanitizeRelativeSmbPath(rawPath: String, allowEmpty: Boolean = true): String? {
        val trimmed = rawPath.trim()
        if (trimmed.isEmpty()) {
            return if (allowEmpty) "" else null
        }
        if (trimmed.contains('\u0000')) return null
        if (trimmed.startsWith("/") || trimmed.startsWith("\\")) return null

        val segments = trimmed
            .replace('/', '\\')
            .split('\\')
            .filter { it.isNotEmpty() }

        if (segments.isEmpty()) {
            return if (allowEmpty) "" else null
        }

        for (segment in segments) {
            if (segment == "." || segment.length > 255 || segment.contains("..")) return null
            if (RESERVED_DEVICE_NAME.matches(segment.substringBefore('.').trim())) return null
            if (segment.any { it in FORBIDDEN_WIN_CHARS || it.code < 32 }) return null
            if (segment.endsWith('.') || segment.endsWith(' ')) return null
        }
        return segments.joinToString("\\")
    }

    fun sanitizeFileName(rawName: String): String? {
        val trimmed = rawName.trim()
        if (trimmed.isEmpty() || trimmed.length > 255 || trimmed.endsWith('.')) return null
        if (RESERVED_DEVICE_NAME.matches(trimmed.substringBefore('.').trim())) return null
        if (trimmed.contains('/') || trimmed.contains('\\') || trimmed.contains("..")) return null
        if (trimmed.any { it in FORBIDDEN_WIN_CHARS || it.code < 32 }) return null
        return trimmed
    }

    fun validatePhotoFile(fileName: String, sizeBytes: Long): ValidationResult {
        val safeName = sanitizeFileName(fileName)
            ?: return ValidationResult.Invalid("Недопустимое имя файла")
        val ext = safeName.substringAfterLast('.', "").lowercase()
        if (ext !in ALLOWED_IMAGE_EXTENSIONS && ext !in videoTypes) {
            return ValidationResult.Invalid("Неподдерживаемый формат файла: .$ext")
        }
        if (sizeBytes <= 0L) {
            return ValidationResult.Invalid("Файл пустой или недоступен для чтения")
        }
        if (ext !in videoTypes && sizeBytes > MAX_PHOTO_SIZE_BYTES) {
            return ValidationResult.Invalid("Размер файла превышает лимит 250 МБ")
        }
        return ValidationResult.Valid
    }

    fun isSupportedPhotoName(fileName: String): Boolean {
        val ext = fileName.trim().substringAfterLast('.', "").lowercase()
        return ext in ALLOWED_IMAGE_EXTENSIONS || ext in videoTypes
    }
}
