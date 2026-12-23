package com.personal.allmodelsvoice.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.personal.allmodelsvoice.network.AllModelsClient
import com.personal.allmodelsvoice.network.AllModelsDefaults
import com.personal.allmodelsvoice.network.RoutingPreset
import com.personal.allmodelsvoice.voice.SttEngine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class GlobalSettings(
    val apiKey: String = "",
    val isSecureStorageAvailable: Boolean = true,
    val defaultSystemPrompt: String = AllModelsDefaults.DEFAULT_SYSTEM_PROMPT,
    val defaultModel: String = AllModelsDefaults.DEFAULT_MODEL,
    val defaultRoutingPreset: RoutingPreset = RoutingPreset.FAST_ZDR,
    val defaultCustomProviderOrder: String = AllModelsDefaults.DEFAULT_PROVIDER_ORDER,
    val defaultZdrOnly: Boolean = true,
    val defaultAllowFallbacks: Boolean = true,
    val defaultReasoningEffort: String = AllModelsDefaults.DEFAULT_REASONING_EFFORT,
    val defaultTemperature: Float = AllModelsDefaults.DEFAULT_TEMPERATURE,
    val defaultMaxContextMessages: Int = AllModelsDefaults.DEFAULT_MAX_CONTEXT_MESSAGES,
    val defaultSpeechRate: Float = AllModelsDefaults.DEFAULT_SPEECH_RATE,
    val ttsVoiceName: String = "",
    val ttsPitch: Float = AllModelsDefaults.DEFAULT_SPEECH_PITCH,
    val defaultHandsFreeLoop: Boolean = true,
    val backgroundHandsFreeEnabled: Boolean = false,
    val sttEngine: SttEngine = SttEngine.ANDROID_FREE,
    val sttLanguageTag: String = "",
    val sttAllowedLanguages: String = "",
    val preferOfflineStt: Boolean = false
) {
    fun toNewChatSession(title: String = "New Chat"): ChatSessionEntity {
        val now = System.currentTimeMillis()
        return ChatSessionEntity(
            title = title,
            systemPrompt = defaultSystemPrompt,
            model = defaultModel,
            routingPreset = defaultRoutingPreset.name,
            customProviderOrder = defaultCustomProviderOrder,
            zdrOnly = defaultZdrOnly,
            allowFallbacks = defaultAllowFallbacks,
            reasoningEffort = defaultReasoningEffort,
            temperature = defaultTemperature,
            maxContextMessages = defaultMaxContextMessages,
            speechRate = defaultSpeechRate,
            handsFreeLoop = defaultHandsFreeLoop,
            createdAt = now,
            updatedAt = now
        )
    }
}

class GlobalSettingsStore(context: Context) {
    private val appContext = context.applicationContext

    // Encrypted storage backed by Android Keystore; never falls back to plaintext disk storage.
    private val securePrefs: SharedPreferences? = createEncryptedPrefsWithRecovery(appContext)
    private var memoryOnlyApiKey: String = ""

    private val prefs: SharedPreferences =
        appContext.getSharedPreferences("allmodels_voice_settings", Context.MODE_PRIVATE)

    val isSecureStorageAvailable: Boolean
        get() = securePrefs != null

    private val _settings = MutableStateFlow(loadSettings())
    val settings: StateFlow<GlobalSettings> = _settings.asStateFlow()

    fun getLastActiveChatId(): Long = prefs.getLong(KEY_LAST_CHAT_ID, -1L)

    fun setLastActiveChatId(chatId: Long) {
        prefs.edit().putLong(KEY_LAST_CHAT_ID, chatId).apply()
    }

    fun saveApiKey(rawKey: String) {
        val clean = AllModelsClient.sanitizeApiKey(rawKey)
        if (securePrefs != null) {
            securePrefs.edit().putString(KEY_API_KEY, clean).apply()
            memoryOnlyApiKey = ""
        } else {
            // Never persist API key in plaintext; hold in memory for this session only.
            memoryOnlyApiKey = clean
        }
        _settings.value = loadSettings()
    }

    fun clearApiKey() {
        securePrefs?.edit()?.remove(KEY_API_KEY)?.apply()
        memoryOnlyApiKey = ""
        _settings.value = loadSettings()
    }

    fun updateSettings(updated: GlobalSettings) {
        val cleanKey = AllModelsClient.sanitizeApiKey(updated.apiKey)
        if (securePrefs != null) {
            if (cleanKey.isEmpty()) {
                securePrefs.edit().remove(KEY_API_KEY).apply()
            } else {
                securePrefs.edit().putString(KEY_API_KEY, cleanKey).apply()
            }
            memoryOnlyApiKey = ""
        } else {
            memoryOnlyApiKey = cleanKey
        }

        prefs.edit()
            .putString(KEY_DEFAULT_SYSTEM_PROMPT, updated.defaultSystemPrompt)
            .putString(KEY_DEFAULT_MODEL, updated.defaultModel.trim().ifEmpty { AllModelsDefaults.DEFAULT_MODEL })
            .putString(KEY_DEFAULT_ROUTING_PRESET, updated.defaultRoutingPreset.name)
            .putString(KEY_DEFAULT_CUSTOM_PROVIDER_ORDER, updated.defaultCustomProviderOrder)
            .putBoolean(KEY_DEFAULT_ZDR_ONLY, updated.defaultZdrOnly)
            .putBoolean(KEY_DEFAULT_ALLOW_FALLBACKS, updated.defaultAllowFallbacks)
            .putString(KEY_DEFAULT_REASONING_EFFORT, updated.defaultReasoningEffort)
            .putFloat(KEY_DEFAULT_TEMPERATURE, updated.defaultTemperature)
            .putInt(KEY_DEFAULT_MAX_CONTEXT, updated.defaultMaxContextMessages)
            .putFloat(KEY_DEFAULT_SPEECH_RATE, updated.defaultSpeechRate)
            .putString(KEY_TTS_VOICE_NAME, updated.ttsVoiceName.trim())
            .putFloat(KEY_TTS_PITCH, updated.ttsPitch)
            .putBoolean(KEY_DEFAULT_HANDS_FREE, updated.defaultHandsFreeLoop)
            .putBoolean(KEY_BG_HANDS_FREE, updated.backgroundHandsFreeEnabled)
            .putString(KEY_STT_ENGINE, updated.sttEngine.id)
            .putString(KEY_STT_LANGUAGE, updated.sttLanguageTag.trim())
            .putString(KEY_STT_ALLOWED_LANGUAGES, updated.sttAllowedLanguages.trim())
            .putBoolean(KEY_PREFER_OFFLINE_STT, updated.preferOfflineStt)
            .apply()

        _settings.value = loadSettings()
    }

    private fun loadSettings(): GlobalSettings {
        val storedKey = if (securePrefs != null) {
            securePrefs.getString(KEY_API_KEY, "").orEmpty()
        } else {
            memoryOnlyApiKey
        }

        return GlobalSettings(
            apiKey = storedKey,
            isSecureStorageAvailable = isSecureStorageAvailable,
            defaultSystemPrompt = prefs.getString(
                KEY_DEFAULT_SYSTEM_PROMPT,
                AllModelsDefaults.DEFAULT_SYSTEM_PROMPT
            ) ?: AllModelsDefaults.DEFAULT_SYSTEM_PROMPT,
            defaultModel = prefs.getString(
                KEY_DEFAULT_MODEL,
                AllModelsDefaults.DEFAULT_MODEL
            ) ?: AllModelsDefaults.DEFAULT_MODEL,
            defaultRoutingPreset = RoutingPreset.fromName(
                prefs.getString(KEY_DEFAULT_ROUTING_PRESET, RoutingPreset.FAST_ZDR.name)
            ),
            defaultCustomProviderOrder = prefs.getString(
                KEY_DEFAULT_CUSTOM_PROVIDER_ORDER,
                AllModelsDefaults.DEFAULT_PROVIDER_ORDER
            ) ?: AllModelsDefaults.DEFAULT_PROVIDER_ORDER,
            defaultZdrOnly = prefs.getBoolean(KEY_DEFAULT_ZDR_ONLY, true),
            defaultAllowFallbacks = prefs.getBoolean(KEY_DEFAULT_ALLOW_FALLBACKS, true),
            defaultReasoningEffort = prefs.getString(
                KEY_DEFAULT_REASONING_EFFORT,
                AllModelsDefaults.DEFAULT_REASONING_EFFORT
            ) ?: AllModelsDefaults.DEFAULT_REASONING_EFFORT,
            defaultTemperature = prefs.getFloat(KEY_DEFAULT_TEMPERATURE, AllModelsDefaults.DEFAULT_TEMPERATURE),
            defaultMaxContextMessages = prefs.getInt(KEY_DEFAULT_MAX_CONTEXT, AllModelsDefaults.DEFAULT_MAX_CONTEXT_MESSAGES),
            defaultSpeechRate = prefs.getFloat(KEY_DEFAULT_SPEECH_RATE, AllModelsDefaults.DEFAULT_SPEECH_RATE),
            ttsVoiceName = prefs.getString(KEY_TTS_VOICE_NAME, "").orEmpty(),
            ttsPitch = prefs.getFloat(KEY_TTS_PITCH, AllModelsDefaults.DEFAULT_SPEECH_PITCH),
            defaultHandsFreeLoop = prefs.getBoolean(KEY_DEFAULT_HANDS_FREE, true),
            backgroundHandsFreeEnabled = prefs.getBoolean(KEY_BG_HANDS_FREE, false),
            sttEngine = SttEngine.fromId(prefs.getString(KEY_STT_ENGINE, SttEngine.ANDROID_FREE.id)),
            sttLanguageTag = prefs.getString(KEY_STT_LANGUAGE, "").orEmpty(),
            sttAllowedLanguages = prefs.getString(KEY_STT_ALLOWED_LANGUAGES, "").orEmpty(),
            preferOfflineStt = prefs.getBoolean(KEY_PREFER_OFFLINE_STT, false)
        )
    }

    private fun createEncryptedPrefsWithRecovery(context: Context): SharedPreferences? {
        // Attempt 1: open existing encrypted prefs
        val firstAttempt = runCatching { openEncryptedPrefs(context) }.getOrNull()
        if (firstAttempt != null) return firstAttempt

        // Attempt 2: wipe potentially corrupted keystore prefs file and recreate once
        runCatching { context.deleteSharedPreferences(ENCRYPTED_PREFS_NAME) }
        return runCatching { openEncryptedPrefs(context) }.getOrNull()
    }

    private fun openEncryptedPrefs(context: Context): SharedPreferences {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        return EncryptedSharedPreferences.create(
            context,
            ENCRYPTED_PREFS_NAME,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    companion object {
        private const val ENCRYPTED_PREFS_NAME = "allmodels_voice_secrets"
        private const val KEY_API_KEY = "api_key"
        private const val KEY_LAST_CHAT_ID = "last_chat_id"
        private const val KEY_DEFAULT_SYSTEM_PROMPT = "default_system_prompt"
        private const val KEY_DEFAULT_MODEL = "default_model"
        private const val KEY_DEFAULT_ROUTING_PRESET = "default_routing_preset"
        private const val KEY_DEFAULT_CUSTOM_PROVIDER_ORDER = "default_custom_provider_order"
        private const val KEY_DEFAULT_ZDR_ONLY = "default_zdr_only"
        private const val KEY_DEFAULT_ALLOW_FALLBACKS = "default_allow_fallbacks"
        private const val KEY_DEFAULT_REASONING_EFFORT = "default_reasoning_effort"
        private const val KEY_DEFAULT_TEMPERATURE = "default_temperature"
        private const val KEY_DEFAULT_MAX_CONTEXT = "default_max_context"
        private const val KEY_DEFAULT_SPEECH_RATE = "default_speech_rate"
        private const val KEY_TTS_VOICE_NAME = "tts_voice_name"
        private const val KEY_TTS_PITCH = "tts_pitch"
        private const val KEY_DEFAULT_HANDS_FREE = "default_hands_free"
        private const val KEY_BG_HANDS_FREE = "bg_hands_free_enabled"
        private const val KEY_STT_ENGINE = "stt_engine"
        private const val KEY_STT_LANGUAGE = "stt_language"
        private const val KEY_STT_ALLOWED_LANGUAGES = "stt_allowed_languages"
        private const val KEY_PREFER_OFFLINE_STT = "prefer_offline_stt"
    }
}
