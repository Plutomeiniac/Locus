package app.locus.engine

/** A downloadable GGUF file on Hugging Face. Sizes are the published byte sizes; SHA-256 is fetched from the HF API at download time. */
data class CatalogModel(
    val id: String,
    val family: String,
    val title: String,
    val repo: String,
    val file: String,
    val bytes: Long,
    val paramsB: Double,
    val kvBytesPerToken: Int,
    val note: String,
)

enum class Fit { RECOMMENDED, OK, TIGHT, TOO_LARGE }

object ModelCatalog {
    val models = listOf(
        CatalogModel("qwen3-4b-2507-q4km", "Qwen 3", "Qwen3 4B Instruct 2507 · Q4_K_M", "unsloth/Qwen3-4B-Instruct-2507-GGUF", "Qwen3-4B-Instruct-2507-Q4_K_M.gguf", 2_497_281_120, 4.0, 147_456, "Recommended. Fast, no hidden reasoning, reliable tool calling."),
        CatalogModel("qwen3-4b-2507-q4_0", "Qwen 3", "Qwen3 4B Instruct 2507 · Q4_0", "unsloth/Qwen3-4B-Instruct-2507-GGUF", "Qwen3-4B-Instruct-2507-Q4_0.gguf", 2_375_773_280, 4.0, 147_456, "Q4_0 has the most optimized ARM CPU and Adreno GPU kernels."),
        CatalogModel("qwen3-4b-q4km", "Qwen 3", "Qwen3 4B (thinking) · Q4_K_M", "Qwen/Qwen3-4B-GGUF", "Qwen3-4B-Q4_K_M.gguf", 2_497_280_256, 4.0, 147_456, "Official Qwen build. Can reason step by step when Reasoning is on."),
        CatalogModel("qwen3-1.7b-q8", "Qwen 3", "Qwen3 1.7B · Q8_0", "Qwen/Qwen3-1.7B-GGUF", "Qwen3-1.7B-Q8_0.gguf", 1_834_426_016, 1.7, 114_688, "For phones with 6 GB RAM or less. Simpler tasks only."),
        CatalogModel("qwen3-8b-q4km", "Qwen 3", "Qwen3 8B · Q4_K_M", "Qwen/Qwen3-8B-GGUF", "Qwen3-8B-Q4_K_M.gguf", 5_027_783_488, 8.0, 147_456, "Stronger reasoning. Needs 12 GB+ RAM; slower and warmer."),
        CatalogModel("qwen3.5-4b-q4km", "Qwen 3.5", "Qwen 3.5 4B · Q4_K_M", "unsloth/Qwen3.5-4B-GGUF", "Qwen3.5-4B-Q4_K_M.gguf", 2_740_937_888, 4.0, 24_000, "Newer hybrid architecture. Optional alternative."),
        CatalogModel("qwen3.5-0.8b-q8", "Qwen 3.5", "Qwen 3.5 0.8B · Q8_0", "unsloth/Qwen3.5-0.8B-GGUF", "Qwen3.5-0.8B-Q8_0.gguf", 811_843_840, 0.8, 6_000, "Tiny and fast. Good for testing on any phone or emulator."),
    )

    fun byId(id: String) = models.firstOrNull { it.id == id }

    /** Estimated resident memory while running: weights + KV/recurrent state + compute buffers + runtime. */
    fun estimateBytes(fileBytes: Long, kvBytesPerToken: Int, ctx: Int): Long =
        fileBytes + kvBytesPerToken.toLong() * ctx + 350L * 1024 * 1024

    /**
     * Android keeps a large part of RAM for the system and other apps, so only ~45% is planned for the model.
     * This keeps the phone responsive and avoids the low-memory killer closing other apps.
     */
    fun fit(totalRam: Long, required: Long): Fit {
        val budget = totalRam * 0.45
        return when {
            required > totalRam * 0.65 -> Fit.TOO_LARGE
            required > budget -> Fit.TIGHT
            required > budget * 0.6 -> Fit.OK
            else -> Fit.RECOMMENDED
        }
    }

    /** The single model to suggest on first launch. */
    fun recommend(totalRam: Long, ctx: Int = 8192): CatalogModel {
        val gb = totalRam / 1_073_741_824.0
        val preferred = when {
            gb >= 7 -> "qwen3-4b-2507-q4km"
            gb >= 4.5 -> "qwen3-1.7b-q8"
            else -> "qwen3.5-0.8b-q8"
        }
        val m = byId(preferred)!!
        return if (fit(totalRam, estimateBytes(m.bytes, m.kvBytesPerToken, ctx)) == Fit.TOO_LARGE) byId("qwen3.5-0.8b-q8")!! else m
    }

    /** Context length that comfortably fits next to the model. */
    fun recommendContext(totalRam: Long, fileBytes: Long, kvBytesPerToken: Int): Int {
        for (ctx in intArrayOf(16384, 12288, 8192, 6144, 4096, 2048)) {
            if (fit(totalRam, estimateBytes(fileBytes, kvBytesPerToken, ctx)) <= Fit.OK) return ctx
        }
        return 2048
    }
}
