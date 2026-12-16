package app.locus.engine

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import kotlin.coroutines.coroutineContext

data class LocalModel(val file: File, val sizeBytes: Long, val catalog: CatalogModel?) {
    val id get() = file.name
    val title get() = catalog?.title ?: file.nameWithoutExtension
}

/**
 * Models live in app-specific storage (survives app updates, never bundled in the APK, removed on uninstall).
 * No other app can read them and no storage permission is needed.
 */
class ModelStore(private val context: Context) {
    val dir: File = (context.getExternalFilesDir("models") ?: File(context.filesDir, "models")).apply { mkdirs() }
    private val _models = MutableStateFlow(scan())
    val models = _models.asStateFlow()

    fun refresh() { _models.value = scan() }

    private fun scan(): List<LocalModel> = dir.listFiles { f -> f.isFile && f.name.endsWith(".gguf", true) }.orEmpty()
        .sortedBy { it.length() }
        .map { f -> LocalModel(f, f.length(), ModelCatalog.models.firstOrNull { it.file == f.name }) }

    fun file(id: String): File? = File(dir, id).takeIf { it.exists() && it.parentFile == dir }

    fun delete(m: LocalModel) { if (m.file.parentFile == dir) m.file.delete(); refresh() }

    fun freeBytes(): Long = dir.usableSpace

    /** Copies a user-picked .gguf (via the system file picker) into model storage after checking it really is GGUF. */
    suspend fun import(uri: Uri, onProgress: (Float) -> Unit): LocalModel {
        val target = copyIn(uri, dir, onProgress)
        refresh()
        return scan().first { it.file == target }
    }

    // ---- LoRA adapters: same storage rules as models, in their own folder ----

    val adapterDir: File = adapterDir(context)
    private val _adapters = MutableStateFlow(scanAdapters())
    val adapters = _adapters.asStateFlow()

    fun refreshAdapters() { _adapters.value = scanAdapters() }
    private fun scanAdapters() = adapterDir.listFiles { f -> f.isFile && f.name.endsWith(".gguf", true) }.orEmpty().sortedBy { it.name.lowercase() }

    /** Copies a picked adapter in; [check] must confirm llama.cpp accepts it for the loaded model, otherwise it is removed again. */
    suspend fun importAdapter(uri: Uri, check: suspend (File) -> Boolean): File {
        val f = copyIn(uri, adapterDir) {}
        val ok = try { check(f) } catch (e: Exception) { f.delete(); throw e }
        if (!ok) { f.delete(); throw EngineException("This adapter does not match the loaded model.") }
        refreshAdapters()
        return f
    }

    fun deleteAdapter(f: File) { if (f.parentFile == adapterDir) f.delete(); refreshAdapters() }

    private suspend fun copyIn(uri: Uri, dir: File, onProgress: (Float) -> Unit): File = withContext(Dispatchers.IO) {
        val cr = context.contentResolver
        var name = "imported.gguf"; var size = -1L
        cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) { name = c.getString(0) ?: name; if (!c.isNull(1)) size = c.getLong(1) }
        }
        name = name.replace(Regex("[^A-Za-z0-9._-]"), "_")
        if (!name.endsWith(".gguf", true)) throw EngineException("Only .gguf files can be imported.")
        cr.openInputStream(uri)?.use { if (!isGguf(it)) throw EngineException("$name is not a valid GGUF file.") } ?: throw EngineException("Cannot open file.")
        if (size > 0 && size + 200L * 1024 * 1024 > freeBytes()) throw EngineException("Not enough free storage to import ${size / 1_048_576} MB.")
        val target = File(dir, name)
        if (target.exists()) throw EngineException("A file named $name already exists.")
        val part = File(dir, "$name.part")
        try {
            cr.openInputStream(uri)!!.use { input ->
                part.outputStream().use { out ->
                    val buf = ByteArray(1 shl 20)
                    var done = 0L
                    while (true) {
                        coroutineContext.ensureActive()
                        val r = input.read(buf); if (r < 0) break
                        out.write(buf, 0, r); done += r
                        if (size > 0) onProgress(done.toFloat() / size)
                    }
                }
            }
            if (!part.renameTo(target)) throw EngineException("Could not finalize import.")
        } finally { part.delete() }
        target
    }

    // ---- Downloads (WorkManager so they survive the app being backgrounded) ----

    fun download(repo: String, path: String, size: Long, sha256: String?) {
        require(HfApi.validRepo(repo) && HfApi.validFile(path)) { "Invalid model reference" }
        val req = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setInputData(workDataOf(DownloadWorker.REPO to repo, DownloadWorker.PATH to path, DownloadWorker.SIZE to size, DownloadWorker.SHA to sha256))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).setRequiresStorageNotLow(true).build())
            .addTag(TAG)
            .addTag("file:" + path.substringAfterLast('/'))
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(workName(path), ExistingWorkPolicy.KEEP, req)
    }

    fun cancelDownload(path: String) {
        WorkManager.getInstance(context).cancelUniqueWork(workName(path))
        File(dir, path.substringAfterLast('/') + ".part").delete()
    }

    fun downloads(): Flow<List<WorkInfo>> = WorkManager.getInstance(context).getWorkInfosByTagFlow(TAG)

    companion object {
        const val TAG = "model-download"
        fun workName(path: String) = "dl:" + path.substringAfterLast('/')

        fun adapterDir(context: Context): File = (context.getExternalFilesDir("adapters") ?: File(context.filesDir, "adapters")).apply { mkdirs() }

        fun isGguf(input: InputStream): Boolean {
            val magic = ByteArray(4)
            return input.read(magic) == 4 && String(magic, Charsets.US_ASCII) == "GGUF"
        }
    }
}
