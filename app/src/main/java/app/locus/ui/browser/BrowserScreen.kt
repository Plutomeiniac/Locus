package app.locus.ui.browser

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.locus.agent.WebUrl
import app.locus.ui.C
import app.locus.ui.EmptyState
import app.locus.ui.LocalApp
import app.locus.ui.ScreenScaffold
import java.net.URLEncoder

/** Shows the agent's shared WebView. The user can browse and log in here; the agent then uses the same cookies. */
@Composable
fun BrowserScreen() {
    val browser = LocalApp.current.browser
    val st by browser.state.collectAsStateWithLifecycle()
    val focus = LocalFocusManager.current
    var input by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf(false) }

    LaunchedEffect(st.url) { if (!editing) input = st.url }
    BackHandler(enabled = st.canBack) { browser.goBack() }
    LifecycleResumeEffect(Unit) {
        browser.resume()
        onPauseOrDispose { browser.pause() }
    }

    fun go() {
        val q = input.trim()
        if (q.isEmpty()) return
        browser.load(WebUrl.normalize(q) ?: ("https://duckduckgo.com/?q=" + URLEncoder.encode(q, "UTF-8")))
        focus.clearFocus()
    }

    ScreenScaffold(
        title = "Browser",
        subtitle = st.title.ifBlank { null },
        actions = {
            IconButton(onClick = { browser.goBack() }, enabled = st.canBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") }
            IconButton(onClick = { browser.goForward() }, enabled = st.canForward) { Icon(Icons.AutoMirrored.Outlined.ArrowForward, "Forward") }
            IconButton(onClick = { browser.reload() }, enabled = st.url.isNotEmpty()) { Icon(Icons.Outlined.Refresh, "Reload") }
        },
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad)) {
            TextField(
                value = input, onValueChange = { input = it },
                placeholder = { Text("Search or enter address", color = C.textFaint) },
                textStyle = MaterialTheme.typography.bodyMedium,
                singleLine = true,
                shape = RoundedCornerShape(22.dp),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { go() }),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = C.surfaceHigh, unfocusedContainerColor = C.surfaceHigh,
                    focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                    cursorColor = C.accent,
                ),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp).heightIn(min = 48.dp)
                    .onFocusChanged { editing = it.isFocused; if (!it.isFocused) input = st.url },
            )
            if (st.loading) LinearProgressIndicator(Modifier.fillMaxWidth(), color = C.accent, trackColor = C.surfaceHigh)
            if (st.agentActive) {
                Row(Modifier.fillMaxWidth().background(C.accentDim).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.SmartToy, null, tint = C.accent, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(10.dp))
                    Text("Locus is using this page. Typing and pressing buttons need your approval.", style = MaterialTheme.typography.bodySmall, color = C.accent)
                }
            }
            Box(Modifier.fillMaxSize()) {
                AndroidView(
                    factory = { ctx -> browser.attach(ctx) },
                    onRelease = { browser.detach(it) },
                    modifier = Modifier.fillMaxSize(),
                )
                if (st.url.isEmpty()) Box(Modifier.fillMaxSize().background(C.bg)) {
                    EmptyState(Icons.Outlined.Language, "Browse the web", "Pages open here, for you and for the agent. Log in to sites here yourself; Locus never types passwords.")
                }
            }
        }
    }
}
