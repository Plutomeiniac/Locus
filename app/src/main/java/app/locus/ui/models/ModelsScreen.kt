package app.locus.ui.models

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material.icons.outlined.Search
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
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.work.WorkInfo
import androidx.work.WorkManager
import app.locus.engine.AdapterPref
import app.locus.engine.AppSettings
import app.locus.engine.CatalogModel
import app.locus.engine.DeviceProfile
import app.locus.engine.DeviceProfiler
import app.locus.engine.DownloadWorker
import app.locus.engine.EngineState
import app.locus.engine.Fit
import app.locus.engine.HfApi
import app.locus.engine.HfFile
import app.locus.engine.HfRepo
import app.locus.engine.LocalModel
import app.locus.engine.ModelCatalog
import app.locus.engine.ModelStore
import app.locus.ui.C
import app.locus.ui.Hairline
import app.locus.ui.ListRow
import app.locus.ui.LocalApp
import app.locus.ui.Mono
import app.locus.ui.Pill
import app.locus.ui.ScreenScaffold
import app.locus.ui.SectionHeader
import app.locus.ui.Stat
import app.locus.ui.fmtBytes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * File names of downloads started from the Hugging Face browser in this process. WorkInfo does not carry its
 * input data, so names are resolved through unique-work lookups (catalog files, *.part files, and these).
 */
private val enqueuedNames = mutableStateListOf<String>()

@Composable
fun ModelsScreen() {
    val app = LocalApp.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val snack = remember { SnackbarHostState() }
    LaunchedEffect(Unit) { TpsHistory.start(app.engine); withContext(Dispatchers.IO) { app.models.refresh(); app.models.refreshAdapters() } }

    val state by app.engine.state.collectAsStateWithLifecycle()
    val settings by app.settings.flow.collectAsStateWithLifecycle(AppSettings())
    val models by app.models.models.collectAsStateWithLifecycle()
    val adapters by app.models.adapters.collectAsStateWithLifecycle()
    val run by app.runner.state.collectAsStateWithLifecycle()
    val downloads by remember { app.models.downloads() }.collectAsStateWithLifecycle(emptyList())
    val profile by produceState<DeviceProfile?>(null) { value = withContext(Dispatchers.Default) { DeviceProfiler.profile(ctx) } }
    @android.annotation.SuppressLint("ProduceStateDoesNotAssignValue") // value is assigned; lint misreads the keyed overload
    val free by produceState(-1L, models, downloads) { value = withContext(Dispatchers.IO) { app.models.freeBytes() } }

    // id -> file name for download rows.
    @android.annotation.SuppressLint("ProduceStateDoesNotAssignValue") // value is assigned; lint misreads the keyed overload
    val names by produceState(emptyMap<UUID, String>(), downloads.map { it.id }, enqueuedNames.size) {
        value = withContext(Dispatchers.IO) {
            val wm = WorkManager.getInstance(ctx)
            val parts = app.models.dir.listFiles { f -> f.name.endsWith(".gguf.part") }.orEmpty().map { it.name.removeSuffix(".part") }
            (ModelCatalog.models.map { it.file } + parts + enqueuedNames.toList()).distinct().flatMap { n ->
                runCatching { wm.getWorkInfosForUniqueWorkFlow(ModelStore.workName(n)).first() }.getOrDefault(emptyList()).map { it.id to n }
            }.toMap()
        }
    }
    val activeDownloads = downloads.filter { !it.state.isFinished }
    val downloadingNames = activeDownloads.mapNotNull { names[it.id] }.toSet()

    // Refresh the local list once per finished download.
    val handled = remember { mutableSetOf<UUID>() }
    LaunchedEffect(downloads) {
        val done = downloads.filter { it.state == WorkInfo.State.SUCCEEDED && it.id !in handled }
        if (done.isNotEmpty()) { handled += done.map { it.id }; withContext(Dispatchers.IO) { app.models.refresh() } }
    }

    val loaded = (state as? EngineState.Ready)?.model
    val busy = state is EngineState.Loading || run.running

    var confirmCtx by remember { mutableStateOf<Pair<LocalModel, Int>?>(null) }
    var confirmDelete by remember { mutableStateOf<LocalModel?>(null) }
    var showHf by remember { mutableStateOf(false) }
    var importProgress by remember { mutableStateOf<Float?>(null) }
    var importJob by remember { mutableStateOf<Job?>(null) }
    var confirmDeleteAdapter by remember { mutableStateOf<File?>(null) }

    // Saves the change, then applies it to the loaded model; a rejected adapter rolls the setting back.
    fun changeAdapters(change: (Map<String, AdapterPref>) -> Map<String, AdapterPref>) = scope.launchCatching(snack) {
        val before = app.settings.get().adapters
        app.settings.update { it.copy(adapters = change(it.adapters)) }
        if (app.engine.loaded != null) try { app.engine.setAdapters(app.settings.get()) } catch (e: Exception) {
            app.settings.update { it.copy(adapters = before) }; throw e
        }
    }

    val adapterImporter = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) scope.launchCatching(snack) {
            val f = app.models.importAdapter(uri) { app.engine.checkAdapter(it) }
            snack.showSnackbar("Imported ${f.name}. Turn it on in Adapters.")
        }
    }

    fun load(m: LocalModel) = scope.launchCatching(snack) {
        app.settings.update { it.copy(activeModel = m.id) }
        val s = app.settings.get()
        app.engine.load(m.file, s, wantGpu(ctx, s))
    }

    fun requestLoad(m: LocalModel) {
        val p = profile ?: return
        val kv = kvFor(m.id)
        val fit = ModelCatalog.fit(p.totalRamBytes, ModelCatalog.estimateBytes(m.sizeBytes, kv, settings.contextLength))
        val suggested = ModelCatalog.recommendContext(p.totalRamBytes, m.sizeBytes, kv)
        if (fit >= Fit.TIGHT && suggested < settings.contextLength) confirmCtx = m to suggested else load(m)
    }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) importJob = scope.launch {
            importProgress = 0f
            try {
                val m = app.models.import(uri) { p -> importProgress = p }
                snack.showSnackbar("Imported ${m.title}")
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                snack.showSnackbar(e.message ?: "Import failed")
            } finally { importProgress = null }
        }
    }

    ScreenScaffold(title = "Models", subtitle = if (free >= 0) "${fmtBytes(free)} free storage" else null) { pad ->
        Box(Modifier.fillMaxSize().padding(pad)) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
                item { SectionHeader("Loaded") }
                item {
                    when (val st = state) {
                        is EngineState.Ready -> Column {
                            val m = st.model
                            ListRow(m.name, subtitle = m.file.name, trailing = {
                                TextButton(onClick = { scope.launchCatching(snack) { app.engine.unload() } }, enabled = !run.running) { Text("Unload") }
                            })
                            Stat("Architecture", m.arch)
                            Stat("Context", "${m.ctx} tokens")
                            Stat("Threads", "${m.threads}")
                            Stat("GPU layers", if (m.gpuLayers == 0) "CPU only" else "${m.gpuLayers}")
                            Stat("Load time", "%.1f s".format(m.loadMs / 1000.0))
                            if (m.adapters.isNotEmpty()) Stat("Adapters", m.adapters.joinToString())
                        }
                        is EngineState.Loading -> Column(Modifier.padding(horizontal = 20.dp, vertical = 12.dp)) {
                            Text("Loading ${st.name}…", style = MaterialTheme.typography.bodyLarge)
                            Spacer(Modifier.height(10.dp))
                            LinearProgressIndicator(Modifier.fillMaxWidth(), color = C.accent, trackColor = C.surfaceHigh)
                        }
                        is EngineState.Failed -> ListRow("Load failed", subtitle = st.message)
                        EngineState.Empty -> ListRow("No model loaded", subtitle = "Tap a model below to load it.")
                    }
                }

                item { SectionHeader("On this phone") }
                if (models.isEmpty()) item { ListRow("No models yet", subtitle = "Download one below or import a .gguf file.") }
                items(models, key = { "local:" + it.id }) { m -> Column {
                    val active = loaded?.file == m.file
                    ListRow(
                        m.title,
                        subtitle = "${fmtBytes(m.sizeBytes)} · ${m.file.name}",
                        onClick = if (busy || active) null else ({ requestLoad(m) }),
                        trailing = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (active) Pill("Active", C.ok)
                                IconButton(onClick = { confirmDelete = m }, enabled = !busy) { Icon(Icons.Outlined.Delete, "Delete ${m.title}", tint = C.textMuted) }
                            }
                        },
                    )
                    Hairline() }
                }
                item {
                    val p = importProgress
                    if (p == null) {
                        ListRow("Import .gguf from storage", icon = Icons.Outlined.FileOpen, onClick = { importer.launch(arrayOf("*/*")) })
                    } else {
                        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("Importing… ${(p * 100).toInt()}%", style = MaterialTheme.typography.bodyLarge)
                                Spacer(Modifier.height(8.dp))
                                LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth(), color = C.accent, trackColor = C.surfaceHigh)
                            }
                            IconButton(onClick = { importJob?.cancel() }) { Icon(Icons.Outlined.Close, "Cancel import", tint = C.textMuted) }
                        }
                    }
                }
                item { ListRow("Browse Hugging Face", subtitle = "Search any GGUF model", icon = Icons.Outlined.Search, onClick = { showHf = true }) }

                item { SectionHeader("Adapters") }
                items(adapters, key = { "lora:" + it.name }) { f -> Column {
                    val pref = settings.adapters[f.name] ?: AdapterPref()
                    ListRow(f.nameWithoutExtension, subtitle = "LoRA · ${fmtBytes(f.length())}", trailing = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Switch(pref.enabled, { on -> changeAdapters { it + (f.name to pref.copy(enabled = on)) } }, enabled = loaded != null && !busy)
                            IconButton(onClick = { confirmDeleteAdapter = f }, enabled = !busy) { Icon(Icons.Outlined.Delete, "Delete ${f.name}", tint = C.textMuted) }
                        }
                    })
                    if (pref.enabled) SliderRow("Scale", pref.scale, 0f..2f, { "%.2f".format(it) }, enabled = loaded != null && !busy) { v ->
                        changeAdapters { it + (f.name to pref.copy(scale = AdapterPref.clamp(v))) }
                    }
                    Hairline() }
                }
                item {
                    ListRow("Import LoRA adapter (.gguf)", icon = Icons.Outlined.FileOpen,
                        subtitle = if (loaded == null) "Load the base model first; adapters must match it." else "Must be converted for ${loaded.name}. Changing adapters re-reads the prompt once.",
                        onClick = if (loaded == null || busy) null else ({ adapterImporter.launch(arrayOf("*/*")) }))
                }

                val visible = downloads.filter { it.state != WorkInfo.State.SUCCEEDED && it.state != WorkInfo.State.CANCELLED }
                if (visible.isNotEmpty()) {
                    item { SectionHeader("Downloads") }
                    items(visible, key = { "dl:" + it.id }) { wi -> Column {
                        DownloadRow(wi, names[wi.id],
                            onCancel = { n -> app.models.cancelDownload(n) },
                            onDismiss = { WorkManager.getInstance(ctx).pruneWork() })
                        Hairline() }
                    }
                }

                item { SectionHeader("Recommended for this phone") }
                val p = profile
                val rec = p?.let { ModelCatalog.recommend(it.totalRamBytes, settings.contextLength) }
                items(ModelCatalog.models, key = { "cat:" + it.id }) { c -> Column {
                    val need = ModelCatalog.estimateBytes(c.bytes, c.kvBytesPerToken, settings.contextLength)
                    val fit = p?.let { ModelCatalog.fit(it.totalRamBytes, need) }
                    val reason = when {
                        models.any { it.id == c.file } -> "Already on this phone"
                        c.file in downloadingNames -> "Downloading"
                        fit == Fit.TOO_LARGE -> "Needs about ${fmtBytes(need)} of RAM at ${settings.contextLength} tokens, more than this phone can spare"
                        free in 0 until c.bytes + STORAGE_MARGIN -> "Needs ${fmtBytes(c.bytes + STORAGE_MARGIN)} free storage; ${fmtBytes(free)} available"
                        else -> null
                    }
                    CatalogRow(c, need, fit, recommended = rec?.id == c.id, reason = reason) {
                        try { app.models.download(c.repo, c.file, c.bytes, null) } catch (e: IllegalArgumentException) {
                            scope.launch { snack.showSnackbar(e.message ?: "Invalid model") }
                        }
                    }
                    Hairline() }
                }
                item {
                    Text("Downloads come only from huggingface.co. Nothing is uploaded.", style = MaterialTheme.typography.bodySmall,
                        color = C.textFaint, modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp))
                }
            }
            SnackbarHost(snack, Modifier.align(Alignment.BottomCenter))
        }
    }

    confirmCtx?.let { (m, n) ->
        AlertDialog(
            onDismissRequest = { confirmCtx = null },
            containerColor = C.surfaceHigh,
            title = { Text("Lower the context length?") },
            text = {
                Text("${m.title} with a ${settings.contextLength}-token context leaves little memory for the rest of the phone. " +
                    "A $n-token context fits comfortably.", color = C.textMuted)
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmCtx = null
                    scope.launchCatching(snack) { app.settings.update { it.copy(contextLength = n) }; load(m).join() }
                }) { Text("Use $n tokens") }
            },
            dismissButton = { TextButton(onClick = { confirmCtx = null; load(m) }) { Text("Keep ${settings.contextLength}") } },
        )
    }

    confirmDelete?.let { m ->
        ConfirmDialog("Delete ${m.title}?", "This removes ${fmtBytes(m.sizeBytes)} from this phone. You can download it again later.", "Delete",
            onConfirm = {
                scope.launchCatching(snack) {
                    if (app.engine.loaded?.file == m.file) app.engine.unload()
                    withContext(Dispatchers.IO) { app.models.delete(m) }
                    if (app.settings.get().activeModel == m.id) app.settings.update { it.copy(activeModel = null) }
                }
            },
            onDismiss = { confirmDelete = null })
    }

    confirmDeleteAdapter?.let { f ->
        ConfirmDialog("Delete ${f.nameWithoutExtension}?", "This removes the adapter file from this phone.", "Delete",
            onConfirm = {
                confirmDeleteAdapter = null
                scope.launchCatching(snack) {
                    app.settings.update { it.copy(adapters = it.adapters - f.name) }
                    if (app.engine.loaded != null) app.engine.setAdapters(app.settings.get())
                    withContext(Dispatchers.IO) { app.models.deleteAdapter(f) }
                }
            },
            onDismiss = { confirmDeleteAdapter = null })
    }

    if (showHf) HfSheet(
        profile = profile, ctxLen = settings.contextLength, free = free,
        onPhone = models.map { it.id }.toSet(), downloading = downloadingNames,
        onDismiss = { showHf = false },
    )
}

@Composable
private fun DownloadRow(wi: WorkInfo, name: String?, onCancel: (String) -> Unit, onDismiss: () -> Unit) {
    val pr = wi.progress
    val size = pr.getLong(DownloadWorker.SIZE, -1)
    val done = pr.getLong(DownloadWorker.DONE, 0)
    val frac = pr.getFloat(DownloadWorker.PROGRESS, 0f)
    val verifying = pr.getString(DownloadWorker.PHASE) == "verifying"
    val status = when (wi.state) {
        WorkInfo.State.ENQUEUED -> "Waiting for network"
        WorkInfo.State.BLOCKED -> "Queued"
        WorkInfo.State.RUNNING -> when {
            verifying -> "Verifying checksum"
            size > 0 -> "${fmtBytes(done)} of ${fmtBytes(size)}"
            else -> "Starting…"
        }
        WorkInfo.State.FAILED -> wi.outputData.getString(DownloadWorker.ERROR) ?: "Download failed"
        else -> wi.state.name.lowercase()
    }
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(name ?: "Model download", style = MaterialTheme.typography.bodyMedium.copy(fontFamily = Mono), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(status, style = MaterialTheme.typography.bodySmall, color = if (wi.state == WorkInfo.State.FAILED) C.danger else C.textMuted)
            if (wi.state == WorkInfo.State.RUNNING) {
                Spacer(Modifier.height(8.dp))
                if (verifying || size <= 0) LinearProgressIndicator(Modifier.fillMaxWidth(), color = C.accent, trackColor = C.surfaceHigh)
                else LinearProgressIndicator(progress = { frac }, modifier = Modifier.fillMaxWidth(), color = C.accent, trackColor = C.surfaceHigh)
            }
        }
        Spacer(Modifier.width(4.dp))
        when {
            wi.state == WorkInfo.State.FAILED -> TextButton(onClick = onDismiss) { Text("Dismiss") }
            name != null -> IconButton(onClick = { onCancel(name) }) { Icon(Icons.Outlined.Close, "Cancel download of $name", tint = C.textMuted) }
        }
    }
}

@Composable
private fun CatalogRow(c: CatalogModel, need: Long, fit: Fit?, recommended: Boolean, reason: String?, onDownload: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(c.title, style = MaterialTheme.typography.bodyLarge)
            Row(Modifier.padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (recommended) Pill("Recommended", C.accent)
                if (fit != null) FitPill(fit)
            }
            Text("${fmtBytes(c.bytes)} download · about ${fmtBytes(need)} RAM", style = MaterialTheme.typography.bodySmall, color = C.textMuted)
            Text(c.note, style = MaterialTheme.typography.bodySmall, color = C.textMuted)
            if (reason != null) Text(reason, style = MaterialTheme.typography.bodySmall, color = C.textFaint)
        }
        TextButton(onClick = onDownload, enabled = reason == null) { Text("Download") }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HfSheet(profile: DeviceProfile?, ctxLen: Int, free: Long, onPhone: Set<String>, downloading: Set<String>, onDismiss: () -> Unit) {
    val app = LocalApp.current
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("Qwen3 GGUF") }
    var repos by remember { mutableStateOf<List<HfRepo>>(emptyList()) }
    var repo by remember { mutableStateOf<String?>(null) }
    var files by remember { mutableStateOf<List<HfFile>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var lastAction by remember { mutableStateOf<() -> Unit>({}) }
    var job by remember { mutableStateOf<Job?>(null) }

    fun fetch(action: suspend () -> Unit) {
        job?.cancel()
        job = scope.launch {
            loading = true; error = null
            try { action() } catch (e: CancellationException) { throw e } catch (e: Exception) {
                error = "Could not reach Hugging Face. ${e.message ?: ""}".trim()
            } finally { loading = false }
        }
    }
    fun search() { repo = null; lastAction = { search() }; fetch { repos = withContext(Dispatchers.IO) { HfApi.search(query) } } }
    fun open(id: String) { repo = id; files = emptyList(); lastAction = { open(id) }; fetch { files = withContext(Dispatchers.IO) { HfApi.ggufFiles(id) } } }
    LaunchedEffect(Unit) { search() }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = C.surface) {
        Column(Modifier.fillMaxWidth().fillMaxHeight()) {
            Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = query, onValueChange = { query = it }, singleLine = true, modifier = Modifier.weight(1f),
                    placeholder = { Text("Search GGUF models") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { search() }),
                )
                IconButton(onClick = { search() }, enabled = query.isNotBlank()) { Icon(Icons.Outlined.Search, "Search") }
            }
            Text("Downloads come only from huggingface.co. Nothing is uploaded; searches are anonymous.",
                style = MaterialTheme.typography.bodySmall, color = C.textFaint, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth(), color = C.accent, trackColor = C.surfaceHigh)
            error?.let { msg ->
                ListRow("Network error", subtitle = msg, trailing = { TextButton(onClick = { lastAction() }) { Text("Retry") } })
            }
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 24.dp)) {
                val r = repo
                if (r == null) {
                    if (!loading && error == null && repos.isEmpty()) item { ListRow("No results", subtitle = "Try another search.") }
                    items(repos, key = { it.id }) { h -> Column {
                        ListRow(h.id, subtitle = "%,d downloads".format(h.downloads), mono = true, onClick = { open(h.id) })
                        Hairline() }
                    }
                } else {
                    item { ListRow(r, icon = Icons.AutoMirrored.Outlined.ArrowBack, mono = true, onClick = { search() }) }
                    if (!loading && error == null && files.isEmpty()) item { ListRow("No GGUF files in this repository") }
                    items(files, key = { it.path }) { f -> Column {
                        val name = f.path.substringAfterLast('/')
                        val need = if (f.size > 0) ModelCatalog.estimateBytes(f.size, kvFor(name), ctxLen) else -1
                        val fit = if (need > 0 && profile != null) ModelCatalog.fit(profile.totalRamBytes, need) else null
                        val reason = when {
                            name in onPhone -> "Already on this phone"
                            name in downloading || name in enqueuedNames -> "Downloading"
                            fit == Fit.TOO_LARGE -> "Too large for this phone's RAM"
                            f.size > 0 && free in 0 until f.size + STORAGE_MARGIN -> "Not enough free storage"
                            else -> null
                        }
                        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(f.path, style = MaterialTheme.typography.bodyMedium.copy(fontFamily = Mono), maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(if (f.size > 0) fmtBytes(f.size) else "size unknown", style = MaterialTheme.typography.bodySmall, color = C.textMuted)
                                    if (fit != null) FitPill(fit)
                                }
                                if (reason != null) Text(reason, style = MaterialTheme.typography.bodySmall, color = C.textFaint)
                            }
                            IconButton(
                                onClick = {
                                    try { app.models.download(f.repo, f.path, f.size, f.sha256); enqueuedNames += name }
                                    catch (e: IllegalArgumentException) { error = e.message ?: "Invalid file name" }
                                },
                                enabled = reason == null,
                            ) { Icon(Icons.Outlined.CloudDownload, "Download $name", tint = if (reason == null) C.accent else C.textFaint) }
                        }
                        Hairline() }
                    }
                }
            }
        }
    }
}
