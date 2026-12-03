package com.example.dokuflow

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.IntentCompat
import com.example.dokuflow.ui.navigation.AppNavHost
import com.example.dokuflow.ui.theme.DokuFlowTheme
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow

/**
 * Single activity. Extends AppCompatActivity (a FragmentActivity) because the PDF viewer is a
 * Fragment hosted inside Compose, and AppCompat applies the in-app light/dark setting.
 */
class MainActivity : AppCompatActivity() {

    /** Documents handed to us by other apps ("Open with" / "Share"), consumed by navigation. */
    private val incomingDocuments = Channel<Uri>(Channel.BUFFERED)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // On recreation (rotation, theme change) navigation restores the open document itself.
        if (savedInstanceState == null) handleIntent(intent)

        val container = (application as DokuFlowApp).container
        val incoming = incomingDocuments.receiveAsFlow()
        setContent {
            DokuFlowTheme {
                AppNavHost(container = container, incomingDocuments = incoming)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        val uri = when (intent?.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
            else -> null
        } ?: return
        incomingDocuments.trySend(uri)
    }
}
