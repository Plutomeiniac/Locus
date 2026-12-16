package app.locus.ui.models

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.locus.engine.AppSettings
import app.locus.engine.Fit
import app.locus.engine.GpuProbe
import app.locus.engine.GpuStatus
import app.locus.engine.LlamaEngine
import app.locus.engine.ModelCatalog
import app.locus.ui.C
import app.locus.ui.Mono
import app.locus.ui.Pill
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Same fallback the engine uses for models outside the catalog. */
internal fun kvFor(fileName: String): Int = ModelCatalog.models.firstOrNull { it.file == fileName }?.kvBytesPerToken ?: 64_000

internal const val STORAGE_MARGIN = 200L * 1024 * 1024

internal suspend fun wantGpu(ctx: Context, s: AppSettings): Boolean =
    s.gpu && withContext(Dispatchers.IO) { GpuProbe.cached(ctx)?.status == GpuStatus.AVAILABLE }

internal fun CoroutineScope.launchCatching(snack: SnackbarHostState, block: suspend CoroutineScope.() -> Unit) = launch {
    try { block() } catch (e: CancellationException) { throw e } catch (e: Exception) { snack.showSnackbar(e.message ?: e.javaClass.simpleName) }
}

internal fun gpuExplain(status: GpuStatus?): String = when (status) {
    null, GpuStatus.UNKNOWN -> "Not tested yet. The test runs in a separate process so a faulty driver cannot crash Locus."
    GpuStatus.NOT_BUILT -> "This build does not include the OpenCL GPU backend."
    GpuStatus.NO_DRIVER -> "This phone does not expose an OpenCL driver to apps, so the GPU cannot be used."
    GpuStatus.NO_DEVICE -> "OpenCL loaded but reported no usable GPU."
    GpuStatus.CRASHED -> "The GPU driver crashed during the isolated test. GPU stays off to keep the app stable."
    GpuStatus.AVAILABLE -> "OpenCL GPU works. Best results on Adreno with Q4_0 models."
}

internal fun gpuLabel(status: GpuStatus?): Pair<String, androidx.compose.ui.graphics.Color> = when (status) {
    GpuStatus.AVAILABLE -> "Available" to C.ok
    GpuStatus.CRASHED -> "Crashed" to C.danger
    GpuStatus.NO_DRIVER, GpuStatus.NO_DEVICE, GpuStatus.NOT_BUILT -> "Unavailable" to C.textMuted
    else -> "Not tested" to C.textMuted
}

@Composable
internal fun FitPill(fit: Fit) = when (fit) {
    Fit.RECOMMENDED -> Pill("Good fit", C.ok)
    Fit.OK -> Pill("Fits", C.textMuted)
    Fit.TIGHT -> Pill("Tight", C.warn)
    Fit.TOO_LARGE -> Pill("Too large", C.danger)
}

/** Generation speed history; collected for the whole process once any models screen has been opened. */
internal object TpsHistory {
    private val _points = MutableStateFlow<List<Float>>(emptyList())
    val points: StateFlow<List<Float>> = _points.asStateFlow()
    @Volatile private var started = false

    // shortcut: only records after the first visit to Models/Performance/Settings; move into LlamaEngine if needed from launch.
    fun start(engine: LlamaEngine) {
        if (started) return
        synchronized(this) {
            if (started) return
            started = true
            CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
                engine.stats.filterNotNull().collect { s -> if (s.genTokens > 0) _points.update { (it + s.genTps.toFloat()).takeLast(60) } }
            }
        }
    }
}

@Composable
internal fun SwitchRow(title: String, checked: Boolean, subtitle: String? = null, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = if (enabled) C.text else C.textFaint)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = C.textMuted)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

/** Slider that persists only when the drag ends, so DataStore is written once per gesture. */
@Composable
internal fun SliderRow(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    format: (Float) -> String,
    steps: Int = 0,
    enabled: Boolean = true,
    onDone: (Float) -> Unit,
) {
    var v by remember(value) { mutableFloatStateOf(value) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.bodyLarge, color = if (enabled) C.text else C.textFaint, modifier = Modifier.weight(1f))
            Text(format(v), style = MaterialTheme.typography.bodyMedium.copy(fontFamily = Mono), color = C.textMuted)
        }
        Slider(value = v, onValueChange = { v = it }, onValueChangeFinished = { onDone(v) }, valueRange = range, steps = steps, enabled = enabled)
    }
}

@Composable
internal fun <T> ChoiceDialog(
    title: String,
    options: List<T>,
    selected: T,
    label: (T) -> String,
    onPick: (T) -> Unit,
    onDismiss: () -> Unit,
    extra: (@Composable (T) -> Unit)? = null,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = C.surfaceHigh,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                options.forEach { o ->
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .selectable(selected = o == selected, role = Role.RadioButton, onClick = { onPick(o); onDismiss() }),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = o == selected, onClick = null)
                        Spacer(Modifier.width(12.dp))
                        Text(label(o), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                        extra?.invoke(o)
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
internal fun ConfirmDialog(title: String, body: String, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = C.surfaceHigh,
        title = { Text(title) },
        text = { Text(body, color = C.textMuted) },
        confirmButton = { TextButton(onClick = { onConfirm(); onDismiss() }) { Text(confirm, color = C.danger) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
