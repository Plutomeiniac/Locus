package app.locus.engine

import android.content.Context
import android.os.PowerManager
import android.util.Log
import app.locus.agent.Generator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.util.concurrent.Executors
import kotlin.coroutines.coroutineContext

data class LoadedModel(
    val file: File,
    val name: String,
    val arch: String,
    val chatTemplate: String,
    val sizeBytes: Long,
    val params: Long,
    val ctxTrain: Int,
    val ctx: Int,
    val threads: Int,
    val gpuLayers: Int,
    val loadMs: Long,
    /** Active LoRA adapters as "name x scale"; a change re-emits Ready, which re-warms the prompt cache. */
    val adapters: List<String> = emptyList(),
)

data class GenStats(val promptTokens: Int, val reused: Int, val genTokens: Int, val promptMs: Long, val genMs: Long, val stop: String) {
    val promptTps get() = if (promptMs > 0) (promptTokens - reused) * 1000.0 / promptMs else 0.0
    val genTps get() = if (genMs > 0) genTokens * 1000.0 / genMs else 0.0
}

sealed interface EngineState {
    data object Empty : EngineState
    data class Loading(val name: String) : EngineState
    data class Ready(val model: LoadedModel) : EngineState
    data class Failed(val message: String) : EngineState
}

class EngineException(message: String) : Exception(message)

/**
 * Owns the llama.cpp model and context. Every native call runs on one dedicated thread, so the model can never be
 * freed while a generation is using it.
 */
class LlamaEngine(private val context: Context, private val settings: SettingsRepo) : Generator {
    private val dispatcher = Executors.newSingleThreadExecutor { r -> Thread(r, "llama-engine") }.asCoroutineDispatcher()
    private val lock = Mutex()
    private var model = 0L
    // Read from other threads by cancelNow(); writes and native free happen under sessionLock.
    @Volatile private var session = 0L
    private val sessionLock = Any()
    // Active LoRA adapters: file path -> (handle, scale). Only touched on the engine thread under [lock].
    private var loras: Map<String, Pair<Long, Float>> = emptyMap()

    private val _state = MutableStateFlow<EngineState>(EngineState.Empty)
    val state: StateFlow<EngineState> = _state.asStateFlow()
    private val _stats = MutableStateFlow<GenStats?>(null)
    val stats: StateFlow<GenStats?> = _stats.asStateFlow()
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    var cpuVariant: String = ""; private set
    var gpuBackendLoaded = false; private set
    val nativeLibDir: String get() = context.applicationInfo.nativeLibraryDir

    val loaded: LoadedModel? get() = (_state.value as? EngineState.Ready)?.model

    suspend fun ensureInit(): String = withContext(dispatcher) {
        if (cpuVariant.isEmpty()) {
            val r = LlamaNative.init(nativeLibDir)
            if (r.startsWith("error")) throw EngineException("This device's CPU is not supported: $r")
            cpuVariant = r
            Log.i(TAG, "CPU backend: $r")
        }
        cpuVariant
    }

    fun devices(): String = LlamaNative.devices()
    fun systemInfo(): String = LlamaNative.systemInfo()

    /** Only call after [GpuProbe] reported a working driver; a broken vendor driver can crash the process. */
    suspend fun enableGpuBackend(): Boolean = withContext(dispatcher) {
        ensureInit()
        if (!gpuBackendLoaded) gpuBackendLoaded = LlamaNative.loadGpuBackend("$nativeLibDir/libggml-opencl.so")
        gpuBackendLoaded
    }

    suspend fun load(file: File, s: AppSettings, useGpu: Boolean): LoadedModel = lock.withLock {
        withContext(dispatcher) {
            ensureInit()
            if (!file.exists()) throw EngineException("Model file is missing: ${file.name}")
            val prof = DeviceProfiler.profile(context)
            // Unknown models: assume a conservative KV cost; fit check still protects the device.
            val kv = ModelCatalog.models.firstOrNull { it.file == file.name }?.kvBytesPerToken ?: 64_000
            val need = ModelCatalog.estimateBytes(file.length(), kv, s.contextLength)
            if (ModelCatalog.fit(prof.totalRamBytes, need) == Fit.TOO_LARGE)
                throw EngineException("This model needs about ${need / 1_048_576} MB, too much for this phone's ${prof.totalRamBytes / 1_048_576} MB RAM. Pick a smaller model or a shorter context.")
            unloadLocked()
            _state.value = EngineState.Loading(file.nameWithoutExtension)
            val t0 = System.currentTimeMillis()
            val gpuLayers = if (useGpu && enableGpuLocked()) s.gpuLayers else 0
            val m = LlamaNative.loadModel(file.absolutePath, gpuLayers, true)
            if (m == 0L) {
                _state.value = EngineState.Failed("Could not load ${file.name}. The file may be corrupt or use an unsupported architecture.")
                throw EngineException((_state.value as EngineState.Failed).message)
            }
            val info = LlamaNative.modelInfo(m).lines().filter { '\t' in it }.associate { it.substringBefore('\t') to it.substringAfter('\t') }
            val ctxTrain = info["ctx_train"]?.toIntOrNull() ?: s.contextLength
            val ctx = minOf(s.contextLength, ctxTrain)
            val threads = if (s.threads > 0) s.threads else prof.recommendedThreads
            val sess = LlamaNative.newSession(m, ctx, threads, s.batch, s.flashAttn)
            if (sess == 0L) {
                LlamaNative.freeModel(m)
                _state.value = EngineState.Failed("Not enough memory for a $ctx-token context. Lower the context length in Settings.")
                throw EngineException((_state.value as EngineState.Failed).message)
            }
            model = m; synchronized(sessionLock) { session = sess }
            val lm = LoadedModel(
                file, info["name"]?.takeIf { it.isNotBlank() } ?: file.nameWithoutExtension, info["arch"] ?: "?", info["template"] ?: "",
                info["size"]?.toLongOrNull() ?: file.length(), info["params"]?.toLongOrNull() ?: 0, ctxTrain, ctx, threads, gpuLayers,
                System.currentTimeMillis() - t0,
            )
            // A stale or mismatched adapter must not block the model itself; it is just skipped.
            val ready = lm.copy(adapters = applyLorasLocked(wantedLoras(s), strict = false))
            _state.value = EngineState.Ready(ready)
            ready
        }
    }

    private fun wantedLoras(s: AppSettings): List<Pair<File, Float>> {
        val dir = ModelStore.adapterDir(context)
        return s.adapters.filter { it.value.enabled && it.value.scale > 0f }.mapNotNull { (name, p) -> File(dir, name).takeIf { it.isFile }?.let { it to p.scale } }
    }

    /** Applies the enabled adapters from [s] to the loaded model. Throws if one does not fit the model. */
    suspend fun setAdapters(s: AppSettings) = lock.withLock {
        withContext(dispatcher) {
            val lm = loaded ?: throw EngineException("Load a model first.")
            val names = applyLorasLocked(wantedLoras(s), strict = true)
            _state.value = EngineState.Ready(lm.copy(adapters = names))
        }
    }

    /** True if llama.cpp accepts [f] as a LoRA adapter for the loaded model (it checks type, architecture and shapes). */
    suspend fun checkAdapter(f: File): Boolean = lock.withLock {
        withContext(dispatcher) {
            if (model == 0L) throw EngineException("Load the base model first; adapters are checked against it.")
            val h = LlamaNative.loadLora(model, f.absolutePath)
            if (h != 0L) LlamaNative.freeLora(h)  // a fresh handle, never one of the active ones
            h != 0L
        }
    }

    private fun applyLorasLocked(want: List<Pair<File, Float>>, strict: Boolean): List<String> {
        val sess = session.takeIf { it != 0L } ?: return emptyList()
        val next = LinkedHashMap<String, Pair<Long, Float>>()
        val fresh = ArrayList<Long>()
        for ((f, scale) in want) {
            val h = loras[f.path]?.first ?: LlamaNative.loadLora(model, f.absolutePath).also { if (it != 0L) fresh += it }
            if (h == 0L) {
                if (strict) { fresh.forEach { LlamaNative.freeLora(it) }; throw EngineException("${f.name}: this adapter does not match the loaded model.") }
                Log.w(TAG, "skipping adapter ${f.name}: does not match the model"); continue
            }
            next[f.path] = h to scale
        }
        val names = next.map { (path, v) -> "${File(path).nameWithoutExtension} x%.2f".format(java.util.Locale.US, v.second) }
        if (next == loras) return names
        // Cached KV was computed with the old weights; applyLoras drops it.
        LlamaNative.applyLoras(sess, next.values.map { it.first }.toLongArray(), next.values.map { it.second }.toFloatArray())
        loras.filterKeys { it !in next }.values.forEach { LlamaNative.freeLora(it.first) }
        loras = next
        return names
    }

    private fun enableGpuLocked(): Boolean {
        if (!gpuBackendLoaded) gpuBackendLoaded = LlamaNative.loadGpuBackend("$nativeLibDir/libggml-opencl.so")
        return gpuBackendLoaded
    }

    suspend fun unload() = lock.withLock { withContext(dispatcher) { unloadLocked(); _state.value = EngineState.Empty } }

    private fun unloadLocked() {
        synchronized(sessionLock) { if (session != 0L) { val s = session; session = 0; LlamaNative.freeSession(s) } }
        loras = emptyMap()  // llama.cpp frees adapters together with their model
        if (model != 0L) { LlamaNative.freeModel(model); model = 0 }
    }

    suspend fun tokenCount(text: String): Int = withContext(dispatcher) { if (model == 0L) text.length / 3 else LlamaNative.tokenCount(model, text) }

    override suspend fun generate(prompt: String, maxTokens: Int, onToken: (String) -> Unit): String {
        val s = settings.get()
        thermalGate(s)
        return lock.withLock {
            val job = coroutineContext[Job]
            withContext(dispatcher) {
                val sess = session.takeIf { it != 0L } ?: throw EngineException("No model is loaded. Choose one in Models.")
                LlamaNative.resetAbort(sess)
                // onCancelling: abort native decode as soon as cancel starts (e.g. withTimeout), not after the job ends.
                @OptIn(kotlinx.coroutines.InternalCoroutinesApi::class)
                val handle = job?.invokeOnCompletion(onCancelling = true, invokeImmediately = true) { if (it is CancellationException) cancelNow() }
                _busy.value = true
                val out = StringBuilder()
                val dec = Utf8Stream()
                val pm = context.getSystemService(PowerManager::class.java)
                var n = 0
                try {
                    val r = LlamaNative.generate(sess, prompt.toByteArray(Charsets.UTF_8), maxTokens, s.temperature, s.topK, s.topP, s.minP,
                        s.repeatPenalty, -1) { bytes ->
                        val text = dec.feed(bytes)
                        if (text.isNotEmpty()) { out.append(text); onToken(text) }
                        // Stop early if the phone is overheating; the user's device comes first.
                        if (s.thermalGuard && ++n % 32 == 0 && pm.currentThermalStatus >= PowerManager.THERMAL_STATUS_CRITICAL) return@generate false
                        job?.isActive != false
                    }
                    if (r.startsWith("error")) {
                        when {
                            r.contains("context_overflow") -> throw EngineException("The conversation is too long for the context window ($r). Start a new chat or raise the context length.")
                            r.contains("cancelled") -> throw CancellationException("Generation cancelled")
                            else -> throw EngineException("Inference failed: $r")
                        }
                    }
                    val p = r.split(' ')
                    _stats.value = GenStats(p[0].toInt(), p[1].toInt(), p[2].toInt(), p[3].toLong(), p[4].toLong(), p[5])
                    Log.i(TAG, "gen ${_stats.value}")
                    if (p[5] == "stopped" && pm.currentThermalStatus >= PowerManager.THERMAL_STATUS_CRITICAL)
                        throw EngineException("Stopped: the phone is too hot. Let it cool down and try again.")
                    out.toString()
                } finally {
                    handle?.dispose()
                    _busy.value = false
                }
            }
        }
    }

    /**
     * Prompt-cache snapshot on disk. [key] must change whenever the weights or KV layout change (model file, adapters,
     * context, GPU layers); tokens are stored with the state, so a stale prompt only reduces reuse, never corrupts it.
     */
    suspend fun saveState(f: File): Boolean = lock.withLock {
        withContext(dispatcher) {
            val sess = session.takeIf { it != 0L } ?: return@withContext false
            val tmp = File(f.path + ".tmp")
            val ok = LlamaNative.saveState(sess, tmp.path) && tmp.renameTo(f)
            if (!ok) tmp.delete()
            ok
        }
    }

    /** @return restored token count, 0 if [f] could not be used (the cache is then empty). */
    suspend fun loadState(f: File): Int = lock.withLock {
        withContext(dispatcher) { session.takeIf { it != 0L }?.let { LlamaNative.loadState(it, f.path) } ?: 0 }
    }

    /** Waits briefly when the device is hot instead of making it hotter. */
    private suspend fun thermalGate(s: AppSettings) {
        if (!s.thermalGuard) return
        val pm = context.getSystemService(PowerManager::class.java)
        var waited = 0
        while (pm.currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE) {
            if (pm.currentThermalStatus >= PowerManager.THERMAL_STATUS_CRITICAL || waited >= 60)
                throw EngineException("Paused to protect your phone: it is running hot (${DeviceProfiler.thermalLabel(pm.currentThermalStatus)}). Try again once it cools down.")
            delay(5000); waited += 5
        }
    }

    /** @return prompt and generation speed in tokens/s. */
    suspend fun bench(pp: Int = 256, tg: Int = 64): Pair<Double, Double> = lock.withLock {
        withContext(dispatcher) {
            val sess = session.takeIf { it != 0L } ?: throw EngineException("Load a model first.")
            _busy.value = true
            try {
                LlamaNative.resetAbort(sess)
                val r = LlamaNative.bench(sess, pp, tg)
                if (r.startsWith("error")) throw EngineException("Benchmark failed")
                val (a, b) = r.split(' ').map { it.toDouble() }
                a to b
            } finally { _busy.value = false }
        }
    }

    fun cancelNow() { synchronized(sessionLock) { session.takeIf { it != 0L }?.let { LlamaNative.cancel(it) } } }

    override suspend fun countTokens(text: String): Int = tokenCount(text)

    /** Incremental UTF-8 decoder: tokens can split multi-byte characters. */
    private class Utf8Stream {
        private val dec = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPLACE).onUnmappableCharacter(CodingErrorAction.REPLACE)
        private var pending = ByteBuffer.allocate(0)
        fun feed(b: ByteArray): String {
            val buf = ByteBuffer.allocate(pending.remaining() + b.size).put(pending).put(b)
            buf.flip()
            val out = CharBuffer.allocate(buf.remaining() + 4)
            dec.decode(buf, out, false)
            pending = buf.slice()
            out.flip()
            return out.toString()
        }
    }

    companion object { private const val TAG = "LlamaEngine" }
}
