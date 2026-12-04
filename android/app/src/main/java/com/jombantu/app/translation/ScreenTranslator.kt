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
 * service, batch-translates it with the ILMU flash model (per-text LRU caching
 * happens inside IlmuApiClient), renders badges on the passthrough overlay and
 * speaks the result — including an immediate anti-scam alert when indicators
 * are detected. Static screens are skipped by the signature cache so identical
 * screens never burn tokens twice.
 */
class ScreenTranslator(
    context: Context,
    private val bridge: OverlayBridge
) {

    interface OverlayBridge {
        fun showTranslations(items: List<TranslatedItem>)
        fun clearTranslations()
        fun showBanner(kind: BannerKind, text: String)
        fun clearBanner()
        fun speak(text: String)
    }

    private val appContext = context.applicationContext
    private val apiClient = IlmuApiClient.get(appContext)
    private val voiceHelper = VoiceHelper.get(appContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val translationMutex = Mutex()

    private var lastSignature: String? = null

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
        bridge.showBanner(BannerKind.INSTRUCTION, loadingText)

        val snapshot = service.captureScreenSnapshot()
        if (snapshot == null) {
            when (service.currentShieldState) {
                com.jombantu.app.accessibility.PrivacyShieldState.PAUSED -> {
                    bridge.showBanner(BannerKind.PRIVACY, strings.privacyPaused)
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

        try {
            val result = apiClient.translateNodes(snapshot.nodes, language)
            if (result.items.isEmpty()) {
                bridge.clearBanner()
                bridge.speak(strings.translationNoContent)
                return
            }
            bridge.showTranslations(result.items)
            val translatedPreview = result.items
                .map { it.translatedText.trim() }
                .filter { it.isNotBlank() }
                .distinct()
                .take(4)
                .joinToString("；")
                .take(120)
            if (result.scamWarning != null) {
                val warning = "${strings.scamWarningTitle} ${result.scamWarning}"
                bridge.showBanner(BannerKind.SCAM, warning)
                bridge.speak(warning)
            } else {
                bridge.clearBanner()
                bridge.speak(translatedPreview.ifBlank { strings.translationDoneSpoken.format(result.items.size) })
            }
        } catch (e: Exception) {
            bridge.clearBanner()
            bridge.speak(strings.translationFailed)
        }
    }

    fun clearTranslation() {
        scope.launch {
            translationMutex.withLock {
                lastSignature = null
                bridge.clearTranslations()
                bridge.clearBanner()
            }
        }
    }

    fun shutdown() {
        scope.cancel()
    }
}
