package app.locus

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import app.locus.agent.AgentRunner
import app.locus.agent.Attachment
import app.locus.ui.AppScaffold
import app.locus.ui.LocalApp
import app.locus.ui.LocusTheme
import kotlinx.coroutines.flow.MutableStateFlow

/** Content shared into Locus from other apps, waiting for the user to add a question in the chat. */
object ShareInbox {
    val attachments = MutableStateFlow<List<Attachment>>(emptyList())
    val text = MutableStateFlow("")
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        handleShare(intent)
        val app = application as LocusApp
        setContent {
            LocusTheme {
                CompositionLocalProvider(LocalApp provides app) {
                    val settings by produceState<Boolean?>(null) { value = app.settings.get().onboarded }
                    val shared by ShareInbox.attachments.collectAsState()
                    val sharedText by ShareInbox.text.collectAsState()
                    settings?.let { onboarded -> AppScaffold(startOnboarding = !onboarded, pendingShare = shared.isNotEmpty() || sharedText.isNotEmpty()) }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
    }

    private fun handleShare(intent: Intent?) {
        intent ?: return
        val uris: List<Uri> = when (intent.action) {
            Intent.ACTION_SEND -> listOfNotNull(
                if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                else @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_STREAM)
            )
            Intent.ACTION_SEND_MULTIPLE ->
                (if (Build.VERSION.SDK_INT >= 33) intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                else @Suppress("DEPRECATION") intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)).orEmpty()
            else -> return
        }
        // Shared URIs carry a temporary read grant; only read them, never persist them.
        ShareInbox.attachments.value = uris.take(10).map { AgentRunner.attachmentFrom(this, it) }
        intent.getStringExtra(Intent.EXTRA_TEXT)?.let { ShareInbox.text.value = it.take(20_000) }
        setIntent(Intent(this, MainActivity::class.java))
    }
}
