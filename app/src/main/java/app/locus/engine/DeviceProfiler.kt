package app.locus.engine

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES20
import android.os.BatteryManager
import android.os.Build
import android.os.Debug
import android.os.PowerManager
import android.os.StatFs
import java.io.File

enum class SocVendor { QUALCOMM, MEDIATEK, SAMSUNG, GOOGLE, OTHER }

data class DeviceProfile(
    val manufacturer: String,
    val model: String,
    val socVendor: SocVendor,
    val socName: String,
    val abi: String,
    val cores: Int,
    val perfCores: Int,
    val maxFreqsMHz: List<Int>,
    val cpuFeatures: Set<String>,
    val totalRamBytes: Long,
    val gpuRenderer: String,
    val gpuVendor: String,
    val sdk: Int,
) {
    val isArm64 get() = abi == "arm64-v8a"
    val isAdreno get() = gpuRenderer.contains("Adreno", ignoreCase = true)
    val totalRamGb get() = totalRamBytes / 1_073_741_824.0
    /** Default thread count: performance cores only, which is faster and cooler than using every core. */
    val recommendedThreads get() = perfCores.coerceIn(2, 8)
}

data class LiveStats(
    val availRamBytes: Long,
    val lowMemory: Boolean,
    val appNativeHeapBytes: Long,
    val appPssBytes: Long,
    val thermalStatus: Int,
    val thermalHeadroom: Float?,
    val batteryTempC: Float?,
    val batteryPct: Int?,
    val charging: Boolean,
    val freeStorageBytes: Long,
)

object DeviceProfiler {
    @Volatile private var cached: DeviceProfile? = null

    fun profile(context: Context): DeviceProfile = cached ?: build(context).also { cached = it }

    private fun build(context: Context): DeviceProfile {
        val am = context.getSystemService(ActivityManager::class.java)
        val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val socMfr = if (Build.VERSION.SDK_INT >= 31) Build.SOC_MANUFACTURER else ""
        val socModel = if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL else ""
        val hw = Build.HARDWARE.lowercase()
        val (renderer, glVendor) = glInfo()
        val vendor = when {
            socMfr.contains("qti", true) || socMfr.contains("qualcomm", true) || hw.startsWith("qcom") || renderer.contains("Adreno") -> SocVendor.QUALCOMM
            socMfr.contains("mediatek", true) || hw.startsWith("mt") || socModel.startsWith("MT", true) -> SocVendor.MEDIATEK
            socMfr.contains("samsung", true) || hw.contains("exynos") || hw.startsWith("s5e") -> SocVendor.SAMSUNG
            socMfr.contains("google", true) || hw.contains("gs") && Build.MANUFACTURER.equals("Google", true) -> SocVendor.GOOGLE
            else -> SocVendor.OTHER
        }
        val freqs = (0 until Runtime.getRuntime().availableProcessors()).map { cpu ->
            runCatching { File("/sys/devices/system/cpu/cpu$cpu/cpufreq/cpuinfo_max_freq").readText().trim().toInt() / 1000 }.getOrDefault(0)
        }
        // Big cores = within 70% of the fastest core. Counting only "faster than the slowest" fails on all-big-core
        // chips (Snapdragon 8 Elite: 6 x 3.6 GHz + 2 x 4.6 GHz) and would pick 2 threads instead of 6+.
        val maxF = freqs.maxOrNull() ?: 0
        val perf = if (maxF == 0) (freqs.size / 2).coerceAtLeast(2) else freqs.count { it >= maxF * 0.7 }
        val features = runCatching {
            File("/proc/cpuinfo").readLines().firstOrNull { it.startsWith("Features") }?.substringAfter(':')?.trim()?.split(' ')?.toSet()
        }.getOrNull() ?: emptySet()
        return DeviceProfile(
            manufacturer = Build.MANUFACTURER.replaceFirstChar { it.uppercase() },
            model = Build.MODEL,
            socVendor = vendor,
            socName = listOf(socMfr, socModel).filter { it.isNotBlank() }.joinToString(" ").ifBlank { Build.HARDWARE },
            abi = Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown",
            cores = freqs.size,
            perfCores = perf,
            maxFreqsMHz = freqs,
            cpuFeatures = features,
            totalRamBytes = mi.totalMem,
            gpuRenderer = renderer,
            gpuVendor = glVendor,
            sdk = Build.VERSION.SDK_INT,
        )
    }

    /** Reads GL_RENDERER from a throwaway 1x1 pbuffer context. Never throws. */
    private fun glInfo(): Pair<String, String> = runCatching {
        val dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val ver = IntArray(2)
        EGL14.eglInitialize(dpy, ver, 0, ver, 1)
        val cfgs = arrayOfNulls<EGLConfig>(1)
        val n = IntArray(1)
        EGL14.eglChooseConfig(dpy, intArrayOf(EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE), 0, cfgs, 0, 1, n, 0)
        val ctx = EGL14.eglCreateContext(dpy, cfgs[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        val surf = EGL14.eglCreatePbufferSurface(dpy, cfgs[0], intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        EGL14.eglMakeCurrent(dpy, surf, surf, ctx)
        val r = (GLES20.glGetString(GLES20.GL_RENDERER) ?: "unknown") to (GLES20.glGetString(GLES20.GL_VENDOR) ?: "unknown")
        EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        EGL14.eglDestroySurface(dpy, surf); EGL14.eglDestroyContext(dpy, ctx); EGL14.eglTerminate(dpy)
        r
    }.getOrDefault("unknown" to "unknown")

    fun live(context: Context, storageDir: File): LiveStats {
        val am = context.getSystemService(ActivityManager::class.java)
        val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val pm = context.getSystemService(PowerManager::class.java)
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val temp = battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)?.takeIf { it != Int.MIN_VALUE }?.div(10f)
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val plugged = (battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        val pss = runCatching { am.getProcessMemoryInfo(intArrayOf(android.os.Process.myPid()))[0].totalPss * 1024L }.getOrDefault(0L)
        return LiveStats(
            availRamBytes = mi.availMem,
            lowMemory = mi.lowMemory,
            appNativeHeapBytes = Debug.getNativeHeapAllocatedSize(),
            appPssBytes = pss,
            thermalStatus = pm.currentThermalStatus,
            thermalHeadroom = if (Build.VERSION.SDK_INT >= 30) pm.getThermalHeadroom(10).takeIf { !it.isNaN() } else null,
            batteryTempC = temp,
            batteryPct = if (level >= 0 && scale > 0) level * 100 / scale else null,
            charging = plugged,
            freeStorageBytes = runCatching { StatFs(storageDir.path).availableBytes }.getOrDefault(0L),
        )
    }

    fun thermalLabel(status: Int) = when (status) {
        PowerManager.THERMAL_STATUS_NONE -> "Normal"
        PowerManager.THERMAL_STATUS_LIGHT -> "Light"
        PowerManager.THERMAL_STATUS_MODERATE -> "Moderate"
        PowerManager.THERMAL_STATUS_SEVERE -> "Severe"
        PowerManager.THERMAL_STATUS_CRITICAL -> "Critical"
        PowerManager.THERMAL_STATUS_EMERGENCY -> "Emergency"
        PowerManager.THERMAL_STATUS_SHUTDOWN -> "Shutdown"
        else -> "Unknown"
    }
}
