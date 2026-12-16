package app.locus.agent

import app.locus.storage.FsException
import java.io.File

/**
 * A skill is a small user-trusted Markdown file: "# <name>", "description: <one line>", then instructions.
 * Skills are only text the model reads; they cannot grant permissions (approvals are enforced in [AgentLoop]).
 */
data class Skill(val name: String, val description: String, val body: String, val enabled: Boolean = false) {
    val slug get() = slugOf(name)
    fun toMarkdown() = "# $name\ndescription: $description\n\n$body\n"

    companion object {
        const val MAX_BYTES = 16 * 1024

        fun slugOf(name: String) = name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(40).ifEmpty { "skill" }

        /**
         * Parses a skill; throws [IllegalArgumentException] with a user-readable message. Two formats:
         * Locus ("# name" then "description: ...") and the common SKILL.md form with YAML front matter
         * ("---", "name:", "description:", "---"). [fallbackName] is used when front matter has no name.
         */
        fun parse(text: String, fallbackName: String? = null): Skill {
            require(text.toByteArray().size <= MAX_BYTES) { "Skill is larger than ${MAX_BYTES / 1024} KB." }
            val lines = text.removePrefix("\uFEFF").replace("\r\n", "\n").lines().dropWhile { it.isBlank() }
            if (lines.firstOrNull()?.trim() == "---") return parseFrontMatter(lines, fallbackName)
            val head = lines.firstOrNull()?.trim().orEmpty()
            require(head.startsWith("# ")) { "The first line must be \"# <skill name>\"." }
            val name = head.removePrefix("# ").trim()
            val rest = lines.drop(1).dropWhile { it.isBlank() }
            val descLine = rest.firstOrNull()?.trim().orEmpty()
            require(descLine.startsWith("description:", ignoreCase = true)) { "The second line must be \"description: <one line>\"." }
            return checked(name, descLine.substring("description:".length).trim(), rest.drop(1).joinToString("\n").trim())
        }

        private fun parseFrontMatter(lines: List<String>, fallbackName: String?): Skill {
            val end = lines.drop(1).indexOfFirst { it.trim() == "---" }
            require(end >= 0) { "Front matter is not closed with \"---\"." }
            val meta = HashMap<String, String>()
            var key: String? = null
            for (l in lines.subList(1, end + 1)) {
                val m = Regex("^([A-Za-z_-]+):\\s*(.*)$").find(l)
                if (m != null && !l.startsWith(" ")) { key = m.groupValues[1].lowercase(); meta[key] = m.groupValues[2].trim() }
                else if (key != null && l.isNotBlank()) meta[key] = (meta[key].orEmpty() + " " + l.trim()).trim()   // folded continuation
            }
            fun clean(v: String?) = v.orEmpty().removePrefix(">").removePrefix("|").trim().removeSurrounding("\"").removeSurrounding("'").trim()
            val name = clean(meta["name"]).ifEmpty { fallbackName.orEmpty() }
            return checked(name, clean(meta["description"]).take(200), lines.drop(end + 2).joinToString("\n").trim())
        }

        private fun checked(name: String, description: String, body: String): Skill {
            require(name.isNotEmpty() && name.length <= 60) { "The skill name must be 1-60 characters." }
            require(description.isNotEmpty() && description.length <= 200) { "The description must be 1-200 characters." }
            require(body.isNotEmpty()) { "The skill has no instructions." }
            return Skill(name, description, body)
        }

        /** Shipped disabled; the user turns them on in Skills. */
        val builtIns = listOf(
            Skill("Organize downloads", "Sort the Downloads folder into subfolders by file type",
                "1. Find the authorized folder that holds downloads (list_authorized_folders).\n" +
                    "2. Call list_directory on it and tell the user how many files of each type you found.\n" +
                    "3. Ask the user to confirm before moving anything.\n" +
                    "4. If they agree, call organize_folder with by=\"type\". The app shows the full preview for approval.\n" +
                    "5. Report which folders were created."),
            Skill("Weekly file report", "Write a Markdown report of what changed in a folder this week",
                "1. Ask which folder if the user did not say.\n" +
                    "2. Call search_files on it with modified_after set to 7 days before today.\n" +
                    "3. Group the files by type and list the largest ones.\n" +
                    "4. Call generate_report with a short title and the summary, saved inside that folder as Weekly report <date>.md.\n" +
                    "5. Tell the user where the report was saved."),
        )
    }
}

/** Skills live in app-private storage: <dir>/<slug>.md when enabled, <slug>.md.off when disabled. */
class SkillStore(private val dir: File) {
    init {
        dir.mkdirs()
        val seeded = File(dir, ".seeded")
        if (!seeded.exists()) {
            Skill.builtIns.forEach { File(dir, "${it.slug}.md.off").writeText(it.toMarkdown()) }
            seeded.writeText("1")
        }
    }

    fun all(): List<Skill> = dir.listFiles().orEmpty()
        .filter { it.isFile && (it.name.endsWith(".md") || it.name.endsWith(".md.off")) }
        .mapNotNull { f -> runCatching { Skill.parse(f.readText()).copy(enabled = f.name.endsWith(".md")) }.getOrNull() }
        .sortedBy { it.name.lowercase() }

    fun enabled(): List<Skill> = all().filter { it.enabled }

    private fun on(slug: String) = File(dir, "$slug.md")
    private fun off(slug: String) = File(dir, "$slug.md.off")

    /** Adds a new skill (enabled). Refuses to replace an existing one with the same name. */
    fun add(s: Skill) {
        if (on(s.slug).exists() || off(s.slug).exists()) throw FsException("A skill named \"${s.name}\" already exists.")
        on(s.slug).writeText(Skill.parse(s.toMarkdown()).toMarkdown())
    }

    fun setEnabled(s: Skill, enabled: Boolean) {
        val (from, to) = if (enabled) off(s.slug) to on(s.slug) else on(s.slug) to off(s.slug)
        if (from.exists()) from.renameTo(to)
    }

    fun delete(s: Skill) { on(s.slug).delete(); off(s.slug).delete() }
}

/** Returns a skill's instructions. Only offered when at least one skill is enabled, so it costs no prompt tokens otherwise. */
fun useSkillTool(enabled: List<Skill>) = tool("use_skill", "Get the instructions of a skill listed under Skills.", Risk.INTERNAL,
    p("name", "Skill name", maxLength = 100),
) { a, _ ->
    val q = a.str("name").trim()
    val s = enabled.firstOrNull { it.name.equals(q, ignoreCase = true) || it.slug == Skill.slugOf(q) }
        ?: throw FsException("Unknown skill '$q'. Available: ${enabled.joinToString { it.name }}")
    // INTERNAL: no approval, and the tools the skill leads to still go through the normal approval checks.
    Plan("Use skill ${s.name}", Risk.INTERNAL) { "Skill \"${s.name}\" instructions:\n${Untrusted.neutralize(s.body)}" }
}
