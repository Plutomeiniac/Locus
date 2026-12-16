package app.locus.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.locus.agent.ApprovalRequest
import app.locus.agent.PendingApproval
import app.locus.agent.Risk
import app.locus.ui.C
import app.locus.ui.Hairline
import app.locus.ui.LocalApp
import app.locus.ui.Mono
import app.locus.ui.Pill

/** Approval overlay shown above every screen while the agent waits for a decision. */
@Composable
fun ApprovalHost() {
    val app = LocalApp.current
    val pending by app.runner.approval.collectAsStateWithLifecycle()
    val p: PendingApproval = pending ?: return
    key(p) {
        // Guard: respond() acts on whatever approval is current, so a second call could answer the next request.
        var answered by remember { mutableStateOf(false) }
        ApprovalSheet(p.request) { ok -> if (!answered) { answered = true; app.runner.respond(ok) } }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ApprovalSheet(req: ApprovalRequest, answer: (Boolean) -> Unit) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    // Answer first: hiding the sheet can itself raise onDismissRequest, which must not turn an approval into a denial.
    fun close(ok: Boolean) = answer(ok)
    val type = MaterialTheme.typography

    ModalBottomSheet(onDismissRequest = { answer(false) }, sheetState = sheet, containerColor = C.surface) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 20.dp)) {
            Text(
                when (req.risk) {
                    Risk.DESTRUCTIVE -> "Allow these changes?"
                    Risk.CREATE -> "Allow creating these files?"
                    Risk.NETWORK -> "Allow this web request?"
                    Risk.INTERACT -> "Allow this action on the web page?"
                    else -> "Allow this action?"
                },
                style = type.headlineSmall,
            )
            Spacer(Modifier.height(10.dp))
            Text(req.summary, style = type.bodyLarge, color = C.text)
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(req.tool, style = type.bodySmall.copy(fontFamily = Mono), color = C.textMuted)
                Spacer(Modifier.width(10.dp))
                Pill(req.risk.name, riskColor(req.risk.name))
            }

            val web = req.risk == Risk.NETWORK || req.risk == Risk.INTERACT
            if (web && req.localDataRead) {
                Spacer(Modifier.height(16.dp))
                Row(
                    Modifier.fillMaxWidth().background(C.warn.copy(alpha = 0.10f), RoundedCornerShape(10.dp)).padding(12.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Icon(Icons.Outlined.WarningAmber, null, tint = C.warn, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(10.dp))
                    Text("Your files or notes were read in this task. Check that nothing private is being sent below.", style = type.bodyMedium, color = C.warn)
                }
            } else if (req.tainted) {
                Spacer(Modifier.height(16.dp))
                Row(
                    Modifier.fillMaxWidth().background(C.warn.copy(alpha = 0.10f), RoundedCornerShape(10.dp)).padding(12.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Icon(Icons.Outlined.WarningAmber, null, tint = C.warn, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(10.dp))
                    Text("Proposed after reading document or web content. Make sure this matches what you asked for.", style = type.bodyMedium, color = C.warn)
                }
            }

            if (req.changes.isNotEmpty()) {
                Spacer(Modifier.height(18.dp))
                Text(
                    if (web) "Sent to the web" else if (req.changes.size == 1) "1 change" else "${req.changes.size} changes",
                    style = type.labelSmall, color = C.textFaint,
                )
                Spacer(Modifier.height(6.dp))
                Hairline(inset = 0)
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
                    itemsIndexed(req.changes) { _, c ->
                        Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                            Text(c.kind.uppercase(), style = type.labelSmall, color = if (req.risk == Risk.DESTRUCTIVE) C.danger else C.textMuted)
                            Text(
                                if (c.to.isNotEmpty()) "${c.from}\n→ ${c.to}" else c.from,
                                style = type.bodySmall.copy(fontFamily = Mono), color = C.text,
                            )
                        }
                    }
                }
                Hairline(inset = 0)
            }

            if (req.risk == Risk.DESTRUCTIVE) {
                Spacer(Modifier.height(12.dp))
                Text("Removed items go to a recoverable trash, and changes can be undone from History.", style = type.bodySmall, color = C.textFaint)
            }

            Spacer(Modifier.height(20.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = { close(false) }, modifier = Modifier.weight(1f).height(48.dp)) { Text("Deny") }
                Button(
                    onClick = { close(true) },
                    modifier = Modifier.weight(1f).height(48.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = C.accent, contentColor = C.bg),
                ) { Text("Approve") }
            }
        }
    }
}
