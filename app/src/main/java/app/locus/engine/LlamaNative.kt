package app.locus.engine

/** Raw JNI surface of liblocus.so. Use [LlamaEngine]; it serializes all calls on one thread. */
object LlamaNative {
    init { System.loadLibrary("locus") }

    fun interface ByteSink { fun onBytes(bytes: ByteArray): Boolean }

    @JvmStatic external fun init(nativeLibDir: String): String
    @JvmStatic external fun loadGpuBackend(path: String): Boolean
    @JvmStatic external fun devices(): String
    @JvmStatic external fun systemInfo(): String
    @JvmStatic external fun loadModel(path: String, nGpuLayers: Int, useMmap: Boolean): Long
    @JvmStatic external fun freeModel(model: Long)
    @JvmStatic external fun modelInfo(model: Long): String
    @JvmStatic external fun newSession(model: Long, nCtx: Int, nThreads: Int, nBatch: Int, flashAttn: Boolean): Long
    @JvmStatic external fun freeSession(session: Long)
    @JvmStatic external fun cancel(session: Long)
    @JvmStatic external fun resetAbort(session: Long)
    @JvmStatic external fun tokenCount(model: Long, text: String): Int
    @JvmStatic external fun generate(
        session: Long, prompt: ByteArray, maxTokens: Int, temp: Float, topK: Int, topP: Float, minP: Float,
        repeatPenalty: Float, seed: Int, sink: ByteSink,
    ): String
    @JvmStatic external fun loadLora(model: Long, path: String): Long
    @JvmStatic external fun freeLora(adapter: Long)
    @JvmStatic external fun applyLoras(session: Long, adapters: LongArray, scales: FloatArray)
    @JvmStatic external fun saveState(session: Long, path: String): Boolean
    @JvmStatic external fun loadState(session: Long, path: String): Int
    @JvmStatic external fun bench(session: Long, pp: Int, tg: Int): String
}
