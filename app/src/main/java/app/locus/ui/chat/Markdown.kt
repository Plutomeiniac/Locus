package app.locus.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import app.locus.ui.C
import app.locus.ui.Mono

/** Removes reasoning and tool-call markup so only user-facing prose is shown. Safe on partial (streaming) text. */
internal fun cleanModelText(raw: String): String {
    var t = raw.substringBefore("<tool_call>").substringBefore("<function=")
    t = t.replace(Regex("<think>.*?(</think>|$)", RegexOption.DOT_MATCHES_ALL), "")
    if ("</think>" in t) t = t.substringAfterLast("</think>")
    return t.trim()
}

private sealed interface Block
private data class Heading(val level: Int, val text: String) : Block
private data class Para(val text: String) : Block
private data class Code(val text: String) : Block
private data class Items(val items: List<Pair<String, String>>) : Block

private val headingRe = Regex("^(#{1,6})\\s+(.*)$")
private val bulletRe = Regex("^\\s*[-*+]\\s+(.*)$")
private val numberRe = Regex("^\\s*(\\d+)[.)]\\s+(.*)$")

private fun parseBlocks(src: String): List<Block> {
    val out = ArrayList<Block>()
    val para = StringBuilder()
    val items = ArrayList<Pair<String, String>>()
    fun flush() {
        if (para.isNotBlank()) out += Para(para.toString().trim())
        para.clear()
        if (items.isNotEmpty()) { out += Items(items.toList()); items.clear() }
    }
    val lines = src.lines()
    var i = 0
    while (i < lines.size) {
        val line = lines[i]
        if (line.trimStart().startsWith("```")) {
            flush()
            val code = StringBuilder()
            i++
            while (i < lines.size && !lines[i].trimStart().startsWith("```")) { code.appendLine(lines[i]); i++ }
            out += Code(code.toString().trimEnd())
            i++; continue
        }
        val h = headingRe.find(line)
        val b = bulletRe.find(line)
        val n = numberRe.find(line)
        when {
            line.isBlank() -> flush()
            h != null -> { flush(); out += Heading(h.groupValues[1].length, h.groupValues[2]) }
            b != null -> { if (para.isNotBlank()) flush(); items += "•" to b.groupValues[1] }
            n != null -> { if (para.isNotBlank()) flush(); items += "${n.groupValues[1]}." to n.groupValues[2] }
            items.isNotEmpty() -> items[items.lastIndex] = items.last().let { it.first to it.second + " " + line.trim() }
            else -> { if (para.isNotEmpty()) para.append('\n'); para.append(line) }
        }
        i++
    }
    flush()
    return out
}

/** Inline **bold**, *italic* and `code`. Underscores are left alone because file names use them. */
private fun inline(s: String): AnnotatedString = buildAnnotatedString {
    var i = 0
    while (i < s.length) {
        val c = s[i]
        if (c == '`') {
            val end = s.indexOf('`', i + 1)
            if (end > i) {
                withStyle(SpanStyle(fontFamily = Mono, background = C.surfaceHigh, color = C.text)) { append(s.substring(i + 1, end)) }
                i = end + 1; continue
            }
        }
        if (s.startsWith("**", i)) {
            val end = s.indexOf("**", i + 2)
            if (end > i + 2) {
                withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(inline(s.substring(i + 2, end))) }
                i = end + 2; continue
            }
        }
        if (c == '*' && i + 1 < s.length && !s[i + 1].isWhitespace() && (i == 0 || !s[i - 1].isLetterOrDigit())) {
            val end = s.indexOf('*', i + 1)
            // Require a non-space before the closing star so globs like "*.pdf and *.txt" stay literal.
            if (end > i + 1 && !s[end - 1].isWhitespace()) {
                withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(inline(s.substring(i + 1, end))) }
                i = end + 1; continue
            }
        }
        append(c); i++
    }
}

@Composable
internal fun MarkdownText(text: String, modifier: Modifier = Modifier, color: Color = C.text) {
    val blocks = remember(text) { parseBlocks(text) }
    val type = MaterialTheme.typography
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        blocks.forEach { b ->
            when (b) {
                is Heading -> Text(inline(b.text), color = color, style = when (b.level) {
                    1 -> type.titleLarge; 2 -> type.titleMedium; else -> type.titleSmall
                })
                is Para -> Text(inline(b.text), color = color, style = type.bodyLarge)
                is Code -> Box(
                    Modifier.fillMaxWidth().background(C.surface, RoundedCornerShape(10.dp))
                        .horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 12.dp)
                ) { Text(b.text, style = type.bodySmall.copy(fontFamily = Mono), color = C.text) }
                is Items -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    b.items.forEach { (marker, body) ->
                        Row {
                            Text(marker, color = C.textMuted, style = type.bodyLarge, modifier = Modifier.widthIn(min = 22.dp).padding(end = 6.dp))
                            Text(inline(body), color = color, style = type.bodyLarge)
                        }
                    }
                }
            }
        }
    }
}
