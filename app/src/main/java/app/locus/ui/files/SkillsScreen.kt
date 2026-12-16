package app.locus.ui.files

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.locus.agent.Skill
import app.locus.ui.C
import app.locus.ui.EmptyState
import app.locus.ui.Hairline
import app.locus.ui.ListRow
import app.locus.ui.LocalApp
import app.locus.ui.Mono
import app.locus.ui.ScreenScaffold
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TRUST_WARNING = "Skills are instructions the assistant will follow. Only add skills you trust."

@Composable
fun SkillsScreen() {
    val app = LocalApp.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val snack = remember { SnackbarHostState() }
    var skills by remember { mutableStateOf(emptyList<Skill>()) }
    var menu by remember { mutableStateOf(false) }
    var creating by remember { mutableStateOf(false) }
    var viewing by remember { mutableStateOf<Skill?>(null) }
    var pending by remember { mutableStateOf<Skill?>(null) }

    // Every change also re-warms the prompt cache: enabled skills are part of the system prompt.
    fun io(block: () -> Unit) = scope.launch {
        try {
            withContext(Dispatchers.IO) { block() }
        } catch (e: CancellationException) { throw e } catch (e: Exception) { snack.showSnackbar(e.message ?: "Failed") }
        skills = withContext(Dispatchers.IO) { app.skills.all() }
        app.runner.warmUp()
    }
    LaunchedEffect(Unit) { skills = withContext(Dispatchers.IO) { app.skills.all() } }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) scope.launch {
            try {
                pending = withContext(Dispatchers.IO) {
                    val buf = ByteArray(Skill.MAX_BYTES + 1)
                    var n = 0
                    (ctx.contentResolver.openInputStream(uri) ?: throw IllegalArgumentException("Cannot open the file.")).use { input ->
                        while (n < buf.size) { val r = input.read(buf, n, buf.size - n); if (r < 0) break; n += r }
                    }
                    Skill.parse(String(buf, 0, n, Charsets.UTF_8))
                }
            } catch (e: CancellationException) { throw e } catch (e: Exception) { snack.showSnackbar("Not a valid skill: ${e.message}") }
        }
    }

    ScreenScaffold(
        "Skills",
        subtitle = "${skills.count { it.enabled }} of ${skills.size} on",
        actions = {
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.Add, "Add skill") }
                DropdownMenu(menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("New skill") }, onClick = { menu = false; creating = true })
                    DropdownMenuItem(text = { Text("Import .md file") }, onClick = { menu = false; importer.launch(arrayOf("text/*", "application/octet-stream")) })
                }
            }
        },
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                Note("When a request matches an enabled skill, the assistant reads its instructions first. Skills cannot skip approvals.")
                if (skills.isEmpty()) {
                    EmptyState(Icons.Outlined.AutoAwesome, "No skills", "Add a skill or import a .md file.", action = "New skill" to { creating = true })
                    return@Column
                }
                LazyColumn(Modifier.fillMaxSize()) {
                    items(skills, key = { it.slug }) { s ->
                        ListRow(s.name, subtitle = s.description, onClick = { viewing = s }, trailing = {
                            Switch(s.enabled, { on -> io { app.skills.setEnabled(s, on) } })
                        })
                        Hairline()
                    }
                }
            }
            SnackbarHost(snack, Modifier.align(Alignment.BottomCenter))
        }
    }

    viewing?.let { s ->
        AlertDialog(
            onDismissRequest = { viewing = null },
            containerColor = C.surfaceHigh,
            title = { Text(s.name, style = MaterialTheme.typography.titleMedium) },
            text = { SkillText(s) },
            confirmButton = { TextButton(onClick = { viewing = null }) { Text("Close") } },
            dismissButton = { TextButton(onClick = { viewing = null; io { app.skills.delete(s) } }) { Text("Delete", color = C.danger) } },
        )
    }

    pending?.let { s ->
        AlertDialog(
            onDismissRequest = { pending = null },
            containerColor = C.surfaceHigh,
            title = { Text("Add skill \"${s.name}\"?", style = MaterialTheme.typography.titleMedium) },
            text = {
                Column {
                    Text(TRUST_WARNING, style = MaterialTheme.typography.bodyMedium, color = C.warn)
                    SkillText(s)
                }
            },
            confirmButton = { TextButton(onClick = { pending = null; io { app.skills.add(s) } }) { Text("Add skill") } },
            dismissButton = { TextButton(onClick = { pending = null }) { Text("Cancel") } },
        )
    }

    if (creating) SkillEditor(onSave = { s -> creating = false; io { app.skills.add(s) } }, onDismiss = { creating = false })
}

@Composable
private fun SkillText(s: Skill) {
    Text(s.toMarkdown(), style = MaterialTheme.typography.bodySmall.copy(fontFamily = Mono),
        modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()).padding(top = 8.dp))
}

@Composable
private fun SkillEditor(onSave: (Skill) -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf("") }
    var desc by remember { mutableStateOf("") }
    var body by remember { mutableStateOf("") }
    val parsed = remember(name, desc, body) {
        runCatching { Skill.parse(Skill(name.trim().replace('\n', ' '), desc.trim().replace('\n', ' '), body).toMarkdown()) }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = C.surfaceHigh,
        title = { Text("New skill", style = MaterialTheme.typography.titleMedium) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(name, { if (it.length <= 60) name = it }, singleLine = true, label = { Text("Name") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(desc, { if (it.length <= 200) desc = it }, singleLine = true, label = { Text("Description (one line)") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(body, { body = it }, label = { Text("Instructions") }, modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp))
                parsed.exceptionOrNull()?.let { if (name.isNotBlank() && desc.isNotBlank() && body.isNotBlank()) Text(it.message ?: "", color = C.danger, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = { TextButton(onClick = { parsed.getOrNull()?.let(onSave) }, enabled = parsed.isSuccess) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
