package app.locus

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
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
}

class MainActivity : ComponentActivity() {
    override fun onResume() { super.onResume(); visible = true }
    override fun onPause() { visible = false; super.onPause() }

    companion object { @Volatile var visible = false }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // Approvals must not be tappable through another app's overlay (tapjacking; Android 10/11).
        window.decorView.filterTouchesWhenObscured = true
        handleShare(intent)
        val app = application as LocusApp
        setContent {
            LocusTheme {
                CompositionLocalProvider(LocalApp provides app) {
                    val settings by produceState<Boolean?>(null) { value = app.settings.get().onboarded }
                    val shared by ShareInbox.attachments.collectAsState()
                    settings?.let { onboarded -> AppScaffold(startOnboarding = !onboarded, pendingShare = shared.isNotEmpty()) }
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
        val files = uris.filter(::isShareable).take(10).map { AgentRunner.attachmentFrom(this, it) }
        // Shared text is untrusted like a file: it becomes a neutralized attachment, never the user's own words.
        val text = intent.getStringExtra(Intent.EXTRA_TEXT)?.takeIf { it.isNotBlank() }
            ?.let { listOf(Attachment(null, "Shared text", "text/plain", it.take(20_000))) }.orEmpty()
        ShareInbox.attachments.value = files + text
        setIntent(Intent(this, MainActivity::class.java))
    }

    /**
     * Only content:// URIs from other apps. Refuses Locus's own providers and documents inside folders
     * Locus holds a grant for, so a sender cannot use Locus's permissions to read what it cannot.
     */
    private fun isShareable(uri: Uri): Boolean {
        if (uri.scheme != "content") return false
        val auth = uri.authority ?: return false
        if (auth.startsWith(packageName)) return false
        val docId = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull() ?: return true
        return contentResolver.persistedUriPermissions.none { p ->
            p.uri.authority == auth && runCatching { DocumentsContract.getTreeDocumentId(p.uri) }.getOrNull()
                ?.let { tree -> docId == tree || docId.startsWith(if (tree.endsWith(":") || tree.endsWith("/")) tree else "$tree/") } == true
        }
    }
}
