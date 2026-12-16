package app.locus.ui.models

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import app.locus.phone.PhoneControlService
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.locus.BuildConfig
import app.locus.engine.AppSettings
import app.locus.engine.DeviceProfile
import app.locus.engine.DeviceProfiler
import app.locus.engine.EngineState
import app.locus.engine.GpuProbe
import app.locus.engine.GpuProbeResult
import app.locus.engine.GpuStatus
import app.locus.engine.LoadedModel
import app.locus.engine.ModelCatalog
import app.locus.engine.OemGuide
import app.locus.ui.C
import app.locus.ui.Hairline
import app.locus.ui.ListRow
import app.locus.ui.LocalApp
import app.locus.ui.Pill
import app.locus.ui.ScreenScaffold
import app.locus.ui.SectionHeader
import app.locus.ui.Stat
import app.locus.ui.fmtBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/** The loaded model whose load-time settings were changed afterwards. A new load creates a new instance, which clears it. */
private var dirtyFor by mutableStateOf<LoadedModel?>(null)

private val CONTEXTS = listOf(2048, 4096, 8192, 12288, 16384, 32768)
private val BATCHES = listOf(64, 128, 256, 512)
private val MAX_TOKENS = listOf(256, 512, 1024, 2048, 4096, 8192)

private enum class Dialog { CTX, THREADS, BATCH, MAX_TOKENS, CLEAR_CHATS, CLEAR_MEMORY, RESET }

@Composable
fun SettingsScreen() {
    val app = LocalApp.current
    val ctx = LocalContext.current
    var phoneOn by remember { mutableStateOf(PhoneControlService.instance != null) }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) { phoneOn = PhoneControlService.instance != null }
    val scope = rememberCoroutineScope()
    val snack = remember { SnackbarHostState() }
    LaunchedEffect(Unit) { TpsHistory.start(app.engine) }

    val sOrNull by app.settings.flow.collectAsStateWithLifecycle(initialValue = null as AppSettings?)
    val state by app.engine.state.collectAsStateWithLifecycle()
    val models by app.models.models.collectAsStateWithLifecycle()
    val run by app.runner.state.collectAsStateWithLifecycle()
    val profile by produceState<DeviceProfile?>(null) { value = withContext(Dispatchers.Default) { DeviceProfiler.profile(ctx) } }
    var gpu by remember { mutableStateOf<GpuProbeResult?>(null) }
    var testingGpu by remember { mutableStateOf(false) }
    var unrestricted by remember { mutableStateOf<Boolean?>(null) }
    var dialog by remember { mutableStateOf<Dialog?>(null) }
    var reloading by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { gpu = withContext(Dispatchers.IO) { GpuProbe.cached(ctx) } }
    LifecycleResumeEffect(Unit) {
        unrestricted = OemGuide.isUnrestricted(ctx)
        onPauseOrDispose { }
    }

    val s = sOrNull ?: return
    val loaded = (state as? EngineState.Ready)?.model
    val gpuOk = gpu?.status == GpuStatus.AVAILABLE
    // Size of the model the estimate is for: the loaded one, else the active choice.
    val target = loaded?.let { it.file.name to it.file.length() }
        ?: models.firstOrNull { it.id == s.activeModel }?.let { it.id to it.sizeBytes }

    fun save(reload: Boolean = false, f: (AppSettings) -> AppSettings) {
        if (reload && loaded != null) dirtyFor = loaded
        scope.launchCatching(snack) { app.settings.update(f) }
    }

    val needsReload = loaded != null && (dirtyFor === loaded || minOf(s.contextLength, loaded.ctxTrain) != loaded.ctx)

    ScreenScaffold(title = "Settings") { pad ->
        Box(Modifier.fillMaxSize().padding(pad)) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
                if (needsReload && loaded != null) item {
                    Column {
                        ListRow("Reload model to apply", subtitle = "Context, threads, batch and acceleration take effect on the next load.",
                            icon = Icons.Outlined.Refresh, iconTint = C.accent,
                            onClick = if (reloading || run.running) null else ({
                                scope.launchCatching(snack) {
                                    reloading = true
                                    try {
                                        val cur = app.settings.get()
                                        app.engine.load(loaded.file, cur, wantGpu(ctx, cur))
                                    } finally { reloading = false }
                                }
                                Unit
                            }))
                        if (reloading) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 20.dp), color = C.accent, trackColor = C.surfaceHigh)
                        Hairline()
                    }
                }

                item { SectionHeader("Inference") }
                item {
                    Column {
                        val est = target?.let { (name, size) -> ModelCatalog.estimateBytes(size, kvFor(name), s.contextLength) }
                        ListRow("Context length", subtitle = "${s.contextLength} tokens" + (est?.let { " · about ${fmtBytes(it)} RAM with the active model" } ?: ""),
                            onClick = { dialog = Dialog.CTX },
                            trailing = { val p = profile; if (est != null && p != null) FitPill(ModelCatalog.fit(p.totalRamBytes, est)) })
                        ListRow("Threads", subtitle = if (s.threads == 0) "Auto (${profile?.recommendedThreads ?: "…"}, performance cores)" else "${s.threads}",
                            onClick = { dialog = Dialog.THREADS })
                        ListRow("Batch size", subtitle = "${s.batch} tokens", onClick = { dialog = Dialog.BATCH })
                        ListRow("Max tokens per step", subtitle = "${s.maxTokens}", onClick = { dialog = Dialog.MAX_TOKENS })
                        SliderRow("Temperature", s.temperature, 0f..2f, { "%.2f".format(it) }) { v -> save { it.copy(temperature = v) } }
                        SliderRow("Top-k", s.topK.toFloat(), 0f..100f, { "${it.toInt()}" }, steps = 99) { v -> save { it.copy(topK = v.toInt()) } }
                        SliderRow("Top-p", s.topP, 0.05f..1f, { "%.2f".format(it) }) { v -> save { it.copy(topP = v) } }
                        SliderRow("Min-p", s.minP, 0f..0.5f, { "%.2f".format(it) }) { v -> save { it.copy(minP = v) } }
                        SliderRow("Repeat penalty", s.repeatPenalty, 1f..1.5f, { "%.2f".format(it) }) { v -> save { it.copy(repeatPenalty = v) } }
                        SwitchRow("Reasoning", s.thinking, subtitle = "Only for models that support it; slower.") { v -> save { it.copy(thinking = v) } }
                        ListRow("Reset to defaults", onClick = { dialog = Dialog.RESET })
                    }
                }

                item { SectionHeader("Acceleration") }
                item {
                    Column {
                        SwitchRow("GPU (OpenCL)", s.gpu && gpuOk, subtitle = if (gpuOk) "Offloads layers to the GPU. Speed varies by phone; compare in Performance."
                            else gpuExplain(gpu?.status), enabled = gpuOk) { v -> save(reload = true) { it.copy(gpu = v) } }
                        if (!gpuOk) ListRow("Test GPU", subtitle = gpu?.detail?.takeIf { it.isNotBlank() } ?: "Runs in an isolated process",
                            onClick = if (testingGpu || run.running) null else ({
                                scope.launchCatching(snack) {
                                    testingGpu = true
                                    try { gpu = GpuProbe.run(ctx, force = true) } finally { testingGpu = false }
                                }
                                Unit
                            }),
                            trailing = { gpuLabel(gpu?.status).let { (l, c) -> Pill(if (testingGpu) "Testing…" else l, c) } })
                        SliderRow("GPU layers", s.gpuLayers.coerceAtMost(99).toFloat(), 0f..99f, { if (it.toInt() >= 99) "all" else "${it.toInt()}" },
                            steps = 98, enabled = gpuOk && s.gpu) { v -> save(reload = true) { it.copy(gpuLayers = v.toInt()) } }
                        SwitchRow("Flash attention", s.flashAttn, subtitle = "Lower memory use for long contexts.") { v -> save(reload = true) { it.copy(flashAttn = v) } }
                    }
                }

                item { SectionHeader("Agent & safety") }
                item {
                    Column {
                        // The last slider position (41) means unlimited, stored as 0.
                        SliderRow("Max steps per task", (if (s.maxSteps == 0) 41 else s.maxSteps).toFloat(), 1f..41f,
                            { if (it.toInt() >= 41) "Unlimited" else "${it.toInt()}" }, steps = 39) { v -> save { it.copy(maxSteps = if (v.toInt() >= 41) 0 else v.toInt()) } }
                        if (s.maxSteps == 0) Text("Unlimited: long tasks run until done, you press Stop, or the agent starts repeating itself. Each step costs time and battery.",
                            style = MaterialTheme.typography.bodySmall, color = C.textMuted, modifier = Modifier.padding(horizontal = 20.dp))
                        SwitchRow("Ask before writing after reading documents", s.approveWritesAfterReading,
                            subtitle = "Text inside documents could try to steer the agent; you confirm every change it makes afterwards.") { v ->
                            save { it.copy(approveWritesAfterReading = v) }
                        }
                        SwitchRow("Internet tools", s.internetTools,
                            subtitle = "Lets the agent search the web and use the in-app browser. Search queries and web addresses are sent to the search engine and websites. " +
                                "Your files and chats are never sent unless you approve.") { v ->
                            save { it.copy(internetTools = v) }
                        }
                        if (s.internetTools) SwitchRow("Auto-approve web actions", s.autoApproveWeb,
                            subtitle = "Clicks and typing on web pages run without asking. A web page can steer the agent, so it may press buttons you " +
                                "would not (buy, send, delete). Once a task has read your files or notes, it still asks.") { v ->
                            save { it.copy(autoApproveWeb = v) }
                        }
                        SwitchRow("Phone control", s.phoneControl,
                            subtitle = if (!phoneOn) "Lets the agent open apps, read the screen, tap and type. Also turn on \"Locus phone control\" in Android Accessibility settings (tap here after enabling this)."
                            else "On. The agent can operate other apps during tasks you start.") { v ->
                            save { it.copy(phoneControl = v) }
                            if (v && !phoneOn) ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        }
                        if (s.phoneControl) SwitchRow("Auto-approve phone actions", s.autoApprovePhone,
                            subtitle = "Taps and typing in other apps run without asking. On-screen text can steer the agent, so it could send, buy or delete " +
                                "without you confirming. You get a notification to approve when this is off.") { v ->
                            save { it.copy(autoApprovePhone = v) }
                        }
                        SwitchRow("Pause when the phone is hot", s.thermalGuard,
                            subtitle = "Waits or stops generation when the phone overheats, protecting the battery and the device.") { v ->
                            save { it.copy(thermalGuard = v) }
                        }
                    }
                }

                item { SectionHeader("Background & battery") }
                item {
                    Column {
                        Stat("Battery restrictions", when (unrestricted) { true -> "Unrestricted"; false -> "Restricted"; null -> "…" },
                            valueColor = if (unrestricted == true) C.ok else C.warn)
                        Text(OemGuide.batteryAdvice(), style = MaterialTheme.typography.bodySmall, color = C.textMuted,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
                        ListRow("Open battery settings", onClick = { OemGuide.openBatterySettings(ctx) })
                    }
                }

                item { SectionHeader("Data") }
                item {
                    Column {
                        ListRow("Clear all conversations", subtitle = if (run.running) "Unavailable while a task runs" else null,
                            onClick = if (run.running) null else ({ dialog = Dialog.CLEAR_CHATS }))
                        ListRow("Clear memory", subtitle = "Facts the agent saved about you", onClick = { dialog = Dialog.CLEAR_MEMORY })
                    }
                }

                item { SectionHeader("About") }
                item {
                    Column {
                        Stat("Version", BuildConfig.VERSION_NAME)
                        Text("Everything runs on this phone. Conversations, memory and files never leave it. " +
                            "The network is used to download models from Hugging Face and, only if you turn on internet tools or use the browser, for web pages and searches.",
                            style = MaterialTheme.typography.bodyMedium, color = C.textMuted, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
                        Text("Open-source licenses", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(start = 20.dp, top = 8.dp, bottom = 2.dp))
                        Stat("llama.cpp / ggml", "MIT")
                        Stat("PdfBox-Android", "Apache-2.0")
                        Stat("Qwen model weights", "Apache-2.0")
                        Stat("AndroidX", "Apache-2.0")
                    }
                }
            }
            SnackbarHost(snack, Modifier.align(Alignment.BottomCenter))
        }
    }

    when (dialog) {
        Dialog.CTX -> ChoiceDialog("Context length", CONTEXTS, s.contextLength, { "$it tokens" },
            onPick = { v -> save(reload = true) { it.copy(contextLength = v) } }, onDismiss = { dialog = null },
            extra = { n ->
                val p = profile
                if (target != null && p != null) FitPill(ModelCatalog.fit(p.totalRamBytes, ModelCatalog.estimateBytes(target.second, kvFor(target.first), n)))
            })
        Dialog.THREADS -> ChoiceDialog("Threads", listOf(0) + (1..(profile?.cores ?: 8)).toList(), s.threads,
            { if (it == 0) "Auto (${profile?.recommendedThreads ?: "…"})" else "$it" },
            onPick = { v -> save(reload = true) { it.copy(threads = v) } }, onDismiss = { dialog = null })
        Dialog.BATCH -> ChoiceDialog("Batch size", BATCHES, s.batch, { "$it" },
            onPick = { v -> save(reload = true) { it.copy(batch = v) } }, onDismiss = { dialog = null })
        Dialog.MAX_TOKENS -> ChoiceDialog("Max tokens per step", MAX_TOKENS, s.maxTokens, { "$it" },
            onPick = { v -> save { it.copy(maxTokens = v) } }, onDismiss = { dialog = null })
        Dialog.RESET -> ConfirmDialog("Reset settings?", "Inference, acceleration and agent settings return to their defaults. Models and data are kept.", "Reset",
            onConfirm = { save(reload = true) { AppSettings(onboarded = it.onboarded, activeModel = it.activeModel) } }, onDismiss = { dialog = null })
        Dialog.CLEAR_CHATS -> ConfirmDialog("Clear all conversations?", "Every chat and its messages are deleted from this phone. This cannot be undone.", "Delete all",
            onConfirm = {
                scope.launchCatching(snack) {
                    withContext(Dispatchers.IO) {
                        val dao = app.db.chat()
                        dao.conversations().first().forEach { c -> dao.deleteMessages(c.id); dao.deleteConversation(c.id) }
                    }
                    snack.showSnackbar("Conversations cleared")
                }
            }, onDismiss = { dialog = null })
        Dialog.CLEAR_MEMORY -> ConfirmDialog("Clear memory?", "Everything the agent remembered is deleted. This cannot be undone.", "Clear",
            onConfirm = {
                scope.launchCatching(snack) {
                    withContext(Dispatchers.IO) { app.db.memory().clear() }
                    snack.showSnackbar("Memory cleared")
                }
            }, onDismiss = { dialog = null })
        null -> {}
    }
}
