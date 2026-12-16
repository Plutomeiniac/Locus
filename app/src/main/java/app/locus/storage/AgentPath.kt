package app.locus.storage

import java.text.Normalizer

/**
 * Agent-visible path: "/<root label>/<segment>/...". The first segment must be an authorized root.
 * Rejects traversal and anything that could escape a root; there is no "..", no absolute device path.
 */
@JvmInline
value class AgentPath private constructor(val segments: List<String>) {
    val root: String get() = segments.first()
    val isRoot: Boolean get() = segments.size == 1
    val name: String get() = segments.last()
    val parent: AgentPath? get() = if (segments.size > 1) AgentPath(segments.dropLast(1)) else null
    fun child(name: String): AgentPath = AgentPath(segments + validName(name).getOrThrow())
    override fun toString() = "/" + segments.joinToString("/")

    companion object {
        private val forbidden = Regex("[\\u0000-\\u001f\"*:<>?|\\\\]")

        fun parse(input: String): Result<AgentPath> {
            val norm = Normalizer.normalize(input.trim(), Normalizer.Form.NFC).replace('\\', '/')
            if (norm.isEmpty() || norm == "/") return Result.failure(IllegalArgumentException("Path is empty. Start with an authorized folder, e.g. /Documents/file.txt"))
            val segs = norm.split('/').filter { it.isNotEmpty() }
            for (s in segs) {
                if (s == "." || s == "..") return Result.failure(IllegalArgumentException("Path may not contain '.' or '..' segments."))
                if (s.length > 255) return Result.failure(IllegalArgumentException("Path segment too long."))
                if (s.any { it.code < 0x20 }) return Result.failure(IllegalArgumentException("Path contains control characters."))
            }
            if (segs.size > 64) return Result.failure(IllegalArgumentException("Path too deep."))
            return Result.success(AgentPath(segs))
        }

        fun of(vararg segs: String) = AgentPath(segs.toList())

        /** Validate a new file/folder name the agent wants to create. */
        fun validName(name: String): Result<String> {
            val n = Normalizer.normalize(name.trim(), Normalizer.Form.NFC)
            return when {
                n.isEmpty() -> Result.failure(IllegalArgumentException("Name is empty."))
                n == "." || n == ".." -> Result.failure(IllegalArgumentException("Invalid name."))
                n.contains('/') -> Result.failure(IllegalArgumentException("Name may not contain '/'."))
                forbidden.containsMatchIn(n) -> Result.failure(IllegalArgumentException("Name contains a forbidden character (\" * : < > ? | \\)."))
                n.any { Character.getType(it) == Character.FORMAT.toInt() || it.isISOControl() } ->
                    Result.failure(IllegalArgumentException("Name contains invisible or control characters."))
                n.length > 255 -> Result.failure(IllegalArgumentException("Name too long."))
                n.endsWith(".") || n.endsWith(" ") -> Result.failure(IllegalArgumentException("Name may not end with '.' or space."))
                else -> Result.success(n)
            }
        }
    }
}
