package app.locus.agent

import kotlinx.serialization.json.Json

data class ChatMsg(val role: String, val content: String)

enum class ToolDialect { XML, JSON }

/**
 * Renders Qwen-family ChatML prompts. Mirrors the official Qwen3.5 (XML tool calls) and Qwen3/2.5 (Hermes JSON)
 * chat templates, because llama.cpp's C API cannot run Jinja templates with tools.
 */
object ChatFormat {
    private val json = Json { encodeDefaults = true }
    const val THINK_OFF = "<think>\n\n</think>\n\n"

    fun thinkCapable(chatTemplate: String?) = chatTemplate.isNullOrBlank() || chatTemplate.contains("<think>")

    fun dialectFor(chatTemplate: String?): ToolDialect =
        if (chatTemplate == null || chatTemplate.contains("<function=") || chatTemplate.contains("qwen3_5") ) ToolDialect.XML
        else if (chatTemplate.contains("<tool_call>")) ToolDialect.JSON
        else ToolDialect.XML

    fun render(
        system: String,
        tools: List<ToolSpec>,
        history: List<ChatMsg>,
        dialect: ToolDialect,
        thinking: Boolean,
        /** Template supports <think>; then "thinking off" is expressed by an empty think block, as in Qwen3's enable_thinking=false. */
        thinkCapable: Boolean = true,
    ): String {
        val sb = StringBuilder()
        sb.append("<|im_start|>system\n")
        if (tools.isNotEmpty()) {
            when (dialect) {
                ToolDialect.XML -> {
                    sb.append("# Tools\n\nYou have access to the following functions:\n\n<tools>")
                    tools.forEach { sb.append('\n').append(json.encodeToString(kotlinx.serialization.json.JsonObject.serializer(), it.toCompactSchema())) }
                    sb.append("\n</tools>\n\n")
                    sb.append(
                        """
                        If you choose to call a function ONLY reply in the following format with NO suffix:

                        <tool_call>
                        <function=example_function_name>
                        <parameter=example_parameter_1>
                        value_1
                        </parameter>
                        </function>
                        </tool_call>

                        <IMPORTANT>
                        Reminder:
                        - Function calls MUST follow the specified format: an inner <function=...></function> block must be nested within <tool_call></tool_call> XML tags
                        - Required parameters MUST be specified
                        - You may provide optional reasoning for your function call in natural language BEFORE the function call, but NOT after
                        - If there is no function call available, answer the question like normal with your current knowledge and do not tell the user about function calls
                        </IMPORTANT>
                        """.trimIndent()
                    )
                    sb.append("\n\n").append(system)
                }
                ToolDialect.JSON -> {
                    sb.append(system)
                    sb.append("\n\n# Tools\n\nYou may call one or more functions to assist with the user query.\n\nYou are provided with function signatures within <tools></tools> XML tags:\n<tools>")
                    tools.forEach { sb.append('\n').append(json.encodeToString(kotlinx.serialization.json.JsonObject.serializer(), it.toCompactSchema())) }
                    sb.append("\n</tools>\n\nFor each function call, return a json object with function name and arguments within <tool_call></tool_call> XML tags:\n<tool_call>\n{\"name\": <function-name>, \"arguments\": <args-json-object>}\n</tool_call>")
                }
            }
        } else sb.append(system)
        sb.append("<|im_end|>\n")

        val lastUser = history.indexOfLast { it.role == "user" }
        var i = 0
        while (i < history.size) {
            val m = history[i]
            when (m.role) {
                "tool" -> {
                    // Consecutive tool results share one user turn, as in the official templates.
                    sb.append("<|im_start|>user")
                    while (i < history.size && history[i].role == "tool") {
                        sb.append("\n<tool_response>\n").append(Untrusted.neutralize(history[i].content)).append("\n</tool_response>")
                        i++
                    }
                    sb.append("<|im_end|>\n")
                    continue
                }
                // Qwen3 templates keep an (empty) think block on assistant turns after the last real user query.
                "assistant" -> sb.append("<|im_start|>assistant\n").append(if (thinkCapable && i > lastUser) THINK_OFF else "").append(Untrusted.specialTokens(m.content.trim())).append("<|im_end|>\n")
                else -> sb.append("<|im_start|>").append(m.role).append('\n').append(m.content).append("<|im_end|>\n")
            }
            i++
        }
        sb.append("<|im_start|>assistant\n")
        if (!thinking && thinkCapable) sb.append(THINK_OFF)
        return sb.toString()
    }
}
