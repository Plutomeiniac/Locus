package app.locus.ui.chat

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.locus.agent.TimelineItem
import app.locus.ui.C
import app.locus.ui.Mono
import app.locus.ui.Pill

internal fun riskColor(risk: String?): Color = when (risk) {
    "DESTRUCTIVE" -> C.danger
    "CREATE" -> C.info
    "READ" -> C.textMuted
    "NETWORK" -> C.info
    "INTERACT" -> C.warn
    else -> C.textFaint
}

private fun nodeColor(t: TimelineItem): Color = when {
    t.ok == false || t.kind == "error" || t.kind == "rejected" -> C.danger
    t.kind == "approval" -> C.warn
    t.kind == "tool" -> C.accent
    t.ok == true || t.kind == "final" -> C.ok
    t.kind == "thought" -> C.textMuted
    else -> C.textFaint
}

internal fun fmtMillis(ms: Long): String = if (ms < 1000) "$ms ms" else "%.1f s".format(ms / 1000.0)

/** Vertical run timeline. Not lazy, so it can sit inside a LazyColumn item; prefer [timelineItems] for long lists. */
@Composable
fun Timeline(items: List<TimelineItem>, modifier: Modifier = Modifier, live: Boolean = false) {
    Column(modifier.fillMaxWidth()) {
        items.forEachIndexed { i, t -> TimelineRow(t, first = i == 0, last = i == items.lastIndex, active = live && i == items.lastIndex) }
    }
}

/** Lazy variant of [Timeline] for use directly inside a LazyColumn. */
fun LazyListScope.timelineItems(items: List<TimelineItem>, live: Boolean = false) {
    itemsIndexed(items, key = { i, t -> "tl-$i-${t.at}" }) { i, t ->
        TimelineRow(t, first = i == 0, last = i == items.lastIndex, active = live && i == items.lastIndex)
    }
}

@Composable
private fun TimelineRow(t: TimelineItem, first: Boolean, last: Boolean, active: Boolean) {
    var open by rememberSaveable(t.at, t.title) { mutableStateOf(false) }
    val dot = nodeColor(t)
    val hasDetail = t.detail.isNotBlank()
    val isStep = t.kind == "step"
    Column(
        Modifier.fillMaxWidth()
            .then(if (hasDetail) Modifier.clickable { open = !open } else Modifier)
            .drawBehind {
                val x = 28.dp.toPx()
                val cy = 21.dp.toPx()
                if (!first) drawLine(C.hairline, Offset(x, 0f), Offset(x, cy), strokeWidth = 1.dp.toPx())
                if (!last) drawLine(C.hairline, Offset(x, cy), Offset(x, size.height), strokeWidth = 1.dp.toPx())
                val r = (if (isStep) 3 else 4).dp.toPx()
                drawCircle(dot, r, Offset(x, cy))
                if (active) drawCircle(dot.copy(alpha = 0.35f), r + 4.dp.toPx(), Offset(x, cy), style = Stroke(1.dp.toPx()))
            }
            .heightIn(min = 42.dp)
            .padding(start = 48.dp, end = 20.dp, top = 11.dp, bottom = 9.dp)
            .animateContentSize(),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                t.title,
                style = if (isStep) MaterialTheme.typography.labelMedium else MaterialTheme.typography.bodyMedium,
                color = if (isStep) C.textFaint else C.text,
                modifier = Modifier.weight(1f),
            )
            if (t.kind == "tool" && t.risk != null) { Spacer(Modifier.width(8.dp)); Pill(t.risk, riskColor(t.risk)) }
            if (t.millis != null) {
                Spacer(Modifier.width(8.dp))
                Text(fmtMillis(t.millis), style = MaterialTheme.typography.bodySmall.copy(fontFamily = Mono), color = C.textFaint)
            }
        }
        if (hasDetail) {
            Text(
                t.detail,
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = Mono),
                color = C.textMuted,
                maxLines = if (open) Int.MAX_VALUE else 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 3.dp),
            )
        }
    }
}
