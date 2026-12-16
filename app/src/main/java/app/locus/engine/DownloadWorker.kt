package app.locus.engine

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.locus.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** Resumable, integrity-checked model download from Hugging Face. */
class DownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val repo = inputData.getString(REPO) ?: return@withContext Result.failure()
        val path = inputData.getString(PATH) ?: return@withContext Result.failure()
        if (!HfApi.validRepo(repo) || !HfApi.validFile(path)) return@withContext Result.failure(workDataOf(ERROR to "Invalid model reference"))
        var size = inputData.getLong(SIZE, -1)
        var sha = inputData.getString(SHA)
        val store = (applicationContext as app.locus.LocusApp).models
        val name = path.substringAfterLast('/')
        val target = File(store.dir, name)
        if (target.exists()) return@withContext Result.success()
        val part = File(store.dir, "$name.part")

        if (sha == null || size <= 0) runCatching { HfApi.fileInfo(repo, path) }.getOrNull()?.let { sha = sha ?: it.sha256; if (size <= 0) size = it.size }
        // Integrity is mandatory: the file is parsed by native code, so unverifiable downloads are refused.
        if (sha == null) return@withContext if (runAttemptCount < 3) Result.retry()
            else Result.failure(workDataOf(ERROR to "Could not get the checksum from Hugging Face, so the file cannot be verified."))
        if (size > 0 && size - part.length() + 200L * 1024 * 1024 > store.freeBytes())
            return@withContext Result.failure(workDataOf(ERROR to "Not enough free storage (${size / 1_048_576} MB needed)."))

        setForeground(foreground(name, 0, size))
        try {
            fetch(HfApi.downloadUrl(repo, path), part, size, name)
        } catch (e: IOException) {
            return@withContext if (runAttemptCount < 5) Result.retry() else Result.failure(workDataOf(ERROR to (e.message ?: "Network error")))
        }

        if (size > 0 && part.length() != size) { part.delete(); return@withContext Result.failure(workDataOf(ERROR to "Size mismatch; download discarded.")) }
        part.inputStream().use { if (!ModelStore.isGguf(it)) { part.delete(); return@withContext Result.failure(workDataOf(ERROR to "Downloaded file is not GGUF.")) } }
        sha!!.let { expected ->
            setProgress(workDataOf(PROGRESS to 1f, PHASE to "verifying"))
            val actual = sha256(part)
            if (!actual.equals(expected, true)) { part.delete(); return@withContext Result.failure(workDataOf(ERROR to "Checksum mismatch; download discarded.")) }
        }
        if (!part.renameTo(target)) return@withContext Result.failure(workDataOf(ERROR to "Could not finalize file."))
        store.refresh()
        Result.success(workDataOf(PATH to path))
    }

    private suspend fun fetch(startUrl: String, part: File, size: Long, name: String) {
        var url = URL(startUrl)
        var conn: HttpURLConnection
        var hops = 0
        while (true) {
            if (url.protocol != "https" || !HfApi.isAllowedHost(url.host)) throw IOException("Blocked download host ${url.host}")
            conn = url.openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 20_000; conn.readTimeout = 60_000
            conn.setRequestProperty("User-Agent", "Locus-Android")
            if (part.length() > 0) conn.setRequestProperty("Range", "bytes=${part.length()}-")
            val code = conn.responseCode
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location") ?: throw IOException("Redirect without location")
                conn.disconnect()
                url = URL(url, loc)
                if (++hops > 6) throw IOException("Too many redirects")
                continue
            }
            if (code == 416 && size > 0 && part.length() == size) { conn.disconnect(); return }
            if (code != 200 && code != 206) { conn.disconnect(); throw IOException("HTTP $code") }
            break
        }
        val append = conn.responseCode == 206
        if (append) {
            // The server must resume exactly where our partial file ends, otherwise start over.
            val start = conn.getHeaderField("Content-Range")?.removePrefix("bytes ")?.substringBefore('-')?.trim()?.toLongOrNull()
            if (start != part.length()) { conn.disconnect(); part.delete(); throw IOException("Resume offset mismatch; restarting download") }
        } else part.delete()
        conn.inputStream.use { input ->
            FileOutputStream(part, append).use { out ->
                val buf = ByteArray(1 shl 20)
                var done = part.length()
                var lastReport = 0L
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val r = input.read(buf); if (r < 0) break
                    out.write(buf, 0, r); done += r
                    val now = System.currentTimeMillis()
                    if (now - lastReport > 700) {
                        lastReport = now
                        val pct = if (size > 0) done.toFloat() / size else 0f
                        setProgress(workDataOf(PROGRESS to pct, DONE to done, SIZE to size, PHASE to "downloading"))
                        setForeground(foreground(name, done, size))
                    }
                }
            }
        }
        conn.disconnect()
    }

    private suspend fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { i ->
            val buf = ByteArray(1 shl 20)
            while (true) { currentCoroutineContext().ensureActive(); val r = i.read(buf); if (r < 0) break; md.update(buf, 0, r) }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun foreground(name: String, done: Long, size: Long): ForegroundInfo {
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel(CHANNEL, "Model downloads", NotificationManager.IMPORTANCE_LOW))
        val pct = if (size > 0) (done * 100 / size).toInt() else 0
        val n = NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_locus)
            .setContentTitle("Downloading $name")
            .setContentText(if (size > 0) "${done / 1_048_576} / ${size / 1_048_576} MB" else "Starting…")
            .setProgress(100, pct, size <= 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(name.hashCode(), n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else ForegroundInfo(name.hashCode(), n)
    }

    companion object {
        const val REPO = "repo"; const val PATH = "path"; const val SIZE = "size"; const val SHA = "sha"
        const val PROGRESS = "progress"; const val DONE = "done"; const val PHASE = "phase"; const val ERROR = "error"
        private const val CHANNEL = "downloads"
    }
}
