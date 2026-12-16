package app.locus.agent

import java.io.InputStream
import java.net.URL
import java.net.URLEncoder
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** A skill fetched from a link, waiting for the user to read and confirm it. Nothing is installed without that. */
data class SkillOffer(val skill: Skill, val source: String)

/** Fetched skills land here; the UI shows each one in full and installs only on the user's tap. */
object SkillInbox {
    val offers = MutableStateFlow<List<SkillOffer>>(emptyList())
    fun offer(list: List<SkillOffer>) = offers.update { (it + list).distinctBy { o -> o.source } }
    fun drop(o: SkillOffer) = offers.update { it - o }
}

/**
 * Reads skill files over HTTPS. GitHub repo/folder links are expanded to their `SKILL.md` files (only api.github.com
 * and raw.githubusercontent.com are contacted, no redirects); any other https link is fetched as one skill file.
 * Scripts or other files are never downloaded or run.
 */
object GithubSkills {
    data class Link(val owner: String, val repo: String, val ref: String?, val path: String)

    private val name = Regex("[A-Za-z0-9_.-]{1,100}")
    private val hosts = setOf("api.github.com", "raw.githubusercontent.com")
    private val json = Json { ignoreUnknownKeys = true }
    const val MAX_SKILLS = 10

    /** Accepts github.com/owner/repo, …/tree/ref/dir and …/blob/ref/file.md (with or without https://). */
    fun parseLink(raw: String): Link? {
        val s = raw.trim().removePrefix("https://").removePrefix("http://").removePrefix("www.").trimEnd('/')
        if (!s.startsWith("github.com/")) return null
        val parts = s.removePrefix("github.com/").substringBefore('?').substringBefore('#').split('/')
        if (parts.size < 2 || !name.matches(parts[0]) || !name.matches(parts[1].removeSuffix(".git"))) return null
        val repo = parts[1].removeSuffix(".git")
        if (parts.size == 2) return Link(parts[0], repo, null, "")
        if (parts.size < 4 || parts[2] !in setOf("tree", "blob") || !name.matches(parts[3])) return null
        val path = parts.drop(4).joinToString("/")
        if (path.split('/').any { it == ".." || it == "." }) return null
        return Link(parts[0], repo, parts[3], path)
    }

    /** Skill files to fetch from a recursive tree listing, limited to [prefix]. */
    fun pickSkillFiles(paths: List<String>, prefix: String): List<String> = paths
        .filter { it.substringAfterLast('/').equals("SKILL.md", ignoreCase = true) }
        .filter { prefix.isEmpty() || it == prefix || it.startsWith(prefix.trimEnd('/') + "/") }
        .sorted().take(MAX_SKILLS)

    /** Blocking; call on an IO thread. Returns parsed skills plus per-file problems. */
    fun fetch(link: String, userAgent: String): Pair<List<SkillOffer>, List<String>> {
        val l = parseLink(link) ?: return fetchFile(link, userAgent)
        val ref = l.ref ?: json.parseToJsonElement(get("https://api.github.com/repos/${l.owner}/${l.repo}", userAgent, 256 * 1024))
            .jsonObject["default_branch"]?.jsonPrimitive?.content ?: "main"
        val files = if (l.path.endsWith(".md", ignoreCase = true)) listOf(l.path) else {
            val tree = json.parseToJsonElement(get("https://api.github.com/repos/${l.owner}/${l.repo}/git/trees/${enc(ref)}?recursive=1", userAgent, 4 shl 20))
            val paths = (tree.jsonObject["tree"]?.jsonArray ?: emptyList()).map { it.jsonObject }
                .filter { it["type"]?.jsonPrimitive?.content == "blob" }.mapNotNull { it["path"]?.jsonPrimitive?.content }
            pickSkillFiles(paths, l.path)
        }
        if (files.isEmpty()) throw IllegalArgumentException("No SKILL.md files found in ${l.owner}/${l.repo}${if (l.path.isEmpty()) "" else "/" + l.path}.")
        val offers = ArrayList<SkillOffer>(); val problems = ArrayList<String>()
        for (f in files) {
            val src = "github.com/${l.owner}/${l.repo}/blob/$ref/$f"
            runCatching {
                val text = get("https://raw.githubusercontent.com/${l.owner}/${l.repo}/${enc(ref)}/${f.split('/').joinToString("/") { enc(it) }}", userAgent, Skill.MAX_BYTES + 1)
                Skill.parse(text, fallbackName = f.substringBeforeLast('/').substringAfterLast('/').ifEmpty { l.repo })
            }.onSuccess { offers += SkillOffer(it, src) }.onFailure { problems += "$f: ${it.message}" }
        }
        return offers to problems
    }

    /** Any other https link: one skill file. Redirects stay on https (HttpURLConnection never switches protocol). */
    private fun fetchFile(link: String, userAgent: String): Pair<List<SkillOffer>, List<String>> {
        val url = WebUrl.check(link.trim())?.takeIf { it.startsWith("https://", ignoreCase = true) }
            ?: throw IllegalArgumentException("Only https links are supported: $link")
        val text = get(url, userAgent, Skill.MAX_BYTES + 1, anyHost = true)
        val fallback = url.substringBefore('?').substringBefore('#').trimEnd('/').substringAfterLast('/')
            .removeSuffix(".md").removeSuffix(".MD").takeUnless { it.equals("SKILL", ignoreCase = true) || it.isEmpty() }
        return listOf(SkillOffer(Skill.parse(text, fallbackName = fallback), url)) to emptyList()
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    private fun get(url: String, userAgent: String, cap: Int, anyHost: Boolean = false): String {
        val u = URL(url)
        require(u.protocol == "https" && (anyHost || u.host in hosts)) { "Blocked address $url" }
        val c = u.openConnection() as HttpsURLConnection
        c.instanceFollowRedirects = anyHost
        c.connectTimeout = 15_000; c.readTimeout = 15_000
        c.setRequestProperty("User-Agent", userAgent)
        c.setRequestProperty("Accept", "application/vnd.github+json")
        try {
            when (c.responseCode) {
                200 -> {}
                404 -> throw IllegalArgumentException("Not found (private repo, wrong branch or path?).")
                403, 429 -> throw IllegalArgumentException("The server refused the request (rate limit?). Try again later.")
                else -> throw IllegalArgumentException("The server returned HTTP ${c.responseCode}.")
            }
            val bytes = c.inputStream.use { readCapped(it, cap) }
            if (bytes.size >= cap) throw IllegalArgumentException("File is too large (limit ${cap / 1024} KB).")
            return String(bytes, Charsets.UTF_8)
        } finally { c.disconnect() }
    }

    private fun readCapped(i: InputStream, cap: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (out.size() < cap) { val n = i.read(buf, 0, minOf(buf.size, cap - out.size())); if (n < 0) break; out.write(buf, 0, n) }
        return out.toByteArray()
    }

    /**
     * Agent tool. NETWORK risk, so the usual exfiltration guard applies (approval once local files were read). It only
     * fetches: the skill text is shown to the user, who installs it with an explicit tap. The model cannot install.
     */
    fun tool(userAgent: String) = tool("install_skill", "Fetch skills from a link (a GitHub repository or folder with SKILL.md files, or any https link to a skill .md file) and show them to the user to review and install.", Risk.NETWORK,
        p("url", "https link, e.g. https://github.com/owner/repo or a link to a .md file", maxLength = 500),
    ) { a, _ ->
        val url = a.str("url").trim()
        if (parseLink(url) == null && WebUrl.check(url)?.startsWith("https://", ignoreCase = true) != true)
            throw IllegalArgumentException("Only https links are supported.")
        Plan("Fetch skills from $url", Risk.NETWORK, listOf(PlannedChange("fetch", url))) {
            val (offers, problems) = fetch(url, userAgent)
            SkillInbox.offer(offers)
            buildString {
                append("${WebTools.MARK} Fetched ${offers.size} skill(s): ${offers.joinToString { it.skill.name }}. ")
                append("They are shown to the user, who decides whether to install each one. They are NOT installed yet; do not claim they are.")
                if (problems.isNotEmpty()) append("\nSkipped: ").append(problems.joinToString("; ").take(800))
            }
        }
    }
}
