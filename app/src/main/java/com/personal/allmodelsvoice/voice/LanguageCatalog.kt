package com.personal.allmodelsvoice.voice

import android.os.LocaleList
import java.util.Locale

data class SpeechLanguageOption(
    val tag: String,        // "" = Auto (Multilingual), otherwise BCP-47 e.g. "en-US", "ru-RU"
    val shortCode: String,  // e.g. "Auto", "EN", "RU"
    val displayName: String,
    val isSystemLocale: Boolean = false
)

enum class SttEngine(
    val id: String,
    val label: String,
    val shortLabel: String,
    val subtitle: String,
    val cloudModelId: String?
) {
    ALLMODELS_SONIOX(
        id = "ALLMODELS_SONIOX",
        label = "Soniox Multilingual (soniox/stt-rt-v6)",
        shortLabel = "Soniox",
        subtitle = "60+ languages auto-detect + mid-sentence mixing • ~\$0.06/hr",
        cloudModelId = "soniox/stt-rt-v6"
    ),
    ANDROID_FREE(
        id = "ANDROID_FREE",
        label = "Free Android Speech (\$0)",
        shortLabel = "Free",
        subtitle = "On-device / Google STT with Android 14+ auto-language switch",
        cloudModelId = null
    );

    companion object {
        fun fromId(value: String?): SttEngine =
            entries.firstOrNull { it.id == value } ?: ANDROID_FREE
    }
}

object LanguageCatalog {

    private val commonPresets: List<Pair<String, String>> = listOf(
        "en-US" to "English (US)",
        "ru-RU" to "Russian (Русский)",
        "es-ES" to "Spanish (Español)",
        "uk-UA" to "Ukrainian (Українська)",
        "de-DE" to "German (Deutsch)",
        "fr-FR" to "French (Français)",
        "it-IT" to "Italian (Italiano)",
        "pt-BR" to "Portuguese (Português)",
        "pl-PL" to "Polish (Polski)",
        "zh-CN" to "Chinese (中文)",
        "ja-JP" to "Japanese (日本語)",
        "ko-KR" to "Korean (한국어)",
        "ar-SA" to "Arabic (العربية)",
        "tr-TR" to "Turkish (Türkçe)",
        "hi-IN" to "Hindi (हिन्दी)"
    )

    /**
     * Reads the phone's configured Android System Languages (Settings > System > Languages)
     * as clean BCP-47 tags (e.g. ["en-US", "ru-RU"]).
     */
    fun getDevicePreferredLanguages(): List<String> {
        val list = LocaleList.getDefault()
        val seen = LinkedHashSet<String>()
        for (i in 0 until list.size()) {
            val locale = list.get(i) ?: continue
            val tag = normalizeTag(locale.toLanguageTag())
            if (tag.isNotEmpty()) {
                seen.add(tag)
            }
        }
        if (seen.isEmpty()) {
            seen.add(normalizeTag(Locale.getDefault().toLanguageTag()).ifEmpty { "en-US" })
        }
        return seen.toList()
    }

    /**
     * Parses a comma-separated user language list (e.g. "en-US, ru-RU") or falls back
     * to the phone's Android System Languages list.
     */
    fun resolveAllowedLanguages(customCsv: String): List<String> {
        val parsed = customCsv
            .split(",", ";", " ")
            .map { normalizeTag(it) }
            .filter { it.isNotEmpty() }
            .distinct()
        return parsed.ifEmpty { getDevicePreferredLanguages() }
    }

    /**
     * Returns selectable options for the 1-tap Language Picker:
     * Auto (Multilingual) first, then the user's Android System Languages, then common presets.
     */
    fun getSelectableOptions(): List<SpeechLanguageOption> {
        val deviceTags = getDevicePreferredLanguages()
        val result = mutableListOf<SpeechLanguageOption>()
        val seenTags = HashSet<String>()

        result.add(
            SpeechLanguageOption(
                tag = "",
                shortCode = "Auto",
                displayName = "Auto (Multilingual)"
            )
        )

        deviceTags.forEach { tag ->
            if (seenTags.add(tag.lowercase(Locale.US))) {
                val locale = Locale.forLanguageTag(tag)
                val label = locale.getDisplayName(Locale.ENGLISH).ifBlank { tag }
                result.add(
                    SpeechLanguageOption(
                        tag = tag,
                        shortCode = shortCodeFor(tag),
                        displayName = "$label (System)",
                        isSystemLocale = true
                    )
                )
            }
        }

        commonPresets.forEach { (tag, label) ->
            if (seenTags.add(tag.lowercase(Locale.US))) {
                result.add(
                    SpeechLanguageOption(
                        tag = tag,
                        shortCode = shortCodeFor(tag),
                        displayName = label,
                        isSystemLocale = false
                    )
                )
            }
        }

        return result
    }

    fun shortCodeFor(languageTag: String): String {
        val clean = normalizeTag(languageTag)
        if (clean.isEmpty()) return "Auto"
        return clean.substringBefore("-").uppercase(Locale.US).take(3)
    }

    /**
     * Extracts ISO-639-1 2-letter code for AllModels /v1/stt `language` query param
     * (e.g. "ru-RU" -> "ru", "" -> null for auto-detect).
     */
    fun toIso639CodeOrNull(languageTag: String): String? {
        val clean = normalizeTag(languageTag)
        if (clean.isEmpty()) return null
        val primary = clean.substringBefore("-").lowercase(Locale.US)
        return primary.takeIf { it.length in 2..3 }
    }

    fun normalizeTag(raw: String): String {
        val trimmed = raw.trim().replace('_', '-')
        if (trimmed.isEmpty() || trimmed.equals("und", ignoreCase = true)) return ""
        return trimmed
    }
}
