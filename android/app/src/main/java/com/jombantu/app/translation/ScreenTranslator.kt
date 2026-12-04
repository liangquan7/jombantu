package com.jombantu.app.translation

import android.content.Context
import com.jombantu.app.accessibility.ElderAccessibilityService
import com.jombantu.app.api.IlmuApiClient
import com.jombantu.app.model.TranslatedItem
import com.jombantu.app.ui.i18n.AppLanguage
import com.jombantu.app.ui.i18n.LanguageManager
import com.jombantu.app.voice.VoiceHelper
import com.jombantu.app.overlay.BannerKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * One-tap screen translation: extracts the visible UI tree via the accessibility
 * service, batch-translates it with the ILMU flash model and renders badges on
 * the passthrough overlay, then speaks the result — including an immediate
 * anti-scam alert when indicators are detected. Per-node LRU translation
 * caching (keyed by text + target language) happens inside IlmuApiClient, so
 * repeated identical screen texts never burn tokens twice.
 */
class ScreenTranslator(
    context: Context,
    private val bridge: OverlayBridge
) {

    interface OverlayBridge {
        fun showTranslations(items: List<TranslatedItem>)
        fun clearTranslations()
        /** [isLoading] hides the action bar while a request is in flight. */
        fun showBanner(kind: BannerKind, text: String, isLoading: Boolean)
        fun clearBanner()
        fun speak(text: String)
    }

    private val appContext = context.applicationContext
    private val apiClient = IlmuApiClient.get(appContext)
    private val voiceHelper = VoiceHelper.get(appContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val translationMutex = Mutex()

    fun translateCurrentScreen() {
        scope.launch {
            translationMutex.withLock {
                executeTranslation()
            }
        }
    }

    private suspend fun executeTranslation() {
        val strings = com.jombantu.app.ui.i18n.stringsFor(LanguageManager.language.value)
        val language: AppLanguage = LanguageManager.language.value

        val service = ElderAccessibilityService.instance
        if (service == null) {
            bridge.speak(strings.translationNeedsAccessibility)
            return
        }

        bridge.clearBanner()
        val loadingText = when (language) {
            AppLanguage.ZH -> "🌐 正在翻译当前屏幕…"
            AppLanguage.BM -> "🌐 Sedang menterjemah skrin…"
            AppLanguage.EN -> "🌐 Translating this screen…"
        }
        bridge.showBanner(BannerKind.INSTRUCTION, loadingText, isLoading = true)

        val snapshot = service.captureScreenSnapshot()
        if (snapshot == null) {
            when (service.currentShieldState) {
                com.jombantu.app.accessibility.PrivacyShieldState.PAUSED -> {
                    bridge.showBanner(BannerKind.PRIVACY, strings.privacyPaused, false)
                    bridge.speak(strings.privacyPaused)
                }
                else -> {
                    bridge.clearBanner()
                    bridge.speak(strings.translationNoContent)
                }
            }
            return
        }

        val translatable = snapshot.nodes.filter { it.visibleText.isNotBlank() }
        if (translatable.isEmpty()) {
            bridge.clearBanner()
            bridge.speak(strings.translationNoContent)
            return
        }

        // Scam check across ALL visible screen text BEFORE the foreign-language
        // filter: an English scam SMS while the target is EN (or Chinese scam
        // while target is ZH) must never hide behind "already in your language".
        val localScam = IlmuApiClient.detectLocalScamPatterns(
            translatable.map { it.visibleText },
            language
        )

        val foreignNodes = translatable.filter { needsTranslation(it.visibleText, language) }
        if (foreignNodes.isEmpty()) {
            bridge.showTranslations(emptyList())
            if (localScam != null) {
                val warning = "${strings.scamWarningTitle} $localScam"
                bridge.showBanner(BannerKind.SCAM, warning, false)
                bridge.speak(warning)
                return
            }
            val nothingNeeded = when (language) {
                AppLanguage.ZH -> "这个页面的文字已经是中文了，不需要翻译。"
                AppLanguage.BM -> "Teks di halaman ini sudah difahami, tiada terjemahan diperlukan."
                AppLanguage.EN -> "This screen's text is already in your language, no translation needed."
            }
            bridge.showBanner(BannerKind.INSTRUCTION, nothingNeeded, false)
            bridge.speak(nothingNeeded)
            return
        }

        try {
            val result = apiClient.translateNodes(foreignNodes, language)
            // Model scam warning wins; otherwise fall back to the local check
            // computed over ALL visible text (not just foreign nodes). Computed
            // IMMEDIATELY so the empty-result early returns below never
            // discard it.
            val finalScam = result.scamWarning ?: localScam
            if (result.items.isEmpty()) {
                if (finalScam != null) {
                    val warning = "${strings.scamWarningTitle} $finalScam"
                    bridge.showBanner(BannerKind.SCAM, warning, false)
                    bridge.speak(warning)
                    return
                }
                bridge.clearBanner()
                bridge.speak(strings.translationNoContent)
                return
            }

            // Noise-free badges: drop items that don't truly need translating,
            // dedupe, then cap to the most informative 12 so the screen stays
            // clean and legible.
            val cleanItems = result.items
                .filter { needsTranslation(it.originalText, language) }
                .filterNot { it.translatedText.equals(it.originalText, ignoreCase = true) }
                .distinctBy { it.originalText.trim().lowercase() }
                .sortedByDescending { it.translatedText.length }
                .take(MAX_OVERLAY_BADGES)
                .sortedBy { it.nodeId }

            if (cleanItems.isEmpty()) {
                bridge.showTranslations(emptyList())
                if (finalScam != null) {
                    val warning = "${strings.scamWarningTitle} $finalScam"
                    bridge.showBanner(BannerKind.SCAM, warning, false)
                    bridge.speak(warning)
                    return
                }
                val nothingNeeded = when (language) {
                    AppLanguage.ZH -> "这个页面的文字已经是中文了，不需要翻译。"
                    AppLanguage.BM -> "Teks di halaman ini sudah difahami, tiada terjemahan diperlukan."
                    AppLanguage.EN -> "This screen's text is already in your language, no translation needed."
                }
                bridge.showBanner(BannerKind.INSTRUCTION, nothingNeeded, false)
                bridge.speak(nothingNeeded)
                return
            }

            bridge.showTranslations(cleanItems)

            // Interactive top card with the top translated lines so the senior
            // can read them in large print, replay them, or close in one tap.
            val summaryHeader = when (language) {
                AppLanguage.ZH -> "🌐 已为您翻译"
                AppLanguage.BM -> "🌐 Diterjemahkan untuk anda"
                AppLanguage.EN -> "🌐 Translated for you"
            }
            val summaryLines = cleanItems
                .take(SUMMARY_CARD_LINES)
                .joinToString("\n") { "• ${it.translatedText.trim()}" }
            val summaryText = "$summaryHeader\n$summaryLines"

            if (finalScam != null) {
                val warning = "${strings.scamWarningTitle} $finalScam"
                bridge.showBanner(BannerKind.SCAM, "$warning\n\n$summaryText", false)
                bridge.speak(warning)
            } else {
                bridge.showBanner(BannerKind.INSTRUCTION, summaryText, false)
                val spokenPreview = cleanItems
                    .take(4)
                    .joinToString("；") { it.translatedText.trim() }
                    .take(120)
                bridge.speak(
                    spokenPreview.ifBlank { strings.translationDoneSpoken.format(cleanItems.size) }
                )
            }
        } catch (e: com.jombantu.app.api.PrivacyConsentRequiredException) {
            if (localScam != null) {
                val warning = "${strings.scamWarningTitle} $localScam"
                bridge.showBanner(BannerKind.SCAM, warning, false)
                bridge.speak(warning)
            } else {
                val consentNotice = when (language) {
                    AppLanguage.ZH -> "请在「设置」页重新开启隐私同意后再使用翻译"
                    AppLanguage.BM -> "Sila aktifkan semula persetujuan privasi di halaman Tetapan sebelum menggunakan terjemahan."
                    AppLanguage.EN -> "Please re-enable the privacy consent on the Setup page before using translation."
                }
                bridge.showBanner(BannerKind.INSTRUCTION, consentNotice, false)
                bridge.speak(consentNotice)
            }
        } catch (e: Exception) {
            bridge.clearBanner()
            if (localScam != null) {
                val warning = "${strings.scamWarningTitle} $localScam"
                bridge.showBanner(BannerKind.SCAM, warning, false)
                bridge.speak(warning)
            } else {
                bridge.speak(strings.translationFailed)
            }
        }
    }

    companion object {
        private const val MAX_OVERLAY_BADGES = 12
        private const val SUMMARY_CARD_LINES = 6

        fun needsTranslation(text: String, target: AppLanguage): Boolean =
            IlmuApiClient.needsTranslation(text, target)
    }

    fun clearTranslation() {
        scope.launch {
            translationMutex.withLock {
                bridge.clearTranslations()
                bridge.clearBanner()
            }
        }
    }

    fun shutdown() {
        scope.cancel()
    }
}
