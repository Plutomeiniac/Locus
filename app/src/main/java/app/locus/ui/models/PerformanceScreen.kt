package app.locus.ui.models

import android.os.PowerManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import app.locus.engine.DeviceProfile
import app.locus.engine.DeviceProfiler
import app.locus.engine.EngineState
import app.locus.engine.GpuProbe
import app.locus.engine.GpuProbeResult
import app.locus.engine.GpuStatus
import app.locus.engine.LiveStats
import app.locus.ui.C
import app.locus.ui.ListRow
import app.locus.ui.LocalApp
import app.locus.ui.Mono
import app.locus.ui.ScreenScaffold
import app.locus.ui.SectionHeader
import app.locus.ui.Stat
import app.locus.ui.fmtBytes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private data class BenchRow(val mode: String, val model: String, val pp: Double, val tg: Double)

@Composable
fun PerformanceScreen() {
    val app = LocalApp.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val snack = remember { SnackbarHostState() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle

    val state by app.engine.state.collectAsStateWithLifecycle()
    val stats by app.engine.stats.collectAsStateWithLifecycle()
    val engineBusy by app.engine.busy.collectAsStateWithLifecycle()
    val run by app.runner.state.collectAsStateWithLifecycle()
    val history by TpsHistory.points.collectAsStateWithLifecycle()
    val profile by produceState<DeviceProfile?>(null) { value = withContext(Dispatchers.Default) { DeviceProfiler.profile(ctx) } }

    var cpuVariant by remember { mutableStateOf<String?>(null) }
    var devices by remember { mutableStateOf<List<String>>(emptyList()) }
    var initError by remember { mutableStateOf<String?>(null) }
    var gpu by remember { mutableStateOf<GpuProbeResult?>(null) }
    var live by remember { mutableStateOf<LiveStats?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    val results = remember { mutableStateListOf<BenchRow>() }
    var comparison by remember { mutableStateOf<List<BenchRow>>(emptyList()) }

    LaunchedEffect(Unit) {
        TpsHistory.start(app.engine)
        gpu = withContext(Dispatchers.IO) { GpuProbe.cached(ctx) }
        try {
            cpuVariant = app.engine.ensureInit()
            devices = withContext(Dispatchers.Default) { app.engine.devices() }.lines().filter { it.isNotBlank() }.map { it.replace('\t', ' ').trim() }
        } catch (e: CancellationException) { throw e } catch (e: Exception) { initError = e.message ?: "Engine failed to initialise" }
    }
    LaunchedEffect(Unit) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                live = withContext(Dispatchers.Default) { DeviceProfiler.live(ctx, app.models.dir) }
                delay(1000)
            }
        }
    }

    val loaded = (state as? EngineState.Ready)?.model
    val locked = busy != null || run.running || engineBusy || state is EngineState.Loading

    fun task(label: String, block: suspend () -> Unit) {
        scope.launchCatching(snack) {
            busy = label
            try { block() } finally { busy = null }
        }
    }

    ScreenScaffold(title = "Performance", subtitle = profile?.let { "${it.manufacturer} ${it.model}" }) { pad ->
        Box(Modifier.fillMaxSize().padding(pad)) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
                item { SectionHeader("Device") }
                val p = profile
                if (p != null) {
                    item { Column {
                        Stat("Device", "${p.manufacturer} ${p.model}")
                        Stat("SoC", "${p.socVendor.name.lowercase().replaceFirstChar { it.uppercase() }} · ${p.socName}")
                        Stat("ABI", p.abi)
                        val freqs = p.maxFreqsMHz.filter { it > 0 }
                        Stat("Cores", if (freqs.isEmpty()) "${p.cores}" else "${p.cores} · " +
                            freqs.groupingBy { it }.eachCount().toSortedMap().entries.joinToString(" ") { "${it.value}×${it.key}" } + " MHz")
                        Stat("Performance cores", "${p.perfCores}")
                        listOf("asimddp" to "Dot product (asimddp)", "i8mm" to "Int8 matmul (i8mm)", "sve2" to "SVE2", "sme" to "SME").forEach { (flag, label) ->
                            val has = flag in p.cpuFeatures
                            Stat(label, if (has) "yes" else "no", valueColor = if (has) C.ok else C.textFaint)
                        }
                        Stat("RAM", fmtBytes(p.totalRamBytes))
                        Stat("GPU", p.gpuRenderer)
                        Stat("GPU vendor", p.gpuVendor)
                        if (p.cpuFeatures.isNotEmpty()) Text(p.cpuFeatures.sorted().joinToString(" "),
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = Mono), color = C.textFaint,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
                    } }
                } else item { LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 20.dp), color = C.accent, trackColor = C.surfaceHigh) }

                item { SectionHeader("Inference backend") }
                item { Column {
                    Stat("CPU backend", cpuVariant ?: if (initError != null) "unavailable" else "…", valueColor = if (initError != null) C.danger else C.text)
                    initError?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = C.danger, modifier = Modifier.padding(horizontal = 20.dp)) }
                    devices.forEach { Text(it, style = MaterialTheme.typography.bodySmall.copy(fontFamily = Mono), color = C.textMuted, modifier = Modifier.padding(horizontal = 20.dp, vertical = 2.dp)) }
                    val (label, color) = gpuLabel(gpu?.status)
                    Stat("GPU (OpenCL)", label, valueColor = color)
                    Text(gpuExplain(gpu?.status) + (gpu?.detail?.takeIf { it.isNotBlank() }?.let { "\n$it" } ?: ""),
                        style = MaterialTheme.typography.bodySmall, color = C.textMuted, modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
                } }

                item { SectionHeader("Live") }
                item { Column {
                    val l = live
                    if (l == null) Stat("Reading sensors", "…") else {
                        Stat("Available RAM", fmtBytes(l.availRamBytes), valueColor = if (l.lowMemory) C.danger else C.text)
                        Stat("Low memory", if (l.lowMemory) "yes" else "no", valueColor = if (l.lowMemory) C.danger else C.textMuted)
                        Stat("App memory (PSS)", fmtBytes(l.appPssBytes))
                        Stat("Native heap", fmtBytes(l.appNativeHeapBytes))
                        Stat("Thermal status", DeviceProfiler.thermalLabel(l.thermalStatus), valueColor = when {
                            l.thermalStatus <= PowerManager.THERMAL_STATUS_LIGHT -> C.ok
                            l.thermalStatus == PowerManager.THERMAL_STATUS_MODERATE -> C.warn
                            else -> C.danger
                        })
                        l.thermalHeadroom?.let { Stat("Thermal headroom", "%.2f".format(it), valueColor = if (it >= 1f) C.danger else C.text) }
                        l.batteryTempC?.let { Stat("Battery temperature", "%.1f °C".format(it)) }
                        l.batteryPct?.let { Stat("Battery", "$it%" + if (l.charging) " · charging" else "") }
                        Stat("Free storage", fmtBytes(l.freeStorageBytes))
                    }
                    if (history.size >= 2) {
                        Stat("Generation speed", "%.1f tok/s".format(history.last()))
                        Sparkline(history, Modifier.fillMaxWidth().height(44.dp).padding(horizontal = 20.dp, vertical = 6.dp))
                    }
                } }

                item { SectionHeader("Last generation") }
                item { Column {
                    val s = stats
                    if (s == null) ListRow("No generation yet", subtitle = "Run a chat to see speed figures.")
                    else {
                        Stat("Prompt", "%.1f tok/s".format(s.promptTps))
                        Stat("Generation", "%.1f tok/s".format(s.genTps))
                        Stat("Tokens", "${s.promptTokens} in · ${s.genTokens} out")
                        Stat("Reused prefix", "${s.reused} tokens")
                        Stat("Stop reason", s.stop)
                    }
                } }

                item { SectionHeader("Benchmark") }
                item { Column {
                    val cpuOk = loaded != null && loaded.gpuLayers == 0
                    ListRow("Run CPU benchmark",
                        subtitle = when {
                            loaded == null -> "Load a model first."
                            !cpuOk -> "The model is running on the GPU. Use the comparison below."
                            else -> "256-token prompt, 64 generated tokens"
                        },
                        onClick = if (cpuOk && !locked) ({
                            val m = loaded!!
                            task("cpu") { val (pp, tg) = app.engine.bench(256, 64); results += BenchRow("CPU", m.name, pp, tg) }
                        }) else null)
                    ListRow("Test GPU", subtitle = gpu?.detail?.takeIf { it.isNotBlank() } ?: "Runs in an isolated process",
                        onClick = if (!locked) ({ task("gpu") { gpu = GpuProbe.run(ctx, force = true) } }) else null)
                    if (gpu?.status == GpuStatus.AVAILABLE) {
                        ListRow("Benchmark GPU vs CPU",
                            subtitle = if (loaded == null) "Load a model first." else "Reloads ${loaded.name} twice, then restores your setting",
                            onClick = if (loaded != null && !locked) ({
                                val m = loaded
                                task("compare") {
                                    try {
                                        val s = app.settings.get()
                                        val g = app.engine.load(m.file, s, useGpu = true)
                                        val (gp, gt) = app.engine.bench(256, 64)
                                        val gRow = BenchRow(if (g.gpuLayers > 0) "GPU (${g.gpuLayers} layers)" else "GPU unavailable, ran on CPU", g.name, gp, gt)
                                        val c = app.engine.load(m.file, s, useGpu = false)
                                        val (cp, ct) = app.engine.bench(256, 64)
                                        val cRow = BenchRow("CPU", c.name, cp, ct)
                                        comparison = listOf(gRow, cRow)
                                        results += gRow; results += cRow
                                    } finally {
                                        val s = app.settings.get()
                                        val gpuPref = wantGpu(ctx, s)
                                        if (app.engine.loaded?.let { (it.gpuLayers > 0) != gpuPref || it.file != m.file } != false)
                                            app.engine.load(m.file, s, gpuPref)
                                    }
                                }
                            }) else null)
                    }
                    if (busy != null || engineBusy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), color = C.accent, trackColor = C.surfaceHigh)
                    if (comparison.isNotEmpty()) {
                        Text("GPU vs CPU", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(start = 20.dp, top = 12.dp, bottom = 2.dp))
                        comparison.forEach { Stat(it.mode, "pp %.1f · tg %.1f tok/s".format(it.pp, it.tg)) }
                    }
                    if (results.isNotEmpty()) {
                        Text("Measured on this device", style = MaterialTheme.typography.labelMedium, color = C.textFaint,
                            modifier = Modifier.padding(start = 20.dp, top = 12.dp, bottom = 2.dp))
                        results.asReversed().forEach { Stat("${it.mode} · ${it.model}", "pp %.1f · tg %.1f".format(it.pp, it.tg)) }
                    }
                } }

                item { SectionHeader("NPU") }
                item {
                    Text(
                        "NPU acceleration (Qualcomm Hexagon, MediaTek APU, Google TPU) is not used. llama.cpp's Hexagon backend needs " +
                            "Qualcomm's proprietary Hexagon SDK at build time and supports only some Snapdragon generations, so this build " +
                            "runs on the CPU, with optional OpenCL GPU acceleration on Adreno.",
                        style = MaterialTheme.typography.bodyMedium, color = C.textMuted,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                    )
                }
            }
            SnackbarHost(snack, Modifier.align(Alignment.BottomCenter))
        }
    }
}

@Composable
private fun Sparkline(points: List<Float>, modifier: Modifier) {
    Canvas(modifier) {
        val max = points.max().coerceAtLeast(0.1f)
        val dx = size.width / (points.size - 1)
        val path = Path()
        points.forEachIndexed { i, v ->
            val o = Offset(i * dx, size.height - v / max * size.height)
            if (i == 0) path.moveTo(o.x, o.y) else path.lineTo(o.x, o.y)
        }
        drawPath(path, C.accent, style = Stroke(width = 1.5.dp.toPx()))
    }
}
