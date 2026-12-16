package app.locus.ui.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.locus.agent.TimelineItem
import app.locus.ui.C
import app.locus.ui.EmptyState
import app.locus.ui.Hairline
import app.locus.ui.ListRow
import app.locus.ui.LocalApp
import app.locus.ui.LocalNavigate
import app.locus.ui.Mono
import app.locus.ui.Pill
import app.locus.ui.Routes
import app.locus.ui.ScreenScaffold
import app.locus.ui.SectionHeader
import app.locus.ui.fmtAgo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

internal fun statusColor(status: String) = when (status) {
    "done" -> C.ok
    "failed" -> C.danger
    "cancelled" -> C.textMuted
    else -> C.accent
}

private fun fmtElapsed(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return if (s < 3600) "%d:%02d".format(s / 60, s % 60) else "%d:%02d:%02d".format(s / 3600, (s / 60) % 60, s % 60)
}

@Composable
fun ActivityScreen() {
    val app = LocalApp.current
    val run by app.runner.state.collectAsStateWithLifecycle()
    val tasks by app.db.tasks().all().collectAsStateWithLifecycle(emptyList())
    val type = MaterialTheme.typography

    ScreenScaffold("Activity") { pad ->
        if (run.running) {
            val startedAt = tasks.firstOrNull { it.id == run.taskId }?.startedAt ?: run.timeline.firstOrNull()?.at
            val now by produceState(System.currentTimeMillis()) { while (true) { value = System.currentTimeMillis(); delay(1000) } }
            val list = rememberLazyListState()
            LaunchedEffect(run.timeline.size) { if (run.timeline.isNotEmpty()) list.animateScrollToItem(run.timeline.size) }
            LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = pad) {
                item("head") {
                    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 16.dp, top = 8.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(if (run.step > 0) "Step ${run.step}" else "Starting", style = type.titleMedium)
                            Text(
                                (startedAt?.let { "Running · ${fmtElapsed(now - it)}" } ?: "Running"),
                                style = type.bodySmall.copy(fontFamily = Mono), color = C.textMuted,
                            )
                        }
                        OutlinedButton(onClick = { app.runner.cancel() }, modifier = Modifier.height(48.dp)) {
                            Icon(Icons.Outlined.Stop, null, tint = C.danger)
                            Spacer(Modifier.width(6.dp))
                            Text("Stop", color = C.danger)
                        }
                    }
                    Hairline(inset = 0)
                }
                timelineItems(run.timeline, live = true)
                item("tail") {
                    val tail = cleanModelText(run.streaming).takeLast(600)
                    if (tail.isNotEmpty()) {
                        Text(tail, style = type.bodySmall.copy(fontFamily = Mono), color = C.textMuted,
                            modifier = Modifier.fillMaxWidth().padding(start = 48.dp, end = 20.dp, top = 6.dp, bottom = 24.dp))
                    }
                }
            }
        } else {
            val t = tasks.firstOrNull()
            if (t == null) {
                EmptyState(Icons.Outlined.AccountTree, "Nothing has run yet", "When Locus works on a request, each step appears here as it happens.",
                    Modifier.padding(pad))
            } else TaskSummary(t, pad)
        }
    }
}

@Composable
private fun TaskSummary(t: app.locus.data.TaskEntity, pad: androidx.compose.foundation.layout.PaddingValues) {
    val app = LocalApp.current
    val navigate = LocalNavigate.current
    val type = MaterialTheme.typography
    @android.annotation.SuppressLint("ProduceStateDoesNotAssignValue") // value is assigned; lint misreads the keyed overload
    val steps by produceState<List<TimelineItem>>(emptyList(), t.id, t.steps) { value = withContext(Dispatchers.Default) { app.runner.decodeSteps(t) } }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = pad) {
        item("last") {
            SectionHeader("Last task")
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp)) {
                Text(t.request.ifBlank { "(attachment only)" }, style = type.bodyLarge, maxLines = 4)
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Pill(t.status.replaceFirstChar { it.uppercase() }, statusColor(t.status))
                    Spacer(Modifier.width(10.dp))
                    Text(
                        listOfNotNull(fmtAgo(t.startedAt), t.endedAt?.let { fmtMillis(it - t.startedAt) }, t.model.ifBlank { null }).joinToString(" · "),
                        style = type.bodySmall, color = C.textMuted,
                    )
                }
            }
            ListRow("Open task details", onClick = { navigate(Routes.task(t.id)) },
                trailing = { Icon(Icons.AutoMirrored.Outlined.ArrowForward, null, tint = C.textFaint) })
            Hairline(inset = 0)
            Spacer(Modifier.height(6.dp))
        }
        timelineItems(steps)
    }
}
