package com.example.data.smb

data class CheckedShare(val serverGuid: String, val freeBytes: Long?)

sealed class SmbUploadOutcome {
    abstract val remotePath: String
    data class Uploaded(override val remotePath: String, val bytesWritten: Long) : SmbUploadOutcome()
    data class DuplicateOnServer(override val remotePath: String) : SmbUploadOutcome()
}

data class SmbRemoteItem(
    val name: String,
    val relativePath: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val lastModifiedMillis: Long
)
