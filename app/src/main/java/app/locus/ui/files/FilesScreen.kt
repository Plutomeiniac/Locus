package app.locus.ui.files

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Android
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.DriveFileMove
import androidx.compose.material.icons.outlined.DriveFileRenameOutline
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOff
import androidx.compose.material.icons.outlined.FolderZip
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.TableChart
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.locus.ShareInbox
import app.locus.agent.Attachment
import app.locus.agent.Plan
import app.locus.agent.Tool
import app.locus.agent.Tools
import app.locus.storage.AgentPath
import app.locus.storage.FsException
import app.locus.storage.Node
import app.locus.storage.Root
import app.locus.ui.C
import app.locus.ui.EmptyState
import app.locus.ui.Hairline
import app.locus.ui.ListRow
import app.locus.ui.LocalApp
import app.locus.ui.LocalNavigate
import app.locus.ui.Mono
import app.locus.ui.Routes
import app.locus.ui.ScreenScaffold
import app.locus.ui.Stat
import app.locus.ui.fmtAgo
import app.locus.ui.fmtBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

private enum class PickMode { COPY, MOVE }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FilesScreen() {
    val app = LocalApp.current
    val navigate = LocalNavigate.current
    val scope = rememberCoroutineScope()
    val snack = remember { SnackbarHostState() }

    var path by remember { mutableStateOf<AgentPath?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var roots by remember { mutableStateOf<List<Root>?>(null) }
    var entries by remember { mutableStateOf<List<Node>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var sheet by remember { mutableStateOf<Node?>(null) }
    var pending by remember { mutableStateOf<Plan?>(null) }
    var picker by remember { mutableStateOf<PickMode?>(null) }
    var renaming by remember { mutableStateOf<Node?>(null) }
    var newFolder by remember { mutableStateOf(false) }

    LaunchedEffect(path, reload) {
        loading = true; error = null
        val p = path
        runCatching {
            withContext(Dispatchers.IO) {
                val rs = app.fs.roots()
                rs to if (p == null) emptyList() else {
                    val dir = app.fs.resolve(p) ?: throw FsException("$p no longer exists.")
                    app.fs.children(dir).filter { !it.name.startsWith(".") }
                        .sortedWith(compareBy<Node>({ !it.isDir }, { it.name.lowercase() }))
                }
            }
        }.onSuccess { (rs, es) -> roots = rs; entries = es }
            .onFailure { error = it.userMessage(); entries = emptyList() }
        loading = false
    }

    fun go(p: AgentPath?) { selected = emptySet(); path = p }
    fun say(msg: String) { scope.launch { snack.showSnackbar(msg) } }
    fun propose(tool: Tool, args: JsonObject) {
        scope.launch { runCatching { planTool(app, tool, args) }.onSuccess { pending = it }.onFailure { snack.showSnackbar(it.userMessage()) } }
    }
    fun execute(plan: Plan) {
        scope.launch {
            val r = runCatching { withContext(Dispatchers.IO) { plan.run() } }
            selected = emptySet(); reload++
            snack.showSnackbar(r.fold({ shortResult(it) }, { it.userMessage() }))
        }
    }

    val selNodes = entries.filter { it.path.toString() in selected }
    fun pathsJson(key: String) = buildJsonObject { putJsonArray(key) { selNodes.forEach { add(JsonPrimitive(it.path.toString())) } } }

    BackHandler(enabled = selected.isNotEmpty() || path != null) {
        if (selected.isNotEmpty()) selected = emptySet() else go(path?.parent)
    }

    Box(Modifier.fillMaxSize()) {
        ScreenScaffold(
            title = if (selected.isNotEmpty()) "${selected.size} selected" else "Files",
            subtitle = if (selected.isEmpty()) path?.toString() else null,
            onBack = if (selected.isNotEmpty()) ({ selected = emptySet() }) else null,
            actions = {
                if (selected.isNotEmpty()) {
                    IconButton(onClick = { picker = PickMode.COPY }) { Icon(Icons.Outlined.ContentCopy, "Copy to…") }
                    IconButton(onClick = { picker = PickMode.MOVE }) { Icon(Icons.Outlined.DriveFileMove, "Move to…") }
                    if (selNodes.size == 1) IconButton(onClick = { renaming = selNodes[0] }) { Icon(Icons.Outlined.DriveFileRenameOutline, "Rename") }
                    IconButton(onClick = { propose(Tools.deleteItems, pathsJson("paths")) }) { Icon(Icons.Outlined.Delete, "Delete") }
                } else {
                    if (path != null) IconButton(onClick = { newFolder = true }) { Icon(Icons.Outlined.CreateNewFolder, "New folder") }
                    IconButton(onClick = { reload++ }) { Icon(Icons.Outlined.Refresh, "Refresh") }
                }
            },
        ) { pad ->
            Column(Modifier.padding(pad).fillMaxSize()) {
                val rs = roots
                if (rs != null && rs.isEmpty()) {
                    EmptyState(
                        Icons.Outlined.FolderOff, "No folders yet",
                        "Choose which folders Locus may use. Nothing outside them is accessible.",
                        action = "Choose folders" to { navigate(Routes.PERMISSIONS) },
                    )
                    return@Column
                }
                Breadcrumb(path) { go(it) }
                Hairline(inset = 0)
                PullToRefreshBox(isRefreshing = loading, onRefresh = { reload++ }, modifier = Modifier.weight(1f).fillMaxWidth()) {
                    LazyColumn(Modifier.fillMaxSize()) {
                        error?.let { e -> item { ListRow(e, icon = Icons.Outlined.ErrorOutline, iconTint = C.danger) } }
                        if (path == null) {
                            items(rs.orEmpty(), key = { it.treeUri.toString() }) { r ->
                                ListRow(r.label, subtitle = if (r.writable) "Read and write" else "Read only", icon = Icons.Outlined.Folder, iconTint = C.accent,
                                    onClick = { go(AgentPath.of(r.label)) })
                                Hairline(inset = 56)
                            }
                        } else {
                            if (!loading && error == null && entries.isEmpty()) item {
                                Text("This folder is empty.", style = MaterialTheme.typography.bodyMedium, color = C.textMuted, modifier = Modifier.padding(20.dp))
                            }
                            items(entries, key = { it.path.toString() }) { n ->
                                val key = n.path.toString()
                                val isSel = key in selected
                                FileRow(
                                    n, isSel,
                                    onClick = {
                                        when {
                                            selected.isNotEmpty() -> selected = if (isSel) selected - key else selected + key
                                            n.isDir -> go(n.path)
                                            else -> sheet = n
                                        }
                                    },
                                    onLongClick = { selected = if (isSel) selected - key else selected + key },
                                )
                                Hairline(inset = 56)
                            }
                        }
                    }
                }
            }
        }
        SnackbarHost(snack, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(16.dp))
    }

    sheet?.let { n -> FileSheet(n, onDismiss = { sheet = null }, onMessage = ::say) }

    pending?.let { p -> PlanDialog(p, onConfirm = { pending = null; execute(p) }, onDismiss = { pending = null }) }

    picker?.let { mode ->
        val tool = if (mode == PickMode.COPY) Tools.copyItems else Tools.moveItems
        FolderPickerDialog(
            title = if (mode == PickMode.COPY) "Copy to…" else "Move to…",
            confirm = if (mode == PickMode.COPY) "Copy here" else "Move here",
            onPick = { dest ->
                picker = null
                propose(tool, buildJsonObject {
                    putJsonArray("sources") { selNodes.forEach { add(JsonPrimitive(it.path.toString())) } }
                    put("destination", dest.toString())
                })
            },
            onDismiss = { picker = null },
        )
    }

    renaming?.let { n ->
        NameDialog("Rename", n.name, "Rename", onConfirm = { name ->
            renaming = null
            propose(Tools.renameItem, buildJsonObject { put("path", n.path.toString()); put("new_name", name) })
        }, onDismiss = { renaming = null })
    }

    if (newFolder) {
        NameDialog("New folder", "", "Create", onConfirm = { name ->
            newFolder = false
            val dir = path
            if (dir != null) scope.launch {
                // Creating a folder never touches existing data, so the name dialog is the confirmation.
                val r = runCatching {
                    val plan = planTool(app, Tools.createFolder, buildJsonObject { put("path", dir.child(name).toString()) })
                    withContext(Dispatchers.IO) { plan.run() }
                }
                reload++
                snack.showSnackbar(r.fold({ shortResult(it) }, { it.userMessage() }))
            }
        }, onDismiss = { newFolder = false })
    }
}

@Composable
private fun Breadcrumb(path: AgentPath?, onGo: (AgentPath?) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Crumb("Folders", path == null) { onGo(null) }
        path?.segments?.forEachIndexed { i, s ->
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = C.textFaint, modifier = Modifier.size(16.dp))
            Crumb(s, i == path.segments.lastIndex) { onGo(AgentPath.of(*path.segments.take(i + 1).toTypedArray())) }
        }
    }
}

@Composable
private fun Crumb(text: String, current: Boolean, onClick: () -> Unit) {
    Text(
        text, style = MaterialTheme.typography.labelLarge, color = if (current) C.text else C.textMuted, maxLines = 1,
        modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick).heightIn(min = 48.dp).padding(horizontal = 10.dp).wrapContentHeight(),
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileRow(n: Node, selected: Boolean, onClick: () -> Unit, onLongClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .then(if (selected) Modifier.background(C.accentDim) else Modifier)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick, onLongClickLabel = "Select")
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(if (selected) Icons.Outlined.CheckCircle else iconFor(n), if (selected) "Selected" else null,
            tint = if (selected || n.isDir) C.accent else C.textMuted, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(n.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                listOfNotNull(if (n.isDir) "Folder" else fmtBytes(n.size), n.lastModified.takeIf { it > 0 }?.let { fmtAgo(it) }).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall, color = C.textMuted, maxLines = 1,
            )
        }
    }
}

private val archiveExt = setOf("zip", "rar", "7z", "tar", "gz", "xz")
private val sheetExt = setOf("xls", "xlsx", "ods", "csv")
private val docExt = setOf("doc", "docx", "odt", "md", "txt", "rtf", "json", "epub")

internal fun iconFor(n: Node): ImageVector {
    if (n.isDir) return Icons.Outlined.Folder
    val ext = n.name.substringAfterLast('.', "").lowercase()
    return when {
        n.mime.startsWith("image/") -> Icons.Outlined.Image
        n.mime.startsWith("video/") -> Icons.Outlined.Movie
        n.mime.startsWith("audio/") -> Icons.Outlined.MusicNote
        n.mime == "application/pdf" || ext == "pdf" -> Icons.Outlined.PictureAsPdf
        ext in archiveExt -> Icons.Outlined.FolderZip
        ext == "apk" || ext == "apks" || ext == "xapk" -> Icons.Outlined.Android
        ext in sheetExt -> Icons.Outlined.TableChart
        n.mime.startsWith("text/") || ext in docExt -> Icons.Outlined.Description
        else -> Icons.Outlined.InsertDriveFile
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FileSheet(node: Node, onDismiss: () -> Unit, onMessage: (String) -> Unit) {
    val app = LocalApp.current
    val ctx = LocalContext.current
    val navigate = LocalNavigate.current
    val scope = rememberCoroutineScope()
    var preview by remember(node) { mutableStateOf<String?>(null) }
    var previewError by remember(node) { mutableStateOf<String?>(null) }
    var previewing by remember(node) { mutableStateOf(false) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = C.surface) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 12.dp)) {
            Row(Modifier.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(iconFor(node), null, tint = C.textMuted, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(14.dp))
                Text(node.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Text(node.path.toString(), style = MaterialTheme.typography.bodySmall.copy(fontFamily = Mono), color = C.textMuted,
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 10.dp))
            Stat("Size", fmtBytes(node.size))
            Stat("Modified", if (node.lastModified > 0) fmtAgo(node.lastModified) else "—")
            Stat("Type", node.mime)
            Spacer(Modifier.height(8.dp))
            Hairline(inset = 0)
            ListRow("Preview text", icon = Icons.Outlined.Visibility, onClick = {
                if (!previewing) scope.launch {
                    previewing = true; previewError = null
                    runCatching {
                        withContext(Dispatchers.IO) { app.extractor.extract(node.name, node.mime, node.size, { app.fs.open(node) }, maxChars = 4000) }
                    }.onSuccess { preview = it }.onFailure { previewError = it.userMessage() }
                    previewing = false
                }
            })
            if (previewing) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 20.dp), color = C.accent, trackColor = C.surfaceHigh)
            previewError?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = C.danger, modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) }
            preview?.let { text ->
                Text(
                    text.ifBlank { "(No text in this file.)" },
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = Mono), color = C.text,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp).fillMaxWidth().heightIn(max = 320.dp)
                        .background(C.bg, RoundedCornerShape(10.dp)).verticalScroll(rememberScrollState()).padding(12.dp),
                )
            }
            Hairline(inset = 56)
            ListRow("Open with…", icon = Icons.Outlined.OpenInNew, onClick = {
                val viewUri = if (node.isFile) androidx.core.content.FileProvider.getUriForFile(ctx, ctx.packageName + ".files", java.io.File(node.docId)) else node.uri
                val view = Intent(Intent.ACTION_VIEW).setDataAndType(viewUri, node.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                runCatching { ctx.startActivity(Intent.createChooser(view, "Open with")) }.onFailure { onMessage("No app can open this file.") }
            })
            Hairline(inset = 56)
            ListRow("Ask Locus about this", icon = Icons.Outlined.ChatBubbleOutline, onClick = {
                ShareInbox.attachments.value = listOf(Attachment(node.uri, node.name, node.mime))
                onDismiss()
                navigate(Routes.chat())
            })
        }
    }
}

@Composable
internal fun NameDialog(title: String, initial: String, confirm: String, onConfirm: (String) -> Unit, onDismiss: () -> Unit) {
    var value by remember { mutableStateOf(TextFieldValue(initial, TextRange(0, initial.substringBeforeLast('.', initial).length))) }
    val err = if (value.text.isBlank()) null else AgentPath.validName(value.text).exceptionOrNull()?.message
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = C.surfaceHigh,
        title = { Text(title, style = MaterialTheme.typography.titleMedium) },
        text = {
            OutlinedTextField(value, { value = it }, singleLine = true, isError = err != null,
                supportingText = err?.let { e -> { Text(e) } }, modifier = Modifier.fillMaxWidth())
        },
        confirmButton = { TextButton(onClick = { onConfirm(value.text.trim()) }, enabled = value.text.isNotBlank() && err == null) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Browses authorized folders (folders only) and returns the chosen destination. */
@Composable
private fun FolderPickerDialog(title: String, confirm: String, onPick: (AgentPath) -> Unit, onDismiss: () -> Unit) {
    val app = LocalApp.current
    var at by remember { mutableStateOf<AgentPath?>(null) }
    var folders by remember { mutableStateOf<List<String>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(at) {
        folders = null; error = null
        val p = at
        runCatching {
            withContext(Dispatchers.IO) {
                if (p == null) app.fs.roots().map { it.label }
                else app.fs.children(app.fs.require(p)).filter { it.isDir && !it.name.startsWith(".") }.map { it.name }.sortedBy { it.lowercase() }
            }
        }.onSuccess { folders = it }.onFailure { error = it.userMessage(); folders = emptyList() }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = C.surfaceHigh,
        title = {
            Column {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(at?.toString() ?: "Authorized folders", style = MaterialTheme.typography.bodySmall.copy(fontFamily = Mono), color = C.textMuted,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        },
        text = {
            Column {
                if (at != null) ListRow("Up one level", icon = Icons.Outlined.ArrowUpward, onClick = { at = at?.parent })
                val f = folders
                when {
                    f == null -> LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 12.dp), color = C.accent, trackColor = C.surfaceHigher)
                    error != null -> Text(error!!, style = MaterialTheme.typography.bodySmall, color = C.danger, modifier = Modifier.padding(vertical = 8.dp))
                    f.isEmpty() -> Text("No subfolders here.", style = MaterialTheme.typography.bodySmall, color = C.textMuted, modifier = Modifier.padding(vertical = 8.dp))
                }
                LazyColumn(Modifier.heightIn(max = 320.dp)) {
                    items(f.orEmpty()) { name ->
                        ListRow(name, icon = Icons.Outlined.Folder, iconTint = C.accent, onClick = { at = at?.child(name) ?: AgentPath.of(name) })
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { at?.let(onPick) }, enabled = at != null) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
