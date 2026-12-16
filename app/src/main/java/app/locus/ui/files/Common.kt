package app.locus.ui.files

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BatteryChargingFull
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.locus.LocusApp
import app.locus.agent.Plan
import app.locus.agent.Tool
import app.locus.agent.ToolContext
import app.locus.agent.ToolValidator
import app.locus.agent.Validation
import app.locus.engine.OemGuide
import app.locus.storage.FsException
import app.locus.ui.C
import app.locus.ui.Hairline
import app.locus.ui.ListRow
import app.locus.ui.Mono
import app.locus.ui.Pill
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject

/** Plans a file action through the same agent tool the assistant uses, so validation, preview, history and undo match. */
internal suspend fun planTool(app: LocusApp, tool: Tool, args: JsonObject): Plan = withContext(Dispatchers.IO) {
    when (val v = ToolValidator.validate(tool.spec, args)) {
        is Validation.Ok -> tool.plan(v.args, ToolContext(app.fs, app.db, app.extractor, { _, _ -> "" }, null))
        is Validation.Invalid -> throw FsException(v.message)
    }
}

internal fun Throwable.userMessage(): String = message?.takeIf { it.isNotBlank() } ?: javaClass.simpleName

/** One-line snackbar text for a multi-line tool result. */
internal fun shortResult(s: String): String {
    val lines = s.lines().filter { it.isNotBlank() }
    return when {
        lines.isEmpty() -> "Done."
        lines.size == 1 -> lines[0]
        else -> "${lines[0]} (+${lines.size - 1} more)"
    }
}

/** Confirmation listing every change a plan will make. */
@Composable
internal fun PlanDialog(plan: Plan, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = C.surfaceHigh,
        title = { Text(plan.summary, style = MaterialTheme.typography.titleMedium) },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                items(plan.changes) { c ->
                    Column(Modifier.padding(vertical = 6.dp)) {
                        Text(c.kind.replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.labelMedium, color = C.textMuted)
                        Text(c.from, style = MaterialTheme.typography.bodySmall.copy(fontFamily = Mono), maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (c.to.isNotEmpty()) Text("→ ${c.to}", style = MaterialTheme.typography.bodySmall.copy(fontFamily = Mono), color = C.accent, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text("Confirm") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
internal fun ConfirmDialog(title: String, body: String, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit, danger: Boolean = false) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = C.surfaceHigh,
        title = { Text(title, style = MaterialTheme.typography.titleMedium) },
        text = { Text(body, style = MaterialTheme.typography.bodyMedium, color = C.textMuted) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(confirm, color = if (danger) C.danger else C.accent) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

internal fun hasNotificationPermission(ctx: Context): Boolean =
    Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

/** Notification permission (API 33+) and battery-restriction status, re-checked whenever the screen resumes. */
@Composable
internal fun NotificationAndBatteryRows() {
    val ctx = LocalContext.current
    var notif by remember { mutableStateOf(hasNotificationPermission(ctx)) }
    var unrestricted by remember { mutableStateOf(OemGuide.isUnrestricted(ctx)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        notif = hasNotificationPermission(ctx)
        unrestricted = OemGuide.isUnrestricted(ctx)
    }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { notif = it }

    if (Build.VERSION.SDK_INT >= 33) {
        ListRow(
            "Notifications",
            subtitle = if (notif) "Allowed. You see progress of long tasks and downloads." else "Off. Progress of background tasks and downloads stays hidden.",
            icon = Icons.Outlined.Notifications,
            trailing = {
                if (notif) Pill("Allowed", C.ok)
                else TextButton(onClick = { request.launch(Manifest.permission.POST_NOTIFICATIONS) }) { Text("Allow") }
            },
        )
        Hairline()
    }
    ListRow(
        "Background activity",
        subtitle = if (unrestricted) "Unrestricted. Long tasks and downloads keep running." else "Restricted. The system may pause long tasks.",
        icon = Icons.Outlined.BatteryChargingFull,
        trailing = { Pill(if (unrestricted) "Unrestricted" else "Restricted", if (unrestricted) C.ok else C.warn) },
    )
    Text(OemGuide.batteryAdvice(), style = MaterialTheme.typography.bodySmall, color = C.textMuted, modifier = Modifier.padding(start = 56.dp, end = 20.dp))
    TextButton(onClick = { OemGuide.openBatterySettings(ctx) }, modifier = Modifier.padding(start = 44.dp)) { Text("Open battery settings") }
}
