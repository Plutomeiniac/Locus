package app.locus.ui.files

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.locus.data.MemoryEntity
import app.locus.ui.C
import app.locus.ui.EmptyState
import app.locus.ui.Hairline
import app.locus.ui.LocalApp
import app.locus.ui.ScreenScaffold
import app.locus.ui.fmtAgo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun MemoryScreen() {
    val app = LocalApp.current
    val scope = rememberCoroutineScope()
    val all by app.db.memory().all().collectAsStateWithLifecycle(emptyList())
    var query by remember { mutableStateOf("") }
    var adding by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<MemoryEntity?>(null) }
    var clearing by remember { mutableStateOf(false) }

    fun db(block: suspend () -> Unit) { scope.launch { withContext(Dispatchers.IO) { block() } } }

    val shown = if (query.isBlank()) all else all.filter { it.text.contains(query.trim(), ignoreCase = true) || it.source.contains(query.trim(), ignoreCase = true) }

    ScreenScaffold(
        "Memory",
        subtitle = "${all.size} saved",
        actions = {
            IconButton(onClick = { adding = true }) { Icon(Icons.Outlined.Add, "Add memory") }
            if (all.isNotEmpty()) IconButton(onClick = { clearing = true }) { Icon(Icons.Outlined.DeleteSweep, "Clear all memories") }
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            Note("Memories are stored only on this phone. The assistant sees the 25 most recent and pinned ones in each task.")
            if (all.isEmpty()) {
                EmptyState(Icons.Outlined.Memory, "Nothing remembered yet", "Ask Locus to remember something, or add a note yourself.", action = "Add memory" to { adding = true })
                return@Column
            }
            OutlinedTextField(
                query, { query = it }, singleLine = true, placeholder = { Text("Search memories") },
                leadingIcon = { Icon(Icons.Outlined.Search, null) },
                trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Outlined.Close, "Clear search") } },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            )
            LazyColumn(Modifier.fillMaxSize()) {
                if (shown.isEmpty()) item { Note("No memories match \"$query\".") }
                items(shown, key = { it.id }) { m ->
                    MemoryRow(
                        m,
                        onPin = { db { app.db.memory().update(m.copy(pinned = !m.pinned)) } },
                        onEdit = { editing = m },
                        onDelete = { db { app.db.memory().delete(m.id) } },
                    )
                    Hairline()
                }
            }
        }
    }

    if (adding) MemoryDialog("Add memory", "", onSave = { t -> adding = false; db { app.db.memory().insert(MemoryEntity(text = t, source = "user")) } }, onDismiss = { adding = false })
    editing?.let { m ->
        MemoryDialog("Edit memory", m.text, onSave = { t -> editing = null; db { app.db.memory().update(m.copy(text = t)) } }, onDismiss = { editing = null })
    }
    if (clearing) ConfirmDialog(
        "Clear all memories?", "All ${all.size} memories, including pinned ones, are deleted from this phone. This cannot be undone.", "Clear all",
        onConfirm = { clearing = false; db { app.db.memory().clear() } }, onDismiss = { clearing = false }, danger = true,
    )
}

@Composable
private fun MemoryRow(m: MemoryEntity, onPin: () -> Unit, onEdit: () -> Unit, onDelete: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 4.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.Top) {
        Column(Modifier.weight(1f).padding(top = 2.dp)) {
            Text(m.text, style = MaterialTheme.typography.bodyLarge)
            Text("${fmtAgo(m.createdAt)} · ${if (m.source == "user") "added by you" else "from ${m.source}"}",
                style = MaterialTheme.typography.bodySmall, color = C.textMuted)
        }
        IconButton(onClick = onPin) {
            Icon(if (m.pinned) Icons.Filled.PushPin else Icons.Outlined.PushPin, if (m.pinned) "Unpin" else "Pin",
                tint = if (m.pinned) C.accent else C.textFaint)
        }
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, "More actions", tint = C.textMuted) }
            DropdownMenu(menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("Edit") }, onClick = { menu = false; onEdit() })
                DropdownMenuItem(text = { Text(if (m.pinned) "Unpin" else "Pin") }, onClick = { menu = false; onPin() })
                DropdownMenuItem(text = { Text("Delete", color = C.danger) }, onClick = { menu = false; onDelete() })
            }
        }
    }
}

@Composable
private fun MemoryDialog(title: String, initial: String, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = C.surfaceHigh,
        title = { Text(title, style = MaterialTheme.typography.titleMedium) },
        text = {
            OutlinedTextField(text, { if (it.length <= 1000) text = it }, placeholder = { Text("e.g. Invoices go in /Documents/Invoices") },
                modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp))
        },
        confirmButton = { TextButton(onClick = { onSave(text.trim()) }, enabled = text.isNotBlank()) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
