package app.locus.ui.files

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.Undo
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.work.WorkInfo
import app.locus.engine.CatalogModel
import app.locus.engine.DeviceProfile
import app.locus.engine.DeviceProfiler
import app.locus.engine.DownloadWorker
import app.locus.engine.ModelCatalog
import app.locus.storage.Root
import app.locus.ui.C
import app.locus.ui.Hairline
import app.locus.ui.ListRow
import app.locus.ui.LocalApp
import app.locus.ui.Pill
import app.locus.ui.SectionHeader
import app.locus.ui.Stat
import app.locus.ui.fmtBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val STEPS = 6

@Composable
fun OnboardingScreen(onDone: () -> Unit) {
    val app = LocalApp.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var step by rememberSaveable { mutableIntStateOf(0) }

    val device by produceState<Pair<DeviceProfile, Long>?>(null) {
        value = withContext(Dispatchers.IO) { DeviceProfiler.profile(ctx) to app.models.freeBytes() }
    }
    val rec: CatalogModel? = device?.let { ModelCatalog.recommend(it.first.totalRamBytes) }

    // Downloads run in WorkManager, so progress survives leaving this screen.
    val works by remember { app.models.downloads() }.collectAsStateWithLifecycle(emptyList())
    val local by app.models.models.collectAsStateWithLifecycle()
    var started by rememberSaveable { mutableStateOf(false) }
    var downloadError by remember { mutableStateOf<String?>(null) }
    val active = works.filter { !it.state.isFinished }.let { a -> a.firstOrNull { rec != null && it.progress.getLong(DownloadWorker.SIZE, -1) == rec.bytes } ?: a.firstOrNull() }
    val failed = if (started && active == null) works.lastOrNull { it.state == WorkInfo.State.FAILED } else null
    val succeeded = works.count { it.state == WorkInfo.State.SUCCEEDED }
    // The worker refreshes its own ModelStore instance; rescan ours when a download finishes.
    LaunchedEffect(succeeded) { withContext(Dispatchers.IO) { app.models.refresh() } }
    val downloaded = rec != null && local.any { it.id == rec.file }

    var importProgress by remember { mutableStateOf<Float?>(null) }
    var importMessage by remember { mutableStateOf<String?>(null) }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            importProgress = 0f; importMessage = null
            runCatching { app.models.import(uri) { p -> importProgress = p } }
                .onSuccess { importMessage = "Imported ${it.title}." }
                .onFailure { importMessage = it.userMessage() }
            importProgress = null
        }
    }

    var roots by remember { mutableStateOf<List<Root>>(emptyList()) }
    var rootsTick by remember { mutableIntStateOf(0) }
    LaunchedEffect(rootsTick) { roots = withContext(Dispatchers.IO) { app.fs.roots() } }
    var folderError by remember { mutableStateOf<String?>(null) }
    val treeLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) scope.launch {
            folderError = runCatching { withContext(Dispatchers.IO) { app.fs.grant(uri) } }.exceptionOrNull()?.userMessage()
            rootsTick++
        }
    }

    var finishing by remember { mutableStateOf(false) }
    fun finish() {
        if (finishing) return
        finishing = true
        scope.launch {
            val profile = device?.first
            val useRec = rec != null && (downloaded || active != null || started)
            val activeModel = if (useRec) rec!!.file else local.firstOrNull()?.id
            app.settings.update { s ->
                s.copy(
                    onboarded = true,
                    activeModel = activeModel,
                    contextLength = if (profile != null && rec != null) ModelCatalog.recommendContext(profile.totalRamBytes, rec.bytes, rec.kvBytesPerToken) else s.contextLength,
                )
            }
            onDone()
        }
    }

    BackHandler(enabled = step > 0) { step-- }

    Column(Modifier.fillMaxSize().background(C.bg).systemBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            repeat(STEPS) { i ->
                Box(Modifier.weight(1f).height(2.dp).background(if (i <= step) C.accent else C.hairline, RoundedCornerShape(1.dp)))
            }
        }
        AnimatedContent(
            targetState = step,
            transitionSpec = {
                val dir = if (targetState > initialState) 1 else -1
                (fadeIn(tween(240, delayMillis = 60)) + slideInHorizontally(tween(260)) { dir * it / 12 }) togetherWith
                    (fadeOut(tween(140)) + slideOutHorizontally(tween(200)) { -dir * it / 12 })
            },
            label = "onboarding",
            modifier = Modifier.weight(1f).fillMaxWidth(),
        ) { s ->
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
                when (s) {
                    0 -> {
                        Heading("Locus", "A private assistant for the files on your phone.", large = true)
                        Point(Icons.Outlined.PhoneAndroid, "Runs on this phone", "The AI model runs entirely on your device. Your files and conversations never leave it.")
                        Point(Icons.Outlined.FolderOpen, "Only the folders you choose", "You decide which folders it can see. Nothing else is reachable.")
                        Point(Icons.Outlined.Undo, "Asks before changing things", "Moving, renaming and deleting always need your approval, and every change can be undone.")
                        Point(Icons.Outlined.Lock, "Internet only if you allow it", "The network downloads the model from huggingface.co. Web search and browsing are optional and off by default; your files are never sent without your approval. No account, no analytics.")
                    }
                    1 -> {
                        Heading("Your phone", "Locus picks a model that runs well on this device.")
                        val d = device
                        if (d == null || rec == null) Working("Checking your phone…")
                        else {
                            val (p, free) = d
                            Stat("Device", "${p.manufacturer.replaceFirstChar { it.uppercase() }} ${p.model}")
                            Stat("Memory", "%.1f GB".format(p.totalRamGb))
                            Stat("Chip", p.socName)
                            Stat("Graphics", p.gpuRenderer.ifBlank { "Unknown" })
                            SectionHeader("Recommended model")
                            Text(rec.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 20.dp))
                            Spacer(Modifier.height(4.dp))
                            Stat("Download size", fmtBytes(rec.bytes))
                            Stat("Free space", fmtBytes(free), valueColor = if (free < rec.bytes + 200L * 1024 * 1024) C.danger else C.text)
                            Body(
                                "Your phone has %.1f GB of memory. Android keeps much of it for itself and your other apps, so Locus plans to use less than half. ".format(p.totalRamGb) +
                                    "This model fits in that space and stays responsive. ${rec.note}",
                            )
                        }
                    }
                    2 -> {
                        Heading("Download the model", "One download, then Locus works fully offline.")
                        when {
                            rec == null -> Working("Checking your phone…")
                            downloaded -> ListRow(rec.title, subtitle = "Downloaded and ready.", icon = Icons.Outlined.CheckCircle, iconTint = C.ok)
                            active != null -> {
                                val pr = active.progress
                                val pct = pr.getFloat(DownloadWorker.PROGRESS, 0f)
                                val phase = pr.getString(DownloadWorker.PHASE)
                                Text(rec.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 20.dp))
                                Spacer(Modifier.height(12.dp))
                                LinearProgressIndicator(progress = { pct }, modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp), color = C.accent, trackColor = C.surfaceHigh)
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    when {
                                        active.state == WorkInfo.State.ENQUEUED -> "Waiting for a network connection…"
                                        phase == "verifying" -> "Checking the file…"
                                        else -> "${fmtBytes(pr.getLong(DownloadWorker.DONE, 0))} of ${fmtBytes(rec.bytes)} · ${(pct * 100).toInt()}%"
                                    },
                                    style = MaterialTheme.typography.bodySmall, color = C.textMuted, modifier = Modifier.padding(horizontal = 20.dp),
                                )
                                TextButton(onClick = { app.models.cancelDownload(rec.file); started = false }, modifier = Modifier.padding(start = 8.dp)) { Text("Cancel download") }
                                Body("The download continues in the background. You can go on with setup.")
                            }
                            else -> {
                                Body("Wi-Fi recommended: this is a ${fmtBytes(rec.bytes)} download. It continues in the background, so you can go on with setup.")
                                Button(
                                    onClick = {
                                        downloadError = runCatching { app.models.download(rec.repo, rec.file, rec.bytes, null) }.exceptionOrNull()?.userMessage()
                                        started = downloadError == null
                                    },
                                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                                ) {
                                    Icon(Icons.Outlined.CloudDownload, null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text("Download ${fmtBytes(rec.bytes)}")
                                }
                            }
                        }
                        (downloadError ?: failed?.outputData?.getString(DownloadWorker.ERROR)?.let { "Download failed: $it" })?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall, color = C.danger, modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp))
                        }
                        SectionHeader("Other options")
                        ListRow("I already have a .gguf file", subtitle = "Copy a model file from your phone into Locus.", onClick = {
                            if (importProgress == null) importLauncher.launch(arrayOf("*/*"))
                        })
                        importProgress?.let {
                            LinearProgressIndicator(progress = { it }, modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp), color = C.accent, trackColor = C.surfaceHigh)
                        }
                        importMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = C.textMuted, modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) }
                        Hairline()
                        ListRow("Skip for now", subtitle = "You can download a model later in Models.", onClick = { step++ })
                    }
                    3 -> {
                        Heading("Choose folders", "Pick the folders Locus may read and organize. You can change this any time in Permissions.")
                        if (roots.isEmpty()) Body("No folders yet. This step is optional.")
                        roots.forEach { r ->
                            ListRow(r.label, subtitle = if (r.writable) "Read and write" else "Read only", icon = Icons.Outlined.Folder, iconTint = C.accent)
                            Hairline(inset = 56)
                        }
                        folderError?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = C.danger, modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) }
                        OutlinedButton(onClick = { treeLauncher.launch(null) }, modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp)) { Text("Add a folder") }
                        Body("Access stays in place after restarts and updates. Locus cannot see anything outside these folders.")
                    }
                    4 -> {
                        Heading("Keep tasks running", "Long tasks and downloads need to keep going when you switch apps.")
                        NotificationAndBatteryRows()
                    }
                    else -> {
                        Heading("You're set", "Here is where things stand.")
                        ListRow(
                            "Model",
                            subtitle = when {
                                downloaded -> "${rec?.title} is ready."
                                active != null || started -> "${rec?.title} is downloading in the background."
                                local.isNotEmpty() -> "${local.first().title} is ready."
                                else -> "No model yet. Add one in Models before chatting."
                            },
                            trailing = { if (downloaded || local.isNotEmpty()) Pill("Ready", C.ok) else if (active != null || started) Pill("Downloading", C.accent) else Pill("Missing", C.warn) },
                        )
                        Hairline()
                        ListRow(
                            "Folders",
                            subtitle = if (roots.isEmpty()) "None yet. Add them in Permissions." else roots.joinToString { it.label },
                            trailing = { Pill("${roots.size}", if (roots.isEmpty()) C.textMuted else C.ok) },
                        )
                    }
                }
            }
        }
        Hairline(inset = 0)
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (step > 0) TextButton(onClick = { step-- }) { Text("Back") }
            Spacer(Modifier.weight(1f))
            Button(onClick = { if (step < STEPS - 1) step++ else finish() }, enabled = !finishing) {
                Text(
                    when (step) {
                        0 -> "Get started"
                        STEPS - 1 -> "Start using Locus"
                        else -> "Next"
                    },
                )
            }
        }
    }
}

@Composable
private fun Heading(title: String, subtitle: String, large: Boolean = false) {
    Column(Modifier.padding(start = 20.dp, end = 20.dp, top = if (large) 40.dp else 16.dp, bottom = 16.dp)) {
        Text(title, style = if (large) MaterialTheme.typography.displaySmall else MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(6.dp))
        Text(subtitle, style = MaterialTheme.typography.bodyLarge, color = C.textMuted)
    }
}

@Composable
private fun Body(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = C.textMuted, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
}

@Composable
private fun Working(text: String) {
    Column(Modifier.padding(horizontal = 20.dp, vertical = 12.dp)) {
        LinearProgressIndicator(Modifier.fillMaxWidth(), color = C.accent, trackColor = C.surfaceHigh)
        Spacer(Modifier.height(8.dp))
        Text(text, style = MaterialTheme.typography.bodySmall, color = C.textMuted)
    }
}

@Composable
private fun Point(icon: ImageVector, title: String, body: String) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
        Icon(icon, null, tint = C.accent, modifier = Modifier.size(20.dp).padding(top = 2.dp))
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(2.dp))
            Text(body, style = MaterialTheme.typography.bodyMedium, color = C.textMuted)
        }
    }
}
