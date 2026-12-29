package com.example.data.smb

import com.example.data.preferences.SmbConnectionConfig
import com.example.data.security.SmbSecurityValidator
import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.mserref.NtStatus
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2CreateOptions
import com.hierynomus.mssmb2.SMB2Dialect
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.security.bc.BCSecurityProvider
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.auth.NtlmAuthenticator
import com.hierynomus.smbj.share.DiskShare
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.security.Security
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.EnumSet
import java.util.UUID
import java.util.concurrent.TimeUnit


import com.example.data.preferences.Login
import com.example.data.preferences.SettingsRepository
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

class SmbClientGateway(
    private val endpoint: LocalEndpoint,
    private val settings: SettingsRepository
) {
    // First network use runs on IO. Do not initialize the provider during a cold UI launch.
    private val securityProvider by lazy {
        runCatching {
            val provider = BouncyCastleProvider()
            Security.removeProvider(BouncyCastleProvider.PROVIDER_NAME)
            Security.addProvider(provider)
        }
        BCSecurityProvider()
    }

    private fun buildClient(endpoint: LocalEndpoint.Address): SMBClient {
        val builder = SmbConfig.builder()
            .withDialects(
                SMB2Dialect.SMB_3_1_1,
                SMB2Dialect.SMB_3_0_2,
                SMB2Dialect.SMB_3_0,
                SMB2Dialect.SMB_2_1,
                SMB2Dialect.SMB_2_0_2
            )
            // Use NTLM explicitly: smbj's default SPNEGO/Kerberos authenticator pulls in
            // org.ietf.jgss, which is missing on Android and can fail during authenticate().
            .withAuthenticators(NtlmAuthenticator.Factory())
            .withSecurityProvider(securityProvider)
            .withTimeout(15, TimeUnit.SECONDS)
            // Keep an idle playback session through pauses and large local file checks.
            .withSoTimeout(10, TimeUnit.MINUTES)
            .withDfsEnabled(false)
            .withSigningRequired(true)
            .withSocketFactory(endpoint.sockets)

        return SMBClient(builder.build())
    }

    private fun validateConfigOrThrow(config: SmbConnectionConfig, password: String) {
        when (val hostCheck = SmbSecurityValidator.validateLanHost(config.host)) {
            is SmbSecurityValidator.ValidationResult.Invalid -> throw IllegalArgumentException(hostCheck.message)
            SmbSecurityValidator.ValidationResult.Valid -> Unit
        }
        when (val shareCheck = SmbSecurityValidator.validateShareName(config.shareName)) {
            is SmbSecurityValidator.ValidationResult.Invalid -> throw IllegalArgumentException(shareCheck.message)
            SmbSecurityValidator.ValidationResult.Valid -> Unit
        }
        when (val credCheck = SmbSecurityValidator.validateNonGuestCredentials(config.username, password)) {
            is SmbSecurityValidator.ValidationResult.Invalid -> throw IllegalArgumentException(credCheck.message)
            SmbSecurityValidator.ValidationResult.Valid -> Unit
        }
        if (config.destinationSubfolder.isNotBlank()) {
            SmbSecurityValidator.sanitizeRelativeSmbPath(config.destinationSubfolder, allowEmpty = false)
                ?: throw IllegalArgumentException("Небезопасный путь папки назначения (запрещены «..» и спецсимволы)")
        }
    }

    private fun authContext(config: SmbConnectionConfig, password: String): AuthenticationContext {
        val (user, domain) = SmbSecurityValidator.splitDomainUser(config.username, config.domain)
        return AuthenticationContext(
            user,
            password.toCharArray(),
            domain
        )
    }


    /** A single authenticated connection for a batch. All resources close on cancellation. */
    suspend fun <T> withDisk(login: Login, block: suspend (DiskShare, String) -> T): T = withContext(Dispatchers.IO) {
        val c = login.config
        validateConfigOrThrow(c, login.password)
        val address = endpoint.resolve(c.host.trim(), settings.getSyncSettings().wifiOnly)
        currentCoroutineContext().ensureActive()
        buildClient(address).use { client ->
            client.connect(address.ip).use { connection ->
                val guid = connection.connectionContext.serverGuid.toString()
                if (c.serverGuid.isNotEmpty() && guid != c.serverGuid) throw DifferentComputer()
                currentCoroutineContext().ensureActive()
                connection.authenticate(authContext(c, login.password)).use { session ->
                    val share = session.connectShare(c.shareName.trim()) as? DiskShare
                        ?: throw TransferProblem("«${c.shareName}» не является общей папкой.")
                    share.use { block(it, guid) }
                }
            }
        }
    }

    /** Test exactly the access needed for an upload. No existing files are touched. */
    suspend fun check(login: Login): CheckedShare = withDisk(login) { disk, guid ->
        val folder = login.config.destinationSubfolder
        if (folder.isNotEmpty()) ensureDirectories(disk, folder)
        val name = listOf(folder, ".homedisc-${UUID.randomUUID()}.part").filter(String::isNotEmpty).joinToString("\\")
        disk.openFile(
            name, EnumSet.of(AccessMask.GENERIC_READ, AccessMask.GENERIC_WRITE, AccessMask.DELETE),
            EnumSet.of(FileAttributes.FILE_ATTRIBUTE_NORMAL), SMB2ShareAccess.ALL,
            SMB2CreateDisposition.FILE_CREATE, EnumSet.of(SMB2CreateOptions.FILE_NON_DIRECTORY_FILE)
        ).use { probe ->
            probe.deleteOnClose()
            val data = "Home Disc".toByteArray()
            probe.write(data, 0)
            probe.flush()
            val read = ByteArray(data.size)
            if (probe.read(read, 0) != data.size || !read.contentEquals(data))
                throw TransferProblem("Не получилось проверить запись в папку. Проверьте права в Windows.")
        }
        CheckedShare(guid, runCatching { disk.shareInformation.callerFreeSpace }.getOrNull())
    }

    // Called under the sync engine's batch mutex. Never scan/delete other clients' partial files.
    suspend fun recoverUploads(disk: DiskShare, config: SmbConnectionConfig, guid: String) {
        val scope = config.storageId + "|" + guid
        for (relative in settings.pendingParts(scope)) {
            currentCoroutineContext().ensureActive()
            if (!UploadGuard.owns(relative)) continue
            val path = safePath(config, relative)
            try {
                if (disk.fileExists(path)) disk.rm(path)
                settings.trackPart(scope, relative, false)
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { /* Handle still open or share unavailable. Retry next batch. */ }
        }
    }

    suspend fun uploadFileAtomic(
        disk: DiskShare,
        config: SmbConnectionConfig,
        guid: String,
        originalFileName: String,
        fileSizeBytes: Long,
        localSha256: String,
        previousPath: String?,
        openInputStream: () -> InputStream?,
        onProgress: (Long, Long, Long) -> Unit
    ): SmbUploadOutcome {
        val fileName = SmbSecurityValidator.sanitizeFileName(originalFileName)
            ?: throw TransferProblem("Недопустимое имя файла.")
        val folder = safePath(config, SmbSecurityValidator.mediaFolder(fileName))
        ensureDirectories(disk, folder)
        // The local index is only a hint. Check the actual server before skipping an upload.
        if (previousPath != null && previousPath.substringBeforeLast('\\', "") == folder &&
            SmbSecurityValidator.sanitizeRelativeSmbPath(previousPath, false) == previousPath &&
            previousPath.substringAfterLast('\\') != fileName &&
            disk.fileExists(previousPath) && matches(disk, previousPath, fileSizeBytes, localSha256)) {
            return SmbUploadOutcome.DuplicateOnServer(previousPath)
        }
        val target = TransferRules.target(fileName) { candidate ->
            val path = "$folder\\$candidate"
            when {
                !disk.fileExists(path) -> FileMatch.MISSING
                matches(disk, path, fileSizeBytes, localSha256) -> FileMatch.SAME
                else -> FileMatch.DIFFERENT
            }
        }
        val finalPath = "$folder\\${target.name}"
        if (target.existing) return SmbUploadOutcome.DuplicateOnServer(finalPath)
        val scope = config.storageId + "|" + guid
        val relative = UploadGuard.newPart(SmbSecurityValidator.mediaFolder(fileName))
        val part = safePath(config, relative)
        var created = false
        var committed = false
        val source = openInputStream() ?: throw TransferProblem("Нет доступа к оригиналу. Выберите его заново.")
        try {
            source.use { input ->
                settings.trackPart(scope, relative, true)
                disk.openFile(
                    part, EnumSet.of(AccessMask.GENERIC_WRITE, AccessMask.GENERIC_READ, AccessMask.DELETE),
                    EnumSet.of(FileAttributes.FILE_ATTRIBUTE_NORMAL), EnumSet.of(SMB2ShareAccess.FILE_SHARE_READ),
                    SMB2CreateDisposition.FILE_CREATE, EnumSet.of(SMB2CreateOptions.FILE_NON_DIRECTORY_FILE)
                ).use { remote ->
                    created = true
                    UploadGuard.publish(
                        disposition = { delete ->
                            remote.setFileInformation(com.hierynomus.msfscc.fileinformation.FileDispositionInformation(delete))
                        },
                        writeAndVerify = {
                            remote.outputStream.use { out ->
                                TransferRules.copyChecked(input, out, fileSizeBytes, localSha256, onProgress)
                            }
                            currentCoroutineContext().ensureActive()
                            remote.flush()
                            if (remote.fileInformation.standardInformation.endOfFile != fileSizeBytes)
                                throw TransferProblem("Размер копии не совпал. Повторите отправку.")
                        },
                        rename = {
                            remote.rename(finalPath, false)
                            committed = true
                        }
                    )
                }
            }
        } catch (e: SMBApiException) {
            if (!created && e.status == NtStatus.STATUS_OBJECT_NAME_COLLISION)
                settings.trackPart(scope, relative, false)
            throw e
        } finally {
            if (committed || (created && runCatching {
                if (disk.fileExists(part)) disk.rm(part)
            }.isSuccess)) {
                runCatching { settings.trackPart(scope, relative, false) }
            }
        }
        return SmbUploadOutcome.Uploaded(finalPath, fileSizeBytes)
    }

    private suspend fun matches(disk: DiskShare, path: String, size: Long, hash: String): Boolean {
        if (disk.getFileInformation(path).standardInformation.endOfFile != size) return false
        return disk.openFile(path, EnumSet.of(AccessMask.GENERIC_READ), null, SMB2ShareAccess.ALL,
            SMB2CreateDisposition.FILE_OPEN, EnumSet.of(SMB2CreateOptions.FILE_NON_DIRECTORY_FILE)
        ).use { file -> file.inputStream.use { TransferRules.digest(it) == hash } }
    }

    private fun safePath(config: SmbConnectionConfig, relative: String, allowEmpty: Boolean = false): String {
        val path = listOf(config.destinationSubfolder, relative).filter { it.isNotBlank() }.joinToString("\\")
        return SmbSecurityValidator.sanitizeRelativeSmbPath(path, allowEmpty)
            ?: throw TransferProblem("Проверьте имя папки на компьютере.")
    }

    suspend fun listDirectory(login: Login, relativePath: String): List<SmbRemoteItem> = withDisk(login) { disk, _ ->
        val path = safePath(login.config, relativePath, true)
        if (path.isNotEmpty() && !disk.folderExists(path)) return@withDisk emptyList()
        disk.list(path).mapNotNull { info ->
            val name = info.fileName ?: return@mapNotNull null
            if (name.startsWith(".") || SmbSecurityValidator.sanitizeFileName(name) != name) return@mapNotNull null
            val folder = (info.fileAttributes and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value) != 0L
            if (!folder && !SmbSecurityValidator.isSupportedPhotoName(name)) return@mapNotNull null
            SmbRemoteItem(name, if (relativePath.isBlank()) name else "$relativePath\\$name",
                folder, info.endOfFile, info.lastWriteTime.toEpochMillis())
        }.sortedWith(compareByDescending<SmbRemoteItem> { it.isDirectory }
            .thenByDescending { it.lastModifiedMillis }.thenBy { it.name.lowercase() })
    }

    /** Hold only this read handle during playback. A cancelled viewer closes the SMB session. */
    suspend fun stream(login: Login, item: SmbRemoteItem, ready: (RemoteMovie) -> Unit) {
        withDisk(login) { disk, _ ->
            disk.openFile(safePath(login.config, item.relativePath),
                EnumSet.of(AccessMask.GENERIC_READ), null, SMB2ShareAccess.ALL,
                SMB2CreateDisposition.FILE_OPEN, EnumSet.of(SMB2CreateOptions.FILE_NON_DIRECTORY_FILE)
            ).use { file ->
                val length = file.fileInformation.standardInformation.endOfFile
                if (length <= 0L) throw TransferProblem("Видео пустое.")
                currentCoroutineContext().ensureActive()
                ready(RemoteMovie(length) { data, position, max -> file.read(data, position, 0, max) })
                kotlinx.coroutines.awaitCancellation()
            }
        }
    }


    private fun embeddedPreview(file: com.hierynomus.smbj.share.File): ByteArray? {
        val bytes = ByteArray(96 * 1024)
        val read = file.read(bytes, 0)
        if (read <= 0) return null
        return runCatching {
            val exif = androidx.exifinterface.media.ExifInterface(bytes.inputStream(0, read))
            if (exif.rotationDegrees == 0 && !exif.isFlipped) exif.thumbnailBytes?.takeIf {
                it.size > 100 && it[0] == 0xff.toByte() && it[1] == 0xd8.toByte()
            } else null
        }.getOrNull()
    }

    /** Write straight into a pending MediaStore row without a second copy of a large video. */
    suspend fun downloadInto(login: Login, item: SmbRemoteItem, out: OutputStream, progress: (Long) -> Unit) {
        withDisk(login) { disk, _ ->
            disk.openFile(safePath(login.config, item.relativePath),
                EnumSet.of(AccessMask.GENERIC_READ), null, SMB2ShareAccess.ALL,
                SMB2CreateDisposition.FILE_OPEN, EnumSet.of(SMB2CreateOptions.FILE_NON_DIRECTORY_FILE)
            ).use { file ->
                if (file.fileInformation.standardInformation.endOfFile != item.sizeBytes)
                    throw TransferProblem("Файл изменился. Обновите галерею.")
                file.inputStream.use { input ->
                    TransferRules.copyChecked(input, out, item.sizeBytes, null) { written, _, _ -> progress(written) }
                }
            }
        }
    }

    /** Preview and full-size fallback share a single SMB session. */
    suspend fun downloadFile(
        login: Login, item: SmbRemoteItem, target: File, progress: (Long) -> Unit = {},
        previewTarget: File? = null
    ): File = withContext(Dispatchers.IO) {
        val parent = requireNotNull(target.parentFile)
        parent.mkdirs()
        if (item.sizeBytes <= 0) throw TransferProblem("Файл пуст.")
        withDisk(login) { disk, _ ->
            disk.openFile(safePath(login.config, item.relativePath),
                EnumSet.of(AccessMask.GENERIC_READ), null, SMB2ShareAccess.ALL,
                SMB2CreateDisposition.FILE_OPEN, EnumSet.of(SMB2CreateOptions.FILE_NON_DIRECTORY_FILE)
            ).use { file ->
                if (previewTarget != null && item.sizeBytes > 256 * 1024 &&
                    item.name.substringAfterLast('.').lowercase() in setOf("jpeg", "jpg")) {
                    val bytes = embeddedPreview(file)
                    if (bytes != null) {
                        previewTarget.writeBytes(bytes)
                        return@withDisk previewTarget
                    }
                }
                // Cache downloads use free space only, never ask Android to purge other apps' caches.
                if (android.os.StatFs(parent.absolutePath).availableBytes < item.sizeBytes + 16L * 1024 * 1024)
                    throw TransferProblem("На телефоне мало места. Очистите кэш в настройках.")
                val temp = File.createTempFile("download-", ".tmp", parent)
                try {
                    file.inputStream.use { input ->
                        FileOutputStream(temp).use { output ->
                            TransferRules.copyChecked(input, output, item.sizeBytes, null) { written, _, _ ->
                                progress(written)
                            }
                        }
                    }
                    currentCoroutineContext().ensureActive()
                    if (!temp.renameTo(target)) throw TransferProblem("Не удалось сохранить файл в кэш.")
                    target
                } finally {
                    temp.delete()
                }
            }
        }
    }

    private fun ensureDirectories(diskShare: DiskShare, relativeFolderPath: String) {
        val segments = relativeFolderPath.split('\\').filter { it.isNotBlank() }
        var current = ""
        for (segment in segments) {
            current = if (current.isEmpty()) segment else "$current\\$segment"
            if (!diskShare.folderExists(current)) {
                diskShare.mkdir(current)
            }
        }
    }

    fun mapSmbError(error: Throwable, host: String, shareName: String): String {
        val chain = generateSequence(error) { it.cause }.take(10).toList()
        val apiEx = chain.firstNotNullOfOrNull { it as? SMBApiException }
        
        return when {
            error is TransferProblem || error is IllegalArgumentException -> error.message ?: "Проверьте параметры подключения."
            error is LocalAccessRequired -> "Разрешите доступ к локальной сети для Home Disc."
            error is DifferentComputer -> "По этому адресу ответил другой компьютер. Проверьте адрес и введите пароль заново."
            error is NoWifi -> "Подключитесь к домашнему Wi-Fi. Файлы останутся в очереди."
            error is SecurityException -> "Нет доступа к файлу. Выберите его или папку заново."
            apiEx != null -> when (apiEx.status) {
                NtStatus.STATUS_LOGON_FAILURE -> "Неверный логин или пароль учетной записи Windows"
                NtStatus.STATUS_ACCESS_DENIED -> "Доступ запрещен: проверьте права записи пользователя для папки $shareName"
                NtStatus.STATUS_BAD_NETWORK_NAME -> "Ресурс «$shareName» не найден на $host"
                NtStatus.STATUS_DISK_FULL -> "Недостаточно свободного места на диске Windows"
                NtStatus.STATUS_ACCOUNT_DISABLED -> "Учетная запись Windows отключена"
                else -> when (apiEx.statusCode and 0xFFFFFFFFL) {
                    0xC000006EL ->
                        "Вход запрещён политикой Windows: у учетной записи пустой пароль или ограничения. Задайте пароль пользователю (PIN не подходит)"
                    0xC000015BL ->
                        "Пользователю запрещён сетевой вход (политика «Доступ к компьютеру из сети»)"
                    0xC0000071L, 0xC0000224L ->
                        "Срок действия пароля истёк / требуется смена пароля в Windows"
                    0xC0000234L ->
                        "Учетная запись Windows заблокирована после неудачных попыток"
                    else -> "Ошибка Windows (${apiEx.status.name}). Проверьте папку и повторите."
                }
            }
            chain.any { it is UnknownHostException } ->
                "Не удалось найти $host. Укажите адрес компьютера из домашней сети."
            chain.any { it is ConnectException || it is NoRouteToHostException || it is SocketTimeoutException } ->
                "Нет ответа от $host. Проверьте, включён ли ПК и подключён ли телефон к домашнему Wi-Fi."
            else -> "Не удалось связаться с $host. Проверьте Wi-Fi и повторите."
        }
    }
}
