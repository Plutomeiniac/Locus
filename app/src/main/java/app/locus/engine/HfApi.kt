package app.locus.engine

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class HfRepo(val id: String, val downloads: Long, val likes: Long)
data class HfFile(val repo: String, val path: String, val size: Long, val sha256: String?)

/**
 * Read-only Hugging Face Hub client. It only performs anonymous GET requests to Hugging Face hosts and never sends
 * user files, prompts or identifiers.
 */
object HfApi {
    private val json = Json { ignoreUnknownKeys = true }
    private const val BASE = "https://huggingface.co"

    /** Hosts the downloader may talk to (the Hub redirects large files to its CDN / Xet storage). */
    fun isAllowedHost(host: String?): Boolean {
        val h = host?.lowercase() ?: return false
        return h == "huggingface.co" || h.endsWith(".huggingface.co") || h == "hf.co" || h.endsWith(".hf.co")
    }

    fun validRepo(repo: String) = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,95}/[A-Za-z0-9][A-Za-z0-9._-]{0,95}$").matches(repo)
    fun validFile(path: String) = path.endsWith(".gguf", true) && !path.contains("..") && Regex("^[A-Za-z0-9._/ +-]{1,255}$").matches(path)

    fun search(query: String, limit: Int = 30): List<HfRepo> {
        val q = URLEncoder.encode(query.trim().take(100), "UTF-8")
        val arr = json.parseToJsonElement(get("$BASE/api/models?search=$q&filter=gguf&sort=downloads&direction=-1&limit=$limit")) as JsonArray
        return arr.mapNotNull { e ->
            val o = e.jsonObject
            val id = (o["id"] ?: o["modelId"])?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            HfRepo(id, o["downloads"]?.jsonPrimitive?.longOrNull ?: 0, o["likes"]?.jsonPrimitive?.longOrNull ?: 0)
        }
    }

    fun ggufFiles(repo: String): List<HfFile> {
        require(validRepo(repo)) { "Invalid repository id" }
        val arr = json.parseToJsonElement(get("$BASE/api/models/$repo/tree/main")) as JsonArray
        return arr.mapNotNull { e ->
            val o = e.jsonObject
            val path = o["path"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            if (!path.endsWith(".gguf", true) || path.contains("mmproj", true)) return@mapNotNull null
            val lfs = o["lfs"] as? JsonObject
            HfFile(repo, path, lfs?.get("size")?.jsonPrimitive?.longOrNull ?: o["size"]?.jsonPrimitive?.longOrNull ?: -1,
                lfs?.get("oid")?.jsonPrimitive?.contentOrNull?.takeIf { it.length == 64 })
        }.sortedBy { it.size }
    }

    fun fileInfo(repo: String, path: String): HfFile? = ggufFiles(repo).firstOrNull { it.path == path }

    fun downloadUrl(repo: String, path: String) = "$BASE/$repo/resolve/main/${path.split('/').joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }}"

    private fun get(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000; c.readTimeout = 30_000
        c.setRequestProperty("User-Agent", "Locus-Android")
        c.setRequestProperty("Accept", "application/json")
        try {
            if (c.responseCode != 200) throw java.io.IOException("Hugging Face returned HTTP ${c.responseCode}")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally { c.disconnect() }
    }
}
