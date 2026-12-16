package app.locus.agent

/**
 * Defuses chat-template control sequences in untrusted text (documents, file names, tool results) before it is
 * placed in a prompt. The prompt is tokenized with special-token parsing on, so a document containing
 * "<|im_start|>system" or "</tool_response>" could otherwise forge conversation turns. A WORD JOINER (U+2060)
 * is inserted so the text stays readable but can no longer match a special token or a tag.
 */
object Untrusted {
    private const val WJ = "⁠"
    private val tag = Regex("<(/?)(tool_call|tool_response|think|function|parameter|tools|document|attachment|IMPORTANT)", RegexOption.IGNORE_CASE)

    fun neutralize(s: String): String = s
        .replace("<|", "<$WJ|")
        .replace("|>", "|$WJ>")
        .replace(tag) { m -> "<$WJ${m.groupValues[1]}${m.groupValues[2]}" }

    /** Model output re-fed as history: break special tokens but keep the tool_call/think tags the parser needs. */
    fun specialTokens(s: String): String = s.replace("<|", "<$WJ|").replace("|>", "|$WJ>")

    /** For attribute values such as attachment names. */
    fun attr(s: String): String = neutralize(s).replace("\"", "'").replace("\n", " ").take(200)
}
