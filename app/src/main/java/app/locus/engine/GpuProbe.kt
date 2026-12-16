package app.locus.engine

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import kotlin.coroutines.resume

enum class GpuStatus { UNKNOWN, NOT_BUILT, NO_DRIVER, NO_DEVICE, CRASHED, AVAILABLE }

data class GpuProbeResult(val status: GpuStatus, val detail: String)

/**
 * Tests the OpenCL GPU backend in a separate, disposable process (:gpuprobe). If the vendor driver crashes,
 * only that process dies; the app records "crashed" and keeps using the CPU.
 */
object GpuProbe {
    private const val PREFS = "gpu_probe"

    private fun key(): String = "v2|" + Build.FINGERPRINT

    fun cached(context: Context): GpuProbeResult? {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (p.getString("key", null) != key()) return null
        return GpuProbeResult(runCatching { GpuStatus.valueOf(p.getString("status", "")!!) }.getOrDefault(GpuStatus.UNKNOWN), p.getString("detail", "") ?: "")
    }

    private fun save(context: Context, r: GpuProbeResult) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        .putString("key", key()).putString("status", r.status.name).putString("detail", r.detail).apply()

    suspend fun run(context: Context, force: Boolean = false): GpuProbeResult {
        if (!force) cached(context)?.let { return it }
        val lib = File(context.applicationInfo.nativeLibraryDir, "libggml-opencl.so")
        if (!lib.exists()) return GpuProbeResult(GpuStatus.NOT_BUILT, "This build has no GPU backend.").also { save(context, it) }
        // Record a crash pessimistically first: if the probe takes the device down with it, we never try again automatically.
        save(context, GpuProbeResult(GpuStatus.CRASHED, "The previous GPU test did not finish."))
        val r = withTimeoutOrNull(30_000) { probe(context) } ?: GpuProbeResult(GpuStatus.CRASHED, "GPU test timed out.")
        save(context, r)
        return r
    }

    private suspend fun probe(context: Context): GpuProbeResult = suspendCancellableCoroutine { cont ->
        val thread = HandlerThread("gpu-probe-reply").apply { start() }
        var done = false
        lateinit var conn: ServiceConnection
        fun finish(r: GpuProbeResult) {
            if (done) return
            done = true
            runCatching { context.unbindService(conn) }
            thread.quitSafely()
            if (cont.isActive) cont.resume(r)
        }
        val reply = Messenger(Handler(thread.looper) { msg ->
            val ok = msg.data.getBoolean("ok")
            val devices = msg.data.getString("devices").orEmpty()
            val gpuLines = devices.lines().filter { it.startsWith("GPU") || it.startsWith("IGPU") }
            finish(when {
                !ok -> GpuProbeResult(GpuStatus.NO_DRIVER, msg.data.getString("error") ?: "OpenCL driver not available.")
                gpuLines.isEmpty() -> GpuProbeResult(GpuStatus.NO_DEVICE, "OpenCL loaded but reported no usable GPU.")
                else -> GpuProbeResult(GpuStatus.AVAILABLE, gpuLines.joinToString("; ") { it.split('\t').drop(1).take(2).joinToString(" ") })
            })
            true
        })
        conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder) {
                service.linkToDeath({ finish(GpuProbeResult(GpuStatus.CRASHED, "The GPU driver crashed during the test.")) }, 0)
                Messenger(service).send(Message.obtain(null, 1).apply { replyTo = reply })
            }
            override fun onServiceDisconnected(name: ComponentName?) = finish(GpuProbeResult(GpuStatus.CRASHED, "The GPU driver crashed during the test."))
        }
        if (!context.bindService(Intent(context, GpuProbeService::class.java), conn, Context.BIND_AUTO_CREATE)) {
            finish(GpuProbeResult(GpuStatus.NO_DRIVER, "Could not start GPU test."))
        }
        cont.invokeOnCancellation { if (!done) { done = true; runCatching { context.unbindService(conn) }; thread.quitSafely() } }
    }
}

/** Runs in android:process=":gpuprobe". Loads the GPU backend, reports devices, then exits. */
class GpuProbeService : Service() {
    private val worker = HandlerThread("gpu-probe").apply { start() }
    private val messenger = Messenger(Handler(worker.looper) { msg ->
        val data = Bundle()
        try {
            val dir = applicationInfo.nativeLibraryDir
            val cpu = LlamaNative.init(dir)
            if (cpu.startsWith("error")) throw IllegalStateException(cpu)
            val ok = LlamaNative.loadGpuBackend("$dir/libggml-opencl.so")
            data.putBoolean("ok", ok)
            data.putString("devices", LlamaNative.devices())
            if (!ok) data.putString("error", "OpenCL driver not available on this device.")
        } catch (t: Throwable) {
            data.putBoolean("ok", false)
            data.putString("error", t.message ?: t.javaClass.simpleName)
        }
        runCatching { msg.replyTo?.send(Message.obtain().apply { this.data = data }) }
        // Leave no GPU driver state behind in this short-lived process.
        Handler(Looper.getMainLooper()).postDelayed({ Process.killProcess(Process.myPid()) }, 300)
        true
    })

    override fun onBind(intent: Intent?): IBinder = messenger.binder
}
