package com.example

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.*
import androidx.core.content.IntentCompat
import com.example.ui.HomeDiscApp
import com.example.ui.theme.HomeDiscTheme

class MainActivity : ComponentActivity() {
    private var shared by mutableStateOf<List<Uri>>(emptyList())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        shared = if (savedInstanceState == null) sharedMedia(intent) else
            savedInstanceState.getStringArrayList("pending_share").orEmpty().map(Uri::parse)
        val container = (application as HomeDiscApplication).container
        setContent {
            HomeDiscTheme {
                HomeDiscApp(container, shared) { shared = emptyList() }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putStringArrayList("pending_share", ArrayList(shared.map(Uri::toString)))
        super.onSaveInstanceState(outState)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        shared = sharedMedia(intent)
    }
}

internal fun sharedMedia(intent: Intent): List<Uri> = runCatching {
    val mime = intent.type.orEmpty()
    if (!mime.startsWith("image/") && !mime.startsWith("video/")) return emptyList()
    val streams = when (intent.action) {
        Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
        Intent.ACTION_SEND_MULTIPLE -> IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
        else -> return emptyList()
    }
    val candidates = streams.ifEmpty {
        val clip = intent.clipData ?: return emptyList()
        (0 until minOf(clip.itemCount, 51)).mapNotNull { clip.getItemAt(it).uri }
    }
    // Never auto-upload an inbound intent. Only the confirmation button starts a transfer.
    candidates.filter { it.scheme == "content" && !it.authority.isNullOrBlank() }.distinct().take(51)
}.getOrDefault(emptyList())
