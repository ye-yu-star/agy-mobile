package com.agymobile.ui

import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat

/**
 * Central helper for per-app language selection backed by AndroidX AppCompat's
 * `AppCompatDelegate.setApplicationLocales`.
 *
 * [AppLocaleOption.FOLLOW_SYSTEM] passes an empty locale list so the app reverts to the device
 * system language. Explicit options pass a single BCP-47 language tag; `AppLocalesMetadataHolderService`
 * (registered in the manifest) persists the selection across launches on Android 12 and below.
 */
enum class AppLocaleOption(
    val displayResId: Int,
    val languageTag: String?,
) {
    FOLLOW_SYSTEM(com.agymobile.R.string.language_follow_system, null),
    ZH_CN(com.agymobile.R.string.language_zh_cn, "zh-CN"),
    EN(com.agymobile.R.string.language_en, "en"),
    ZH_TW(com.agymobile.R.string.language_zh_tw, "zh-TW"),
    JA(com.agymobile.R.string.language_ja, "ja"),
    ;

    companion object {
        /**
         * Resolves the currently applied app locale back to an [AppLocaleOption]. When the active
         * locales contain a recognized tag it is returned; otherwise the empty / unknown state maps
         * to [FOLLOW_SYSTEM].
         */
        fun fromCurrentLocales(): AppLocaleOption {
            val locales = AppCompatDelegate.getApplicationLocales()
            for (option in entries) {
                val tag = option.languageTag ?: continue
                if (locales.toLanguageTags().split(',').any { it.equals(tag, ignoreCase = true) }) {
                    return option
                }
            }
            return FOLLOW_SYSTEM
        }
    }
}

/**
 * Applies [option] via `AppCompatDelegate.setApplicationLocales`. The change takes effect on the
 * next configuration change, and never resets the current conversation or in-memory state.
 */
fun applyAppLocale(option: AppLocaleOption) {
    val list = option.languageTag?.let { LocaleListCompat.forLanguageTags(it) }
        ?: LocaleListCompat.getEmptyLocaleList()
    AppCompatDelegate.setApplicationLocales(list)
}
