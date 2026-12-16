package app.locus.ui.chat

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.locus.ShareInbox
import app.locus.agent.AgentRunner
import app.locus.agent.Attachment
import app.locus.agent.ToolCallParser
import app.locus.data.MessageEntity
import app.locus.engine.EngineState
import app.locus.engine.GpuProbe
import app.locus.engine.GpuStatus
import app.locus.ui.C
import app.locus.ui.Hairline
import app.locus.ui.LocalApp
import app.locus.ui.LocalNavigate
import app.locus.ui.Mono
import app.locus.ui.Routes
import app.locus.ui.ScreenScaffold
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val pickMimes = arrayOf(
    "application/pdf", "text/*",
    "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "application/json",
)

private val suggestions = listOf(
    "Find duplicate files in my Downloads",
    "Summarize the PDFs in Documents",
    "Organize Downloads by file type",
    "What folders can you access?",
)

/** A chat row: a single message, or a run of consecutive tool turns collapsed into one line. */
private sealed interface ChatRow { val key: String }
private data class MsgRow(val m: MessageEntity) : ChatRow { override val key get() = "m${m.id}" }
private data class ToolsRow(val ms: List<MessageEntity>) : ChatRow { override val key get() = "t${ms.first().id}" }

private fun group(messages: List<MessageEntity>): List<ChatRow> {
    val out = ArrayList<ChatRow>()
    val run = ArrayList<MessageEntity>()
    fun flush() { if (run.isNotEmpty()) { out += ToolsRow(run.toList()); run.clear() } }
    for (m in messages) {
        if (m.role == "assistant_tool" || m.role == "tool") run += m else { flush(); out += MsgRow(m) }
    }
    flush()
    return out
}

private val attachRe = Regex("<attachment name=\"([^\"]*)\">")

/** User rows store extracted attachment text inline; show only the typed text plus the file names. */
private fun splitUser(content: String): Pair<String, List<String>> =
    content.substringBefore("\n\n<attachment name=\"").trim() to
        attachRe.findAll(content).map { it.groupValues[1] }.toList()

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ChatScreen(conversationId: Long) {
    val app = LocalApp.current
    val navigate = LocalNavigate.current
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    var activeId by rememberSaveable(conversationId) { mutableLongStateOf(conversationId) }
    // Set after sending from a new chat: the task id that was current before the send, so we can adopt the new conversation.
    var awaitingAfterTask by rememberSaveable(conversationId) { mutableStateOf<Long?>(null) }
    var awaiting by rememberSaveable(conversationId) { mutableStateOf(false) }
    var input by rememberSaveable { mutableStateOf("") }
    val attachments = remember { mutableStateListOf<Attachment>() }

    val run by app.runner.state.collectAsStateWithLifecycle()
    val engine by app.engine.state.collectAsStateWithLifecycle()
    val messages by remember(activeId) { if (activeId >= 0) app.db.chat().messages(activeId) else flowOf(emptyList()) }
        .collectAsStateWithLifecycle(emptyList())
    val rootCount by produceState<Int?>(null) { value = withContext(Dispatchers.IO) { runCatching { app.fs.roots().size }.getOrDefault(0) } }

    LaunchedEffect(run.taskId, run.conversationId, awaiting) {
        val cid = run.conversationId
        if (awaiting && cid != null && run.taskId != awaitingAfterTask) { activeId = cid; awaiting = false }
    }

    // Shared content waits in ShareInbox until it is sent.
    LaunchedEffect(Unit) { ShareInbox.attachments.collect { list -> list.forEach { if (it !in attachments) attachments += it } } }
    LaunchedEffect(Unit) { ShareInbox.text.collect { if (it.isNotEmpty() && input.isBlank()) input = it } }

    LaunchedEffect(Unit) {
        if (app.engine.state.value !is EngineState.Empty) return@LaunchedEffect
        try {
            val s = app.settings.get()
            val file = withContext(Dispatchers.IO) { s.activeModel?.let { app.models.file(it) } } ?: return@LaunchedEffect
            val gpu = s.gpu && withContext(Dispatchers.IO) { GpuProbe.cached(context) }?.status == GpuStatus.AVAILABLE
            app.engine.load(file, s, useGpu = gpu)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            snackbar.showSnackbar(e.message ?: "Could not load the model.")
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) scope.launch {
            val picked = withContext(Dispatchers.IO) { uris.map { AgentRunner.attachmentFrom(context, it) } }
            picked.forEach { if (attachments.none { a -> a.uri == it.uri }) attachments += it }
        }
    }

    val runningHere = run.running && (awaiting || (activeId >= 0 && run.conversationId == activeId))
    val busyElsewhere = run.running && !runningHere
    val canSend = !run.running && !awaiting && (input.isNotBlank() || attachments.isNotEmpty())

    fun send() {
        val before = run.taskId
        if (app.runner.send(activeId.takeIf { it >= 0 }, input, attachments.toList())) {
            if (activeId < 0) { awaitingAfterTask = before; awaiting = true }
            input = ""
            attachments.clear()
            ShareInbox.attachments.value = emptyList()
            ShareInbox.text.value = ""
        }
    }

    fun copy(text: String) {
        clipboard.setText(AnnotatedString(text))
        scope.launch { snackbar.showSnackbar("Copied") }
    }

    val subtitle = when (val e = engine) {
        is EngineState.Ready -> "${e.model.name} · ${e.model.ctx} ctx"
        is EngineState.Loading -> "Loading…"
        is EngineState.Empty -> "No model — tap to choose"
        is EngineState.Failed -> e.message
    }

    ScreenScaffold(
        title = "Locus",
        subtitle = subtitle,
        actions = {
            IconButton(onClick = { navigate(Routes.MODELS) }) {
                Icon(Icons.Outlined.Psychology, "Choose model", tint = if (engine is EngineState.Ready) C.textMuted else C.accent)
            }
        },
        bottomBar = {
            Composer(
                input = input, onInput = { input = it },
                attachments = attachments,
                onRemove = { a -> attachments.remove(a); ShareInbox.attachments.value = ShareInbox.attachments.value - a },
                onAttach = { picker.launch(pickMimes) },
                running = runningHere, busyElsewhere = busyElsewhere, canSend = canSend,
                onSend = ::send, onStop = { app.runner.cancel() },
                onOpenActivity = { navigate(Routes.ACTIVITY) },
            )
        },
    ) { pad ->
        Box(Modifier.fillMaxSize().padding(pad)) {
            val rows = remember(messages) { group(messages) }
            val list = rememberLazyListState()
            val stream = if (runningHere) cleanModelText(run.streaming) else ""
            LaunchedEffect(rows.size, runningHere) { if (list.firstVisibleItemIndex <= 1) list.animateScrollToItem(0) }
            LaunchedEffect(stream.length) { if (runningHere && list.firstVisibleItemIndex <= 1) list.scrollToItem(0) }

            if (rows.isEmpty() && !runningHere && !awaiting) {
                Welcome(rootCount, onPick = { input = it }, onPermissions = { navigate(Routes.PERMISSIONS) })
            } else {
                // Reversed so the newest content stays anchored to the composer while streaming.
                LazyColumn(Modifier.fillMaxSize(), state = list, reverseLayout = true) {
                    if (runningHere) item("live") {
                        LiveTurn(run.step, run.timeline.lastOrNull()?.title, stream) { navigate(Routes.ACTIVITY) }
                    }
                    items(rows.asReversed(), key = { it.key }) { r ->
                        when (r) {
                            is ToolsRow -> ToolsLine(r.ms)
                            is MsgRow -> MessageView(r.m, ::copy)
                        }
                    }
                    item("top") { Spacer(Modifier.height(12.dp)) }
                }
            }
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MessageView(m: MessageEntity, copy: (String) -> Unit) {
    val type = MaterialTheme.typography
    when (m.role) {
        "user" -> {
            val (text, files) = remember(m.content) { splitUser(m.content) }
            Column(Modifier.fillMaxWidth().padding(start = 56.dp, end = 16.dp, top = 14.dp, bottom = 6.dp), horizontalAlignment = Alignment.End) {
                files.forEach { FileTag(it) }
                if (text.isNotEmpty()) Text(
                    text, style = type.bodyLarge, color = C.text,
                    modifier = Modifier.background(C.surfaceHigh, RoundedCornerShape(18.dp))
                        .combinedClickable(onClick = {}, onLongClick = { copy(text) }, onLongClickLabel = "Copy")
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                )
            }
        }
        "error" -> Text(
            m.content, style = type.bodyMedium, color = C.danger,
            modifier = Modifier.fillMaxWidth().combinedClickable(onClick = {}, onLongClick = { copy(m.content) }, onLongClickLabel = "Copy")
                .padding(horizontal = 20.dp, vertical = 8.dp),
        )
        else -> {
            val text = remember(m.content) { cleanModelText(m.content) }
            MarkdownText(
                text,
                Modifier.fillMaxWidth().combinedClickable(onClick = {}, onLongClick = { copy(text) }, onLongClickLabel = "Copy")
                    .padding(horizontal = 20.dp, vertical = 10.dp),
            )
        }
    }
}

@Composable
private fun FileTag(name: String) {
    Row(Modifier.padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Outlined.Description, null, tint = C.textMuted, modifier = Modifier.size(14.dp))
        Spacer(Modifier.width(6.dp))
        Text(name, style = MaterialTheme.typography.bodySmall, color = C.textMuted)
    }
}

@Composable
private fun ToolsLine(ms: List<MessageEntity>) {
    var open by rememberSaveable(ms.first().id) { mutableStateOf(false) }
    val calls = remember(ms) { ms.filter { it.role == "assistant_tool" }.flatMap { ToolCallParser.parse(it.content).calls.map { c -> c.name } } }
    val results = ms.filter { it.role == "tool" }
    val n = maxOf(calls.size, results.size)
    val type = MaterialTheme.typography
    Column(Modifier.fillMaxWidth().animateContentSize()) {
        Row(
            Modifier.fillMaxWidth().clickable { open = !open }.heightIn(min = 48.dp).padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(if (n == 1) "Used 1 tool" else "Used $n tools", style = type.bodyMedium, color = C.textMuted)
            if (calls.isNotEmpty()) Text(
                "  ·  " + calls.distinct().joinToString(", "), style = type.bodySmall.copy(fontFamily = Mono), color = C.textFaint,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
            )
            Spacer(Modifier.weight(1f))
            Icon(if (open) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, if (open) "Hide tool results" else "Show tool results", tint = C.textFaint)
        }
        AnimatedVisibility(open, enter = fadeIn(), exit = fadeOut()) {
            Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                results.forEach { r ->
                    val t = r.content.trim()
                    Text(
                        if (t.length > 1200) t.take(1200) + "\n…" else t,
                        style = type.bodySmall.copy(fontFamily = Mono), color = C.textMuted,
                        modifier = Modifier.fillMaxWidth().background(C.surface, RoundedCornerShape(8.dp)).padding(10.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun LiveTurn(step: Int, last: String?, stream: String, onStatus: () -> Unit) {
    val type = MaterialTheme.typography
    Column(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        Row(
            Modifier.fillMaxWidth().clickable(onClick = onStatus).heightIn(min = 48.dp).padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(6.dp).background(C.accent, RoundedCornerShape(50)))
            Spacer(Modifier.width(10.dp))
            Text(
                listOfNotNull(if (step > 0) "Step $step" else "Starting", last?.takeIf { step > 0 && it != "Step $step" }).joinToString(" · "),
                style = type.bodyMedium, color = C.textMuted, modifier = Modifier.weight(1f),
            )
            Icon(Icons.AutoMirrored.Outlined.ArrowForward, "Open activity", tint = C.textFaint, modifier = Modifier.size(18.dp))
        }
        if (stream.isNotEmpty()) MarkdownText(stream, Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp))
    }
}

@Composable
private fun Welcome(rootCount: Int?, onPick: (String) -> Unit, onPermissions: () -> Unit) {
    val type = MaterialTheme.typography
    Column(Modifier.fillMaxSize().padding(top = 48.dp), verticalArrangement = Arrangement.Bottom) {
        Text("What should we work on?", style = type.headlineSmall, modifier = Modifier.padding(horizontal = 20.dp))
        Spacer(Modifier.height(6.dp))
        Text("Locus runs entirely on this device and only touches folders you allow.", style = type.bodyMedium, color = C.textMuted,
            modifier = Modifier.padding(horizontal = 20.dp))
        Spacer(Modifier.height(18.dp))
        if (rootCount == 0) {
            Row(
                Modifier.fillMaxWidth().clickable(onClick = onPermissions).heightIn(min = 48.dp).padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("No folders allowed yet. Choose folders Locus may use", style = type.bodyMedium, color = C.accent, modifier = Modifier.weight(1f))
                Icon(Icons.AutoMirrored.Outlined.ArrowForward, null, tint = C.accent, modifier = Modifier.size(18.dp))
            }
            Spacer(Modifier.height(8.dp))
        }
        suggestions.forEach { s ->
            Hairline()
            Text(s, style = type.bodyLarge, color = C.text,
                modifier = Modifier.fillMaxWidth().clickable { onPick(s) }.heightIn(min = 48.dp).padding(horizontal = 20.dp, vertical = 13.dp))
        }
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun Composer(
    input: String, onInput: (String) -> Unit,
    attachments: List<Attachment>, onRemove: (Attachment) -> Unit, onAttach: () -> Unit,
    running: Boolean, busyElsewhere: Boolean, canSend: Boolean,
    onSend: () -> Unit, onStop: () -> Unit, onOpenActivity: () -> Unit,
) {
    val type = MaterialTheme.typography
    Column(Modifier.fillMaxWidth().background(C.bg).navigationBarsPadding().imePadding()) {
        AnimatedVisibility(busyElsewhere, enter = fadeIn(), exit = fadeOut()) {
            Row(
                Modifier.fillMaxWidth().clickable(onClick = onOpenActivity).heightIn(min = 40.dp).padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Another task is running. Sending is paused until it finishes.", style = type.bodySmall, color = C.textMuted, modifier = Modifier.weight(1f))
                Text("View", style = type.labelMedium, color = C.accent)
            }
        }
        if (attachments.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                attachments.forEach { a ->
                    Row(
                        Modifier.background(C.surfaceHigh, RoundedCornerShape(50)).padding(start = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Outlined.Description, null, tint = C.textMuted, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(a.name, style = type.bodySmall, color = C.text, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 200.dp))
                        IconButton(onClick = { onRemove(a) }) { Icon(Icons.Outlined.Close, "Remove ${a.name}", tint = C.textMuted, modifier = Modifier.size(16.dp)) }
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 8.dp, top = 6.dp, bottom = 8.dp), verticalAlignment = Alignment.Bottom) {
            IconButton(onClick = onAttach) { Icon(Icons.Outlined.AttachFile, "Attach files", tint = C.textMuted) }
            TextField(
                value = input, onValueChange = onInput,
                placeholder = { Text("Ask about your files", color = C.textFaint) },
                textStyle = type.bodyLarge,
                maxLines = 6,
                shape = RoundedCornerShape(22.dp),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = C.surfaceHigh, unfocusedContainerColor = C.surfaceHigh, disabledContainerColor = C.surfaceHigh,
                    focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent, disabledIndicatorColor = Color.Transparent,
                    cursorColor = C.accent,
                ),
                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
            )
            Spacer(Modifier.width(4.dp))
            if (running) {
                IconButton(onClick = onStop) { Icon(Icons.Outlined.Stop, "Stop", tint = C.danger) }
            } else {
                IconButton(
                    onClick = onSend, enabled = canSend,
                    colors = IconButtonDefaults.iconButtonColors(contentColor = C.accent, disabledContentColor = C.textFaint),
                ) { Icon(Icons.AutoMirrored.Filled.Send, "Send") }
            }
        }
    }
}
