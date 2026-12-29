package com.example.data.smb

import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal object UploadGuard {
    private val owned = Regex("""(Фото|Видео)\\\.homedisc-[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}\.part""")
    fun owns(path: String) = owned.matches(path)
    fun newPart(folder: String): String {
        require(folder == "Фото" || folder == "Видео")
        return folder + "\\.homedisc-" + UUID.randomUUID() + ".part"
    }

    // Mark the open handle before writing. The server cleans up even if the client loses Wi-Fi.
    suspend fun publish(disposition: (Boolean) -> Unit, writeAndVerify: suspend () -> Unit, rename: () -> Unit) {
        disposition(true)
        writeAndVerify()
        currentCoroutineContext().ensureActive()
        disposition(false)
        // Do not re-arm by handle if rename lost its reply: it might already be the final file.
        rename()
    }
}
