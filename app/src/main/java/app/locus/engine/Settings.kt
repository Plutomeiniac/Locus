package app.locus.engine

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.store by preferencesDataStore("settings")

data class AppSettings(
    val onboarded: Boolean = false,
    val activeModel: String? = null,
    val contextLength: Int = 8192,
    val threads: Int = 0,           // 0 = automatic (performance cores)
    val batch: Int = 512,
    val temperature: Float = 0.6f,
    val topK: Int = 20,
    val topP: Float = 0.95f,
    val minP: Float = 0f,
    val repeatPenalty: Float = 1.05f,
    val maxTokens: Int = 1024,
    val thinking: Boolean = false,
    val gpu: Boolean = false,
    val gpuLayers: Int = 99,
    val flashAttn: Boolean = true,
    /** 0 = unlimited. */
    val maxSteps: Int = 12,
    val approveWritesAfterReading: Boolean = true,
    val thermalGuard: Boolean = true,
    /** Lets the agent search the web and drive the in-app browser. Off by default. */
    val internetTools: Boolean = false,
    /** Clicks and typing on web pages run without asking, until the task has read local data. */
    val autoApproveWeb: Boolean = false,
    /** Offer the phone_* tools (needs Locus turned on in Accessibility settings). */
    val phoneControl: Boolean = false,
    /** Taps and typing in other apps run without asking. */
    val autoApprovePhone: Boolean = false,
    /** LoRA adapters by file name; enabled ones are applied after every model load. */
    val adapters: Map<String, AdapterPref> = emptyMap(),
)

data class AdapterPref(val enabled: Boolean = false, val scale: Float = 1f) {
    companion object {
        fun clamp(scale: Float) = if (scale.isNaN()) 1f else scale.coerceIn(0f, 2f)

        /** One "enabled<TAB>scale<TAB>file" line per adapter. Imported file names never contain tabs or newlines. */
        fun encode(m: Map<String, AdapterPref>): String = m.entries.joinToString("\n") { (f, p) -> "${if (p.enabled) 1 else 0}\t${clamp(p.scale)}\t$f" }

        fun decode(s: String?): Map<String, AdapterPref> = s.orEmpty().lines().mapNotNull { line ->
            val parts = line.split('\t')
            val scale = parts.getOrNull(1)?.toFloatOrNull()
            if (parts.size != 3 || parts[2].isBlank() || scale == null) null else parts[2] to AdapterPref(parts[0] == "1", clamp(scale))
        }.toMap()
    }
}

class SettingsRepo(private val context: Context) {
    private object K {
        val onboarded = booleanPreferencesKey("onboarded")
        val activeModel = stringPreferencesKey("active_model")
        val ctx = intPreferencesKey("ctx")
        val threads = intPreferencesKey("threads")
        val batch = intPreferencesKey("batch")
        val temp = floatPreferencesKey("temp")
        val topK = intPreferencesKey("top_k")
        val topP = floatPreferencesKey("top_p")
        val minP = floatPreferencesKey("min_p")
        val rep = floatPreferencesKey("rep")
        val maxTokens = intPreferencesKey("max_tokens")
        val thinking = booleanPreferencesKey("thinking")
        val gpu = booleanPreferencesKey("gpu")
        val gpuLayers = intPreferencesKey("gpu_layers")
        val fa = booleanPreferencesKey("flash_attn")
        val maxSteps = intPreferencesKey("max_steps")
        val approveWrites = booleanPreferencesKey("approve_writes")
        val autoWeb = booleanPreferencesKey("auto_approve_web")
        val phone = booleanPreferencesKey("phone_control")
        val autoPhone = booleanPreferencesKey("auto_approve_phone")
        val thermal = booleanPreferencesKey("thermal_guard")
        val internet = booleanPreferencesKey("internet_tools")
        val adapters = stringPreferencesKey("lora_adapters")
    }

    val flow: Flow<AppSettings> = context.store.data.map { p -> read(p) }

    suspend fun get(): AppSettings = flow.first()

    private fun read(p: Preferences): AppSettings {
        val d = AppSettings()
        return AppSettings(
            onboarded = p[K.onboarded] ?: d.onboarded,
            activeModel = p[K.activeModel],
            contextLength = (p[K.ctx] ?: d.contextLength).coerceIn(1024, 131072),
            threads = (p[K.threads] ?: d.threads).coerceIn(0, 16),
            batch = (p[K.batch] ?: d.batch).coerceIn(32, 2048),
            temperature = (p[K.temp] ?: d.temperature).coerceIn(0f, 2f),
            topK = (p[K.topK] ?: d.topK).coerceIn(0, 200),
            topP = (p[K.topP] ?: d.topP).coerceIn(0.05f, 1f),
            minP = (p[K.minP] ?: d.minP).coerceIn(0f, 1f),
            repeatPenalty = (p[K.rep] ?: d.repeatPenalty).coerceIn(1f, 2f),
            maxTokens = (p[K.maxTokens] ?: d.maxTokens).coerceIn(64, 8192),
            thinking = p[K.thinking] ?: d.thinking,
            gpu = p[K.gpu] ?: d.gpu,
            gpuLayers = (p[K.gpuLayers] ?: d.gpuLayers).coerceIn(0, 999),
            flashAttn = p[K.fa] ?: d.flashAttn,
            maxSteps = (p[K.maxSteps] ?: d.maxSteps).coerceIn(0, 40),
            approveWritesAfterReading = p[K.approveWrites] ?: d.approveWritesAfterReading,
            thermalGuard = p[K.thermal] ?: d.thermalGuard,
            internetTools = p[K.internet] ?: d.internetTools,
            autoApproveWeb = p[K.autoWeb] ?: d.autoApproveWeb,
            phoneControl = p[K.phone] ?: d.phoneControl,
            autoApprovePhone = p[K.autoPhone] ?: d.autoApprovePhone,
            adapters = AdapterPref.decode(p[K.adapters]),
        )
    }

    suspend fun update(f: (AppSettings) -> AppSettings) {
        context.store.edit { p ->
            val s = f(read(p))
            p[K.onboarded] = s.onboarded
            if (s.activeModel != null) p[K.activeModel] = s.activeModel else p.remove(K.activeModel)
            p[K.ctx] = s.contextLength; p[K.threads] = s.threads; p[K.batch] = s.batch
            p[K.temp] = s.temperature; p[K.topK] = s.topK; p[K.topP] = s.topP; p[K.minP] = s.minP; p[K.rep] = s.repeatPenalty
            p[K.maxTokens] = s.maxTokens; p[K.thinking] = s.thinking; p[K.gpu] = s.gpu; p[K.gpuLayers] = s.gpuLayers
            p[K.fa] = s.flashAttn; p[K.maxSteps] = s.maxSteps; p[K.approveWrites] = s.approveWritesAfterReading; p[K.thermal] = s.thermalGuard
            p[K.internet] = s.internetTools; p[K.autoWeb] = s.autoApproveWeb
            p[K.phone] = s.phoneControl; p[K.autoPhone] = s.autoApprovePhone
            p[K.adapters] = AdapterPref.encode(s.adapters)
        }
    }
}
