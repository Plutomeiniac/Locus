package app.locus.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive

data class RawCall(val name: String, val args: JsonObject?, val error: String? = null)

data class ParsedOutput(
    val thinking: String,
    val content: String,
    val calls: List<RawCall>,
)

/**
 * Parses Qwen-family assistant output. Handles both tool-call dialects:
 *  - JSON:  <tool_call>{"name": "x", "arguments": {...}}</tool_call>            (Qwen2.5 / Qwen3)
 *  - XML:   <tool_call><function=x><parameter=a>v</parameter></function></tool_call> (Qwen3-Coder / Qwen3.5)
 * Never executes anything; output is only data for [ToolValidator].
 */
object ToolCallParser {
    private val json = Json { isLenient = true; ignoreUnknownKeys = true }
    private val thinkRe = Regex("<think>(.*?)(</think>|$)", RegexOption.DOT_MATCHES_ALL)
    private val callRe = Regex("<tool_call>(.*?)(</tool_call>|$)", RegexOption.DOT_MATCHES_ALL)
    private val bareCall = Regex("\\{\\s*\"name\"\\s*:\\s*\"[A-Za-z_][A-Za-z0-9_]*\"\\s*,\\s*\"(arguments|parameters)\"\\s*:.*\\}", RegexOption.DOT_MATCHES_ALL)
    private val fnRe = Regex("<function=([^>\\s]+)>(.*?)(</function>|$)", RegexOption.DOT_MATCHES_ALL)
    private val paramRe = Regex("<parameter=([^>\\s]+)>(.*?)</parameter>", RegexOption.DOT_MATCHES_ALL)

    fun parse(raw: String): ParsedOutput {
        var text = raw
        // Some templates open <think> in the prompt, so output may start mid-thought and only contain </think>.
        val thinking = StringBuilder()
        val closeOnly = text.indexOf("</think>")
        if (closeOnly >= 0 && text.lastIndexOf("<think>", closeOnly) < 0) {
            thinking.append(text.substring(0, closeOnly))
            text = text.substring(closeOnly + "</think>".length)
        }
        thinkRe.findAll(text).forEach { thinking.append(it.groupValues[1]) }
        text = thinkRe.replace(text, "")

        // Small models sometimes drop the opening tag ("{...}</tool_call>") or emit a bare {"name":..,"arguments":..}.
        if (!text.contains("<tool_call>")) {
            val close = text.indexOf("</tool_call>")
            val brace = text.indexOf('{')
            if (close >= 0) text = text.substring(0, if (brace in 0 until close) brace else 0) + "<tool_call>" + text.substring(if (brace in 0 until close) brace else 0)
            else if (bareCall.matches(text.trim())) text = "<tool_call>" + text.trim() + "</tool_call>"
        }
        var calls = callRe.findAll(text).map { parseCall(it.groupValues[1].trim()) }.toList()
        val content = callRe.replace(text, "").trim()
        var think = thinking.toString()
        // Qwen3.5 sometimes emits the call inside <think> and then stops (llama.cpp #20837); recover it.
        if (calls.isEmpty() && content.isEmpty()) {
            calls = callRe.findAll(think).map { parseCall(it.groupValues[1].trim()) }.toList()
            if (calls.isNotEmpty()) think = callRe.replace(think, "")
        }
        return ParsedOutput(think.trim(), content, calls)
    }

    private fun parseCall(body: String): RawCall {
        if (body.isEmpty()) return RawCall("", null, "Empty tool call.")
        fnRe.find(body)?.let { m ->
            val name = m.groupValues[1].trim()
            val args = LinkedHashMap<String, JsonElement>()
            paramRe.findAll(m.groupValues[2]).forEach { p -> args[p.groupValues[1].trim()] = xmlValue(p.groupValues[2]) }
            return RawCall(name, JsonObject(args))
        }
        val start = body.indexOf('{')
        val end = body.lastIndexOf('}')
        if (start < 0 || end <= start) return RawCall("", null, "Tool call is not valid JSON.")
        val obj = runCatching { json.parseToJsonElement(body.substring(start, end + 1)) as? JsonObject }.getOrNull()
            ?: return RawCall("", null, "Tool call is not valid JSON.")
        val name = runCatching { obj["name"]?.jsonPrimitive?.content }.getOrNull()
            ?: return RawCall("", null, "Tool call has no 'name'.")
        val argsEl = obj["arguments"] ?: obj["parameters"]
        val args = when (argsEl) {
            null -> JsonObject(emptyMap())
            is JsonObject -> argsEl
            // Some models double-encode arguments as a JSON string.
            is JsonPrimitive -> if (argsEl.isString) runCatching { json.parseToJsonElement(argsEl.content) as? JsonObject }.getOrNull() else null
            else -> null
        } ?: return RawCall(name, null, "'arguments' must be a JSON object.")
        return RawCall(name, args)
    }

    private fun xmlValue(v: String): JsonElement {
        val t = v.trim('\n', '\r')
        val s = t.trim()
        if (s.startsWith("[") || s.startsWith("{") || s == "true" || s == "false" || s.toLongOrNull() != null) {
            runCatching { return json.parseToJsonElement(s) }
        }
        return JsonPrimitive(t)
    }
}
