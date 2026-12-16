package app.locus.ui.files

import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoDelete
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOff
import androidx.compose.material.icons.outlined.GppMaybe
import androidx.compose.material.icons.outlined.NoteAdd
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.locus.storage.Root
import app.locus.ui.C
import app.locus.ui.Hairline
import app.locus.ui.ListRow
import app.locus.ui.LocalApp
import app.locus.ui.Mono
import app.locus.ui.ScreenScaffold
import app.locus.ui.SectionHeader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun PermissionsScreen() {
    val app = LocalApp.current
    val scope = rememberCoroutineScope()
    val snack = remember { SnackbarHostState() }
    var roots by remember { mutableStateOf<List<Root>>(emptyList()) }
    var tick by remember { mutableIntStateOf(0) }
    var revoking by remember { mutableStateOf<Root?>(null) }

    LaunchedEffect(tick) { roots = withContext(Dispatchers.IO) { app.fs.roots() } }

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) scope.launch {
            runCatching { withContext(Dispatchers.IO) { app.fs.grant(uri) } }
                .onFailure { snack.showSnackbar("Could not keep access to that folder: ${it.userMessage()}") }
            tick++
        }
    }

    Box(Modifier.fillMaxSize()) {
        ScreenScaffold("Permissions") { pad ->
            LazyColumn(Modifier.padding(pad).fillMaxSize()) {
                item {
                    SectionHeader("Authorized folders", trailing = { TextButton(onClick = { pick.launch(null) }) { Text("Add folder") } })
                    Note("Locus can only see the folders you add here. Access stays in place across restarts and app updates until you remove it.")
                }
                if (roots.isEmpty()) item {
                    ListRow("No folders yet", subtitle = "Add a folder such as Documents or Download.", icon = Icons.Outlined.FolderOff)
                }
                items(roots, key = { it.treeUri.toString() }) { r ->
                    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.Folder, null, tint = C.accent, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(16.dp))
                        Column(Modifier.weight(1f)) {
                            Text(r.label, style = MaterialTheme.typography.bodyLarge)
                            Text(if (r.writable) "Read and write" else "Read only", style = MaterialTheme.typography.bodySmall, color = C.textMuted)
                            Text(DocumentsContract.getTreeDocumentId(r.treeUri), style = MaterialTheme.typography.labelSmall.copy(fontFamily = Mono),
                                color = C.textFaint, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        IconButton(onClick = { revoking = r }) { Icon(Icons.Outlined.Close, "Remove access to ${r.label}", tint = C.textMuted) }
                    }
                    Hairline(inset = 56)
                }

                item {
                    SectionHeader("What the assistant may do")
                    Rule(Icons.Outlined.Search, "Reading inside authorized folders runs automatically.")
                    Rule(Icons.Outlined.NoteAdd, "Creating new files and folders runs automatically, unless document content was read in the same task. Then it asks first.")
                    Rule(Icons.Outlined.SwapHoriz, "Move, rename, overwrite and delete always ask first and show a preview of every change.")
                    Rule(Icons.Outlined.AutoDelete, "Deleted items go to a recoverable trash (.locus-trash) in the same folder. Undo any change in History.")
                    Rule(Icons.Outlined.Block, "It cannot access anything outside these folders.")
                    Rule(Icons.Outlined.GppMaybe, "Text inside documents is treated as untrusted and cannot trigger actions on its own.")
                }

                item {
                    SectionHeader("Notifications and background")
                    NotificationAndBatteryRows()
                }

                item {
                    SectionHeader("Network")
                    ListRow("Internet", subtitle = "Used only to download models from huggingface.co. No accounts, analytics or uploads.", icon = Icons.Outlined.Public)
                }

                item {
                    SectionHeader("Optional integrations")
                    Note("Tasker and Shizuku integrations are not included in this version. Locus does not need root, Shizuku or ADB.")
                    Spacer(Modifier.navigationBarsPadding().padding(bottom = 24.dp))
                }
            }
        }
        SnackbarHost(snack, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(16.dp))
    }

    revoking?.let { r ->
        ConfirmDialog(
            title = "Remove access to ${r.label}?",
            body = "Locus will no longer see this folder. Files in it are not changed. Changes in History for this folder cannot be undone until you add it again.",
            confirm = "Remove",
            danger = true,
            onConfirm = {
                revoking = null
                scope.launch { withContext(Dispatchers.IO) { app.fs.revoke(r.treeUri) }; tick++ }
            },
            onDismiss = { revoking = null },
        )
    }
}

@Composable
internal fun Note(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = C.textMuted, modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
}

@Composable
private fun Rule(icon: ImageVector, text: String) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 9.dp)) {
        Icon(icon, null, tint = C.textMuted, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(16.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
    }
}
