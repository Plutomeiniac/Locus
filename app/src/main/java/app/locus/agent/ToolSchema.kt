package app.locus.agent

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** How dangerous a tool is. Drives auto-execution vs. user approval. */
enum class Risk {
    /** Reads inside authorized folders. Runs automatically. */
    READ,
    /** Creates new things without touching existing data (new file/folder, copy to new name). */
    CREATE,
    /** Moves, renames, overwrites or deletes existing data. Always needs approval. */
    DESTRUCTIVE,
    /** App-internal state such as memory. Runs automatically. */
    INTERNAL,
    /** Sends a request to the internet (search, open a page or link). Needs approval once local data was read. */
    NETWORK,
    /** Types into or presses a control on a web page. Always needs approval. */
    INTERACT,
}

enum class ParamType(val json: String) { STRING("string"), INTEGER("integer"), BOOLEAN("boolean"), STRING_ARRAY("array") }

data class Param(
    val name: String,
    val type: ParamType,
    val description: String,
    val required: Boolean = true,
    val enum: List<String>? = null,
    val maxLength: Int = 4096,
    val min: Long? = null,
    val max: Long? = null,
)

data class ToolSpec(
    val name: String,
    val description: String,
    val params: List<Param>,
    val risk: Risk,
) {
    /** OpenAI-style function schema, which is what Qwen chat templates embed. */
    /**
     * Compact form used in prompts: ~45% fewer tokens than the full JSON schema, which matters because every prompt
     * token costs ~15-50 ms on a phone CPU. Optional parameters end in "?"; the type and description share one string.
     */
    fun toCompactSchema(): JsonObject = buildJsonObject {
        put("name", name)
        put("description", description)
        putJsonObject("parameters") {
            params.forEach { p ->
                val type = if (p.type == ParamType.STRING_ARRAY) "string[]" else p.type.json
                val enum = p.enum?.let { " (one of: ${it.joinToString()})" } ?: ""
                put(if (p.required) p.name else p.name + "?", "$type. ${p.description}$enum")
            }
        }
    }

    fun toJsonSchema(): JsonObject = buildJsonObject {
        put("type", "function")
        putJsonObject("function") {
            put("name", name)
            put("description", description)
            putJsonObject("parameters") {
                put("type", "object")
                putJsonObject("properties") {
                    params.forEach { p ->
                        putJsonObject(p.name) {
                            put("type", p.type.json)
                            put("description", p.description)
                            if (p.type == ParamType.STRING_ARRAY) putJsonObject("items") { put("type", "string") }
                            p.enum?.let { e -> putJsonArray("enum") { e.forEach { add(JsonPrimitive(it)) } } }
                        }
                    }
                }
                put("required", buildJsonArray { params.filter { it.required }.forEach { add(JsonPrimitive(it.name)) } })
            }
        }
    }
}

/** Validated, typed arguments. Only produced by [ToolValidator]. */
class Args internal constructor(private val values: Map<String, Any?>) {
    fun str(name: String): String = values[name] as String
    fun strOrNull(name: String): String? = values[name] as String?
    fun long(name: String, default: Long): Long = (values[name] as Long?) ?: default
    fun bool(name: String, default: Boolean): Boolean = (values[name] as Boolean?) ?: default
    @Suppress("UNCHECKED_CAST")
    fun list(name: String): List<String> = (values[name] as List<String>?) ?: emptyList()
    override fun toString() = values.toString()
}

sealed interface Validation {
    data class Ok(val args: Args) : Validation
    data class Invalid(val message: String) : Validation
}

object ToolValidator {
    fun validate(spec: ToolSpec, rawIn: JsonObject): Validation {
        // The compact prompt schema marks optional params as "name?"; accept that spelling from the model.
        val raw = JsonObject(rawIn.mapKeys { it.key.removeSuffix("?") })
        val known = spec.params.associateBy { it.name }
        val unknown = raw.keys - known.keys
        if (unknown.isNotEmpty()) return Validation.Invalid("Unknown argument(s) ${unknown.joinToString()} for ${spec.name}. Allowed: ${known.keys.joinToString()}")
        val out = HashMap<String, Any?>()
        for (p in spec.params) {
            val v = raw[p.name]
            if (v == null || v is kotlinx.serialization.json.JsonNull) {
                if (p.required) return Validation.Invalid("Missing required argument '${p.name}' for ${spec.name}.")
                continue
            }
            val parsed = coerce(p, v) ?: return Validation.Invalid("Argument '${p.name}' must be ${p.type.json}.")
            when (parsed) {
                is String -> {
                    if (parsed.length > p.maxLength) return Validation.Invalid("Argument '${p.name}' is too long (max ${p.maxLength}).")
                    if (parsed.any { it.code < 0x20 && it != '\n' && it != '\t' && it != '\r' }) return Validation.Invalid("Argument '${p.name}' contains control characters.")
                    if (p.enum != null && parsed !in p.enum) return Validation.Invalid("Argument '${p.name}' must be one of ${p.enum}.")
                }
                is Long -> {
                    if (p.min != null && parsed < p.min) return Validation.Invalid("Argument '${p.name}' must be >= ${p.min}.")
                    if (p.max != null && parsed > p.max) return Validation.Invalid("Argument '${p.name}' must be <= ${p.max}.")
                }
                is List<*> -> if (parsed.size > 500) return Validation.Invalid("Argument '${p.name}' has too many items (max 500).")
            }
            out[p.name] = parsed
        }
        return Validation.Ok(Args(out))
    }

    // Small models often emit "5" for 5 or "true" for true; accept those, reject anything else.
    private fun coerce(p: Param, v: JsonElement): Any? = when (p.type) {
        ParamType.STRING -> (v as? JsonPrimitive)?.takeIf { it.isString || it.longOrNull != null }?.content
        ParamType.INTEGER -> (v as? JsonPrimitive)?.let { it.longOrNull ?: it.content.trim().toLongOrNull() }
        ParamType.BOOLEAN -> (v as? JsonPrimitive)?.let { it.booleanOrNull ?: it.content.trim().lowercase().toBooleanStrictOrNull() }
        ParamType.STRING_ARRAY -> when (v) {
            is JsonArray -> v.map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content ?: return null }
            is JsonPrimitive -> if (v.isString) listOf(v.content) else null
            else -> null
        }
    }
}
