package app.locus.ui.files

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.locus.agent.Undo
import app.locus.data.OperationEntity
import app.locus.data.TaskEntity
import app.locus.ui.C
import app.locus.ui.EmptyState
import app.locus.ui.Hairline
import app.locus.ui.LocalApp
import app.locus.ui.LocalNavigate
import app.locus.ui.Mono
import app.locus.ui.Pill
import app.locus.ui.Routes
import app.locus.ui.ScreenScaffold
import app.locus.ui.SectionHeader
import app.locus.ui.Stat
import app.locus.ui.chat.timelineItems
import app.locus.ui.fmtAgo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun statusColor(s: String): Color = when (s) {
    "done" -> C.ok
    "running" -> C.accent
    "failed" -> C.danger
    else -> C.textMuted
}

private fun kindLabel(kind: String) = when (kind) {
    "CREATE" -> "Created"
    "COPY" -> "Copied"
    "MOVE" -> "Moved"
    "RENAME" -> "Renamed"
    "TRASH" -> "Moved to trash"
    "OVERWRITE" -> "Overwrote"
    "REPORT" -> "Wrote report"
    else -> kind.lowercase().replaceFirstChar { it.uppercase() }
}

private fun fmtDuration(ms: Long): String {
    val s = ms / 1000
    return when {
        s < 1 -> "$ms ms"
        s < 60 -> "$s s"
        s < 3600 -> "${s / 60} min ${s % 60} s"
        else -> "${s / 3600} h ${s % 3600 / 60} min"
    }
}

@Composable
fun HistoryScreen() {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val snack = remember { SnackbarHostState() }
    Box(Modifier.fillMaxSize()) {
        ScreenScaffold("History") { pad ->
            Column(Modifier.padding(pad).fillMaxSize()) {
                TabRow(selectedTabIndex = tab, containerColor = C.bg, contentColor = C.accent, divider = { Hairline(inset = 0) }) {
                    listOf("Tasks", "File changes").forEachIndexed { i, label ->
                        Tab(selected = tab == i, onClick = { tab = i }, text = { Text(label) }, selectedContentColor = C.text, unselectedContentColor = C.textMuted)
                    }
                }
                if (tab == 0) TaskList() else OpsList(snack)
            }
        }
        SnackbarHost(snack, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(16.dp))
    }
}

@Composable
private fun TaskList() {
    val app = LocalApp.current
    val navigate = LocalNavigate.current
    val tasks by app.db.tasks().all().collectAsStateWithLifecycle(emptyList())
    if (tasks.isEmpty()) {
        EmptyState(Icons.Outlined.History, "No tasks yet", "Every request you give Locus is recorded here with each step it took.")
        return
    }
    LazyColumn(Modifier.fillMaxSize()) {
        items(tasks, key = { it.id }) { t ->
            Row(Modifier.fillMaxWidth().clickable { navigate(Routes.task(t.id)) }.padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(t.request, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(
                        listOfNotNull(t.model.ifBlank { null }, "${t.tokens} tokens", fmtAgo(t.startedAt)).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall, color = C.textMuted, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(12.dp))
                Pill(t.status, statusColor(t.status))
            }
            Hairline()
        }
    }
}

@Composable
private fun OpsList(snack: SnackbarHostState) {
    val app = LocalApp.current
    val scope = rememberCoroutineScope()
    val ops by app.db.ops().all().collectAsStateWithLifecycle(emptyList())
    var confirm by remember { mutableStateOf<OperationEntity?>(null) }
    if (ops.isEmpty()) {
        EmptyState(Icons.Outlined.SwapHoriz, "No file changes yet", "Every file Locus creates, moves, renames or deletes is listed here and can be undone.")
        return
    }
    LazyColumn(Modifier.fillMaxSize()) {
        items(ops, key = { it.id }) { op -> OpRow(op, onUndo = { confirm = op }); Hairline() }
    }
    confirm?.let { op ->
        ConfirmDialog(
            "Undo this change?", "${kindLabel(op.kind)}: ${op.source.ifBlank { op.target }}${if (op.source.isNotBlank() && op.target.isNotBlank()) " → ${op.target}" else ""}",
            "Undo",
            onConfirm = { confirm = null; undoOne(scope, app, op, snack) },
            onDismiss = { confirm = null },
        )
    }
}

private fun undoOne(scope: CoroutineScope, app: app.locus.LocusApp, op: OperationEntity, snack: SnackbarHostState, after: () -> Unit = {}) {
    scope.launch {
        val r = runCatching { withContext(Dispatchers.IO) { Undo.undo(op, app.fs, app.db) } }
        after()
        snack.showSnackbar(r.fold({ "Undone: ${kindLabel(op.kind).lowercase()} ${op.target.ifBlank { op.source }}" }, { it.userMessage() }))
    }
}

@Composable
private fun OpRow(op: OperationEntity, onUndo: (() -> Unit)?) {
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(kindLabel(op.kind), style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.width(8.dp))
                Text(fmtAgo(op.createdAt), style = MaterialTheme.typography.bodySmall, color = C.textFaint)
                if (op.undone) { Spacer(Modifier.width(8.dp)); Pill("Undone", C.textMuted) }
            }
            val mono = MaterialTheme.typography.bodySmall.copy(fontFamily = Mono)
            if (op.source.isNotBlank()) Text(op.source, style = mono, color = C.textMuted, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (op.target.isNotBlank() && op.target != op.source) Text("→ ${op.target}", style = mono, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (onUndo != null && op.undoable && !op.undone) TextButton(onClick = onUndo) { Text("Undo") }
    }
}

@Composable
fun TaskDetailScreen(taskId: Long, onBack: () -> Unit) {
    val app = LocalApp.current
    val scope = rememberCoroutineScope()
    val snack = remember { SnackbarHostState() }
    val task by remember(taskId) { app.db.tasks().observe(taskId) }.collectAsStateWithLifecycle(null)
    var ops by remember { mutableStateOf<List<OperationEntity>>(emptyList()) }
    var opsTick by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var confirmOne by remember { mutableStateOf<OperationEntity?>(null) }
    var confirmAll by remember { mutableStateOf(false) }

    LaunchedEffect(taskId, opsTick, task?.status) { ops = withContext(Dispatchers.IO) { app.db.ops().forTask(taskId) } }

    Box(Modifier.fillMaxSize()) {
        ScreenScaffold("Task", subtitle = task?.let { fmtAgo(it.startedAt) }, onBack = onBack) { pad ->
            val t: TaskEntity? = task
            if (t == null) {
                Box(Modifier.padding(pad)) { Note("Loading…") }
            } else {
                val steps = remember(t.steps) { app.runner.decodeSteps(t) }
                val undoable = ops.filter { it.undoable && !it.undone }
                LazyColumn(Modifier.padding(pad).fillMaxSize()) {
                    item {
                        Text(t.request, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 10.dp))
                        Row(Modifier.padding(horizontal = 20.dp)) { Pill(t.status, statusColor(t.status)) }
                        Spacer(Modifier.height(8.dp))
                        Stat("Model", t.model.ifBlank { "—" })
                        Stat("Duration", t.endedAt?.let { fmtDuration(it - t.startedAt) } ?: if (t.status == "running") "Running" else "—")
                        Stat("Tokens", t.tokens.toString())
                        SectionHeader("Steps")
                    }
                    if (steps.isEmpty()) item { Note(if (t.status == "running") "Steps appear here when the task finishes." else "No steps were recorded.") }
                    timelineItems(steps)
                    item {
                        SectionHeader("File changes", trailing = {
                            if (undoable.isNotEmpty()) TextButton(onClick = { confirmAll = true }, enabled = !busy) { Text("Undo all") }
                        })
                        if (ops.isEmpty()) Note("This task did not change any files.")
                    }
                    items(ops, key = { "op-${it.id}" }) { op ->
                        OpRow(op, onUndo = if (busy) null else ({ confirmOne = op }))
                        Hairline()
                    }
                    item { Spacer(Modifier.navigationBarsPadding().padding(bottom = 24.dp)) }
                }
            }
        }
        SnackbarHost(snack, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(16.dp))
    }

    confirmOne?.let { op ->
        ConfirmDialog(
            "Undo this change?", "${kindLabel(op.kind)}: ${op.target.ifBlank { op.source }}", "Undo",
            onConfirm = { confirmOne = null; undoOne(scope, app, op, snack) { opsTick++ } },
            onDismiss = { confirmOne = null },
        )
    }

    if (confirmAll) {
        val todo = ops.filter { it.undoable && !it.undone }
        ConfirmDialog(
            "Undo all ${todo.size} changes?", "Changes are reversed newest first. Undo stops at the first change that cannot be reversed.", "Undo all",
            onConfirm = {
                confirmAll = false
                scope.launch {
                    busy = true
                    var done = 0
                    val err = withContext<String?>(Dispatchers.IO) {
                        for (op in todo) {
                            try {
                                Undo.undo(op, app.fs, app.db); done++
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                return@withContext "Undid $done of ${todo.size}. Stopped at ${kindLabel(op.kind).lowercase()} ${op.target.ifBlank { op.source }}: ${e.userMessage()}"
                            }
                        }
                        null
                    }
                    busy = false; opsTick++
                    snack.showSnackbar(err ?: "Undid $done change(s).")
                }
            },
            onDismiss = { confirmAll = false },
        )
    }
}
