package com.jombantu.app.translation

import android.content.Context
import android.os.Build
import android.view.WindowManager
import com.jombantu.app.accessibility.ElderAccessibilityService
import com.jombantu.app.accessibility.PrivacyPauseReason
import com.jombantu.app.accessibility.PrivacyShieldState
import com.jombantu.app.api.DailyQuotaExceededException
import com.jombantu.app.api.IlmuApiClient
import com.jombantu.app.api.PrivacyConsentRequiredException
import com.jombantu.app.model.TranslatedItem
import com.jombantu.app.model.UiNodeItem
import com.jombantu.app.ui.i18n.AppLanguage
import com.jombantu.app.ui.i18n.LanguageManager
import com.jombantu.app.voice.VoiceHelper
import com.jombantu.app.overlay.BannerKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * One-tap screen translation: extracts the visible UI tree via the accessibility
 * service, filters TalkBack/social-feed noise, batch-translates it with the ILMU
 * flash model and renders badges on the passthrough overlay, then speaks the
 * result — including an immediate anti-scam alert when indicators are detected.
 * When the accessibility tree carries no substantial foreign text (text baked
 * into images, photo posts, flyers), a privacy-shield-guarded vision fallback
 * translates the screenshot instead. Per-node LRU translation caching (keyed by
 * text + target language) happens inside IlmuApiClient, so repeated identical
 * screen texts never burn tokens twice.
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

        /**
         * Hides every overlay window (highlight canvas, bubble, panel, top card)
         * before a screenshot is taken so our own UI never pollutes the capture.
         */
        suspend fun hideOverlayForScreenshot()

        /** Restores the overlay windows after the screenshot finished. */
        fun restoreOverlayAfterScreenshot()
    }

    private val appContext = context.applicationContext
    private val apiClient = IlmuApiClient.get(appContext)
    private val voiceHelper = VoiceHelper.get(appContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** Cancel-and-replace: only the LATEST translate/clear request wins. */
    private var activeJob: Job? = null
    private val translationGen = java.util.concurrent.atomic.AtomicLong(0L)

    fun translateCurrentScreen() {
        val myGen = translationGen.incrementAndGet()
        activeJob?.cancel()
        activeJob = scope.launch {
            try {
                executeTranslation(myGen)
            } catch (e: CancellationException) {
                throw e
            }
        }
    }

    private suspend fun executeTranslation(myGen: Long) {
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
                PrivacyShieldState.PAUSED -> {
                    val passwordOrPin = service.lastPauseReason == PrivacyPauseReason.PASSWORD_FIELD ||
                        service.lastPauseReason == PrivacyPauseReason.SENSITIVE_PROMPT ||
                        ElderAccessibilityService.isBankingAssistAllowed(appContext)
                    val pauseMsg = if (passwordOrPin) strings.privacyPausedPasswordOnly else strings.privacyPaused
                    bridge.showBanner(BannerKind.PRIVACY, pauseMsg, false)
                    bridge.speak(pauseMsg)
                }
                else -> {
                    bridge.clearBanner()
                    bridge.speak(strings.translationNoContent)
                }
            }
            return
        }

        val translatable = snapshot.nodes.filter { it.visibleText.isNotBlank() }

        // Scam check across ALL visible screen text BEFORE the foreign-language
        // filter: an English scam SMS while the target is EN (or Chinese scam
        // while target is ZH) must never hide behind "already in your language".
        val localScam = if (translatable.isEmpty()) null else IlmuApiClient.detectLocalScamPatterns(
            translatable.map { it.visibleText },
            language
        )

        // Privacy consent gate BEFORE any screenshot: when consent was revoked,
        // only the local (offline) scam warning may be surfaced — no screenshot
        // is ever captured and no cloud call is ever attempted.
        if (!IlmuApiClient.isPrivacyConsentAccepted(appContext)) {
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
            return
        }

        val foreignNodes = if (translatable.isEmpty()) {
            emptyList()
        } else {
            filterTranslatableNodes(translatable, language)
        }
        val screenHeightPx = realScreenHeightPx()
        val hasBodyText = hasMainBodyAccessibilityTextFromNodes(translatable, screenHeightPx)
        // "Substantial" foreign text requires readable text in the main body
        // area (not just a top header/chapter title above a Canvas-rendered
        // e-book, PDF, or photo flyer) AND enough foreign text to translate.
        val hasSubstantialForeign = hasBodyText && (
            foreignNodes.any { it.visibleText.length >= 20 } ||
                foreignNodes.sumOf { it.visibleText.length } >= 36
            )
        // Readable native page: body text is actually exposed in the
        // accessibility tree and needs no foreign translation — keeps short
        // readable native screens (Clock/Settings/chat) off the screenshot path.
        val nonNoiseNative = translatable.filterNot { isUiChromeOrA11yNoise(it.visibleText) }
        val isReadableNativePage = hasBodyText &&
            foreignNodes.isEmpty() &&
            nonNoiseNative.size >= 2 &&
            nonNoiseNative.sumOf { it.visibleText.length } >= 40

        // Snapshot pre-call window context: results are only rendered/spoken
        // when the user is still on the SAME window in the SAME language.
        val snapPkg = snapshot.packageName
        val snapGen = service.windowGeneration.get()

        suspend fun stillCurrent(): Boolean =
            myGen == translationGen.get() &&
                service.currentForegroundPackage() == snapPkg &&
                service.windowGeneration.get() == snapGen &&
                service.currentShieldState != PrivacyShieldState.PAUSED &&
                LanguageManager.language.value == language

        var localScamAnnounced = false
        try {
            // Surface already-detected offline scam warnings IMMEDIATELY with
            // zero network delay; foreign text can still translate below it.
            if (localScam != null) {
                val warning = "${strings.scamWarningTitle} $localScam"
                bridge.showBanner(BannerKind.SCAM, warning, false)
                bridge.speak(warning)
                localScamAnnounced = true
            }

            if (!hasSubstantialForeign && !isReadableNativePage && localScam == null) {
                if (attemptVisionTranslation(service, language, myGen) { stillCurrent() }) return
            }

            if (foreignNodes.isEmpty()) {
                bridge.showTranslations(emptyList())
                if (localScam != null) {
                    if (!localScamAnnounced) {
                        val warning = "${strings.scamWarningTitle} $localScam"
                        bridge.showBanner(BannerKind.SCAM, warning, false)
                        bridge.speak(warning)
                    }
                    return
                }
                if (translatable.isEmpty()) {
                    bridge.clearBanner()
                    bridge.speak(strings.translationNoContent)
                    return
                }
                val nothingNeeded = alreadyInLanguageNotice(language)
                bridge.showBanner(BannerKind.INSTRUCTION, nothingNeeded, false)
                bridge.speak(nothingNeeded)
                return
            }

            val result = apiClient.translateNodes(foreignNodes, language)
            if (!stillCurrent()) {
                // Clear the "Translating..." loading banner when the user left
                // the page mid-request (unless a newer translation took over).
                if (myGen == translationGen.get()) {
                    bridge.clearBanner()
                }
                return
            }
            // Model scam warning wins; otherwise fall back to the local check
            // computed over ALL visible text (not just foreign nodes). Computed
            // IMMEDIATELY so the empty-result early returns below never
            // discard it.
            val finalScam = result.scamWarning ?: localScam
            if (result.items.isEmpty()) {
                if (finalScam != null) {
                    val warning = "${strings.scamWarningTitle} $finalScam"
                    bridge.showBanner(BannerKind.SCAM, warning, false)
                    if (!localScamAnnounced) bridge.speak(warning)
                    return
                }
                bridge.clearBanner()
                bridge.speak(strings.translationNoContent)
                return
            }

            // Noise-free output: drop items that don't truly need translating,
            // dedupe, then order items top-to-bottom so the card reads like
            // the page itself instead of a jumbled badge wall.
            val cleanItems = result.items
                .filter { needsTranslation(it.originalText, language) }
                .filterNot { it.translatedText.equals(it.originalText, ignoreCase = true) }
                .distinctBy { it.originalText.trim().lowercase() }
                .sortedWith(compareBy({ it.bounds.top / 40 }, { it.bounds.left }))

            if (cleanItems.isEmpty()) {
                bridge.showTranslations(emptyList())
                if (finalScam != null) {
                    val warning = "${strings.scamWarningTitle} $finalScam"
                    bridge.showBanner(BannerKind.SCAM, warning, false)
                    if (!localScamAnnounced) bridge.speak(warning)
                    return
                }
                val nothingNeeded = alreadyInLanguageNotice(language)
                bridge.showBanner(BannerKind.INSTRUCTION, nothingNeeded, false)
                bridge.speak(nothingNeeded)
                return
            }

            // On-screen badges stay crisp: at most 6, preferring compact items
            // so long paragraphs never plaster the screen, restored to natural
            // reading order afterwards.
            val badgeItems = cleanItems
                .sortedBy { it.translatedText.length }
                .take(MAX_OVERLAY_BADGES)
                .sortedWith(compareBy({ it.bounds.top / 40 }, { it.bounds.left }))
            bridge.showTranslations(badgeItems)

            // Interactive scrollable card with the top translated lines so the
            // senior can read them in large print, replay them, or close in one
            // tap. One item shows directly; multiple items get breathing room
            // with numbered entries instead of a cramped bullet wall.
            val summaryHeader = when (language) {
                AppLanguage.ZH -> "🌐 已为您翻译"
                AppLanguage.BM -> "🌐 Diterjemahkan untuk anda"
                AppLanguage.EN -> "🌐 Translated for you"
            }
            val cardItems = cleanItems.take(SUMMARY_CARD_LINES)
            val summaryBody = if (cardItems.size == 1) {
                cardItems.first().translatedText.trim()
            } else {
                cardItems.mapIndexed { index, item ->
                    "${index + 1}. ${item.translatedText.trim()}"
                }.joinToString("\n\n")
            }
            val summaryText = "$summaryHeader\n\n$summaryBody"

            if (finalScam != null) {
                val warning = "${strings.scamWarningTitle} $finalScam"
                bridge.showBanner(BannerKind.SCAM, "$warning\n\n$summaryText", false)
                if (!localScamAnnounced) bridge.speak(warning)
            } else {
                bridge.showBanner(BannerKind.INSTRUCTION, summaryText, false)
                val spokenSeparator = if (language == AppLanguage.ZH) "。 " else ". "
                val spokenPreview = cardItems
                    .take(SPOKEN_PREVIEW_ITEMS)
                    .joinToString(spokenSeparator) { it.translatedText.trim() }
                    .take(SPOKEN_PREVIEW_CHARS)
                bridge.speak(
                    spokenPreview.ifBlank { strings.translationDoneSpoken.format(cleanItems.size) }
                )
            }
        } catch (e: PrivacyConsentRequiredException) {
            if (localScam != null) {
                val warning = "${strings.scamWarningTitle} $localScam"
                bridge.showBanner(BannerKind.SCAM, warning, false)
                if (!localScamAnnounced) bridge.speak(warning)
            } else {
                val consentNotice = when (language) {
                    AppLanguage.ZH -> "请在「设置」页重新开启隐私同意后再使用翻译"
                    AppLanguage.BM -> "Sila aktifkan semula persetujuan privasi di halaman Tetapan sebelum menggunakan terjemahan."
                    AppLanguage.EN -> "Please re-enable the privacy consent on the Setup page before using translation."
                }
                bridge.showBanner(BannerKind.INSTRUCTION, consentNotice, false)
                bridge.speak(consentNotice)
            }
        } catch (e: DailyQuotaExceededException) {
            if (localScam != null) {
                val warning = "${strings.scamWarningTitle} $localScam"
                bridge.showBanner(BannerKind.SCAM, warning, false)
                if (!localScamAnnounced) bridge.speak(warning)
            } else {
                val quotaNotice = when (language) {
                    AppLanguage.ZH -> "今日云端体验名额已满，请稍后再试。密码箱和离线防骗仍可正常使用。"
                    AppLanguage.BM -> "Had penggunaan awan hari ini penuh, sila cuba lagi nanti."
                    AppLanguage.EN -> "Today's cloud demo quota is full — please try again later."
                }
                bridge.showBanner(BannerKind.INSTRUCTION, quotaNotice, false)
                bridge.speak(quotaNotice)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (localScam != null) {
                val warning = "${strings.scamWarningTitle} $localScam"
                bridge.showBanner(BannerKind.SCAM, warning, false)
                if (!localScamAnnounced) bridge.speak(warning)
            } else {
                bridge.clearBanner()
                bridge.speak(strings.translationFailed)
            }
        }
    }

    /**
     * Vision fallback for image-embedded text (Facebook photo posts, WhatsApp
     * flyers, photo notices): captures a privacy-shield-guarded screenshot and
     * asks the vision model to translate any foreign text. Returns true when a
     * result (or scam alert) was shown and the caller must stop; false when the
     * caller should continue with the normal accessibility-text path.
     * [isStillCurrent] aborts rendering when the user left the window,
     * switched language, or a newer translation request replaced this one.
     */
    private suspend fun attemptVisionTranslation(
        service: ElderAccessibilityService,
        language: AppLanguage,
        myGen: Long,
        isStillCurrent: suspend () -> Boolean
    ): Boolean {
        try {
            // captureCompressedScreenshotBase64 enforces the strict Privacy
            // Shield and NEVER captures banking/password screens (returns null).
            val jpegBase64 = service.captureCompressedScreenshotBase64(
                hideOverlayFirst = { bridge.hideOverlayForScreenshot() },
                restoreOverlayAfter = { bridge.restoreOverlayAfterScreenshot() }
            ) ?: return false

            val (translatedText, scamWarning) = apiClient.translateScreenshot(jpegBase64, language)
            if (!isStillCurrent()) {
                if (myGen == translationGen.get()) {
                    bridge.clearBanner()
                }
                return true
            }
            if (scamWarning != null) {
                val strings = com.jombantu.app.ui.i18n.stringsFor(language)
                val warning = "${strings.scamWarningTitle} $scamWarning"
                bridge.showBanner(BannerKind.SCAM, warning, false)
                bridge.speak(warning)
                return true
            }
            if (translatedText.isNotBlank()) {
                bridge.showTranslations(emptyList())
                val summaryHeader = when (language) {
                    AppLanguage.ZH -> "🌐 已为您翻译"
                    AppLanguage.BM -> "🌐 Diterjemahkan untuk anda"
                    AppLanguage.EN -> "🌐 Translated for you"
                }
                bridge.showBanner(
                    BannerKind.INSTRUCTION,
                    "$summaryHeader\n\n$translatedText",
                    false
                )
                bridge.speak(translatedText.take(SPOKEN_PREVIEW_CHARS))
                return true
            }
            return false
        } catch (e: DailyQuotaExceededException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: PrivacyConsentRequiredException) {
            throw e
        } catch (e: Exception) {
            // Vision unavailable (offline, API < 30, FLAG_SECURE screen): fall
            // back smoothly to the normal accessibility-text behavior.
            return false
        }
    }

    private fun realScreenHeightPx(): Int {
        val wm = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            wm.maximumWindowMetrics.bounds.height()
        } else {
            @Suppress("DEPRECATION")
            val metrics = android.util.DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(metrics)
            metrics.heightPixels
        }
    }

    private fun alreadyInLanguageNotice(language: AppLanguage): String = when (language) {
        AppLanguage.ZH -> "这个页面的文字已经是中文了，不需要翻译。"
        AppLanguage.BM -> "Teks di halaman ini sudah difahami, tiada terjemahan diperlukan."
        AppLanguage.EN -> "This screen's text is already in your language, no translation needed."
    }

    companion object {
        private const val MAX_OVERLAY_BADGES = 6
        private const val SUMMARY_CARD_LINES = 8
        private const val MAX_TRANSLATABLE_NODES = 16
        private const val SPOKEN_PREVIEW_ITEMS = 3
        private const val SPOKEN_PREVIEW_CHARS = 180

        fun needsTranslation(text: String, target: AppLanguage): Boolean =
            IlmuApiClient.needsTranslation(text, target)

        // ------------------------------------------------------------------
        // Pure-Kotlin noise filter (no Android dependencies on purpose so JVM
        // unit tests exercise it directly).
        // ------------------------------------------------------------------

        /** Pre-lowercased TalkBack / social-app chrome phrases (substring match). */
        private val A11Y_CHROME_PHRASES = listOf(
            // Chinese screen-reader / social feed boilerplate
            "点按两次", "双击", "按住可显示", "显示心情栏", "留下心情", "次心情",
            "的头像", "未读快拍", "评论按钮", "的评论", "点赞按钮", "赞了", "踩了",
            "回复给", "查看留下心情",
            // English social-app chrome
            "double-tap", "double tap", "hold to show", "mood bar", "left moods",
            "view users who left", "unread story", "profile picture", "'s avatar",
            "comment button", "like button", "dislike ", "reply to ",
            // Malay screen-reader chrome
            "ketik dua kali", "tahan untuk", "gambar profil", "butang komen", "butang suka"
        ).map { it.lowercase() }

        /** Standalone social chrome words — exact trimmed match only. */
        private val SOCIAL_STANDALONE_WORDS = setOf(
            "回复", "展开", "更多", "关注", "已关注", "加入", "分享", "赞", "踩",
            "由新到旧", "由旧到新", "最相关",
            "查看1条回复", "发表公开评论...", "写评论..."
        ).map { it.lowercase() }

        /** Pure relative timestamps / social counters, e.g. "33分钟", "13次分享", "5 likes". */
        private val RELATIVE_TIME_OR_COUNT_REGEX = Regex(
            """^\d+\s*(秒|分钟|分|小时|天|周|个月|年|次分享|次心情|次赞|条回复|条评论|人赞|min|mins|hr|hrs|h|m|d|w|shares?|likes?|comments?|replies?)\s*$""",
            RegexOption.IGNORE_CASE
        )

        /** Opening verbs that mark a long contentDescription as a TalkBack wrapper. */
        private val UI_ACTION_VERBS = listOf(
            "double-tap", "double tap", "tap ", "hold ", "press ", "click ",
            "swipe", "scroll",
            "点按", "双击", "按住", "长按", "滑动",
            "ketik", "tahan", "ketuk"
        ).map { it.lowercase() }

        /**
         * True for screen-reader (TalkBack) descriptions and social-feed UI
         * chrome that must NEVER pollute a translation: "double-tap to like"
         * hints, avatars, unread stories, pure relative timestamps/counters
         * ("33分钟", "13次分享") and standalone social buttons ("回复", "展开").
         *
         * Deliberately does NOT block real functional labels ("Settings",
         * "Bills", "账单", "Pay", "转账") — only social feed noise and TalkBack
         * boilerplate.
         */
        internal fun isUiChromeOrA11yNoise(text: String): Boolean {
            val trimmed = text.trim()
            if (trimmed.length <= 1) return true

            // Symbols/punctuation-only strings ("•", "—", "***") carry no words.
            if (trimmed.replace(Regex("[\\s\\p{P}\\p{S}]"), "").isEmpty()) return true

            if (RELATIVE_TIME_OR_COUNT_REGEX.matches(trimmed)) return true

            val lower = trimmed.lowercase()
            if (A11Y_CHROME_PHRASES.any { lower.contains(it) }) return true
            if (SOCIAL_STANDALONE_WORDS.any { it.equals(lower, ignoreCase = true) }) return true
            return false
        }

        /**
         * True when the Accessibility Tree exposes readable body text inside
         * the central content area (below the top app/chapter bar and above the
         * bottom footer/nav bar). Canvas-rendered e-book readers, PDF viewers,
         * comics, and photo flyers often expose ONLY a top title bar (>20 chars)
         * and bottom page number — returning false here routes them cleanly to
         * the privacy-shield-guarded Vision translator for full-page coverage.
         */
        internal fun hasMainBodyAccessibilityText(
            entries: List<Triple<String, Int, Int>>,
            screenHeightPx: Int
        ): Boolean {
            if (entries.isEmpty()) return false
            val height = screenHeightPx.coerceAtLeast(1)
            val contentTop = (height * 0.14f).toInt()
            val contentBottom = (height * 0.88f).toInt()

            val bodyTexts = entries.mapNotNull { (raw, top, bottom) ->
                val text = raw.trim()
                if (text.isBlank() || isUiChromeOrA11yNoise(text)) return@mapNotNull null
                if (!text.any { it.isLetter() }) return@mapNotNull null
                if (bottom > contentTop && top < contentBottom) text else null
            }
            if (bodyTexts.isEmpty()) return false
            val totalChars = bodyTexts.sumOf { it.length }
            return (bodyTexts.size >= 2 && totalChars >= 30) || bodyTexts.any { it.length >= 60 }
        }

        internal fun hasMainBodyAccessibilityTextFromNodes(
            nodes: List<UiNodeItem>,
            screenHeightPx: Int
        ): Boolean = hasMainBodyAccessibilityText(
            nodes.map { Triple(it.visibleText, it.bounds.top, it.bounds.bottom) },
            screenHeightPx
        )

        /**
         * Pre-API node filter: drops TalkBack/social chrome, dedupes repeated
         * labels (keeping the first, usually topmost, node), keeps only text
         * that truly needs translating, prefers real rendered text over verbose
         * contentDescription wrappers, and caps the batch to the 16 most
         * meaningful nodes — re-sorted top-to-bottom in screen reading order
         * so the summary card reads naturally.
         */
        internal fun filterTranslatableNodes(
            nodes: List<UiNodeItem>,
            language: AppLanguage
        ): List<UiNodeItem> {
            val noiseFree = nodes.filterNot { isUiChromeOrA11yNoise(it.visibleText) }

            val deduped = noiseFree.distinctBy { it.visibleText.trim().lowercase() }

            val foreign = deduped.filter { needsTranslation(it.visibleText, language) }

            // Real rendered text beats contentDescription-only nodes: a long
            // TalkBack wrapper (>80 chars starting with an action verb) or a
            // desc that merely repeats an already-kept text adds noise, not
            // information.
            val keptTexts = foreign.map { it.text.trim() }.filter { it.isNotEmpty() }
            val meaningful = foreign.filter { node ->
                if (node.text.isNotBlank()) return@filter true
                val desc = node.contentDesc.trim()
                val isTalkBackWrapper = desc.length > 80 &&
                    UI_ACTION_VERBS.any { verb -> desc.lowercase().startsWith(verb) }
                val repeatsKeptText = keptTexts.any { desc.contains(it) }
                !(isTalkBackWrapper || repeatsKeptText)
            }

            return meaningful
                .sortedByDescending { it.visibleText.trim().length }
                .take(MAX_TRANSLATABLE_NODES)
                .sortedWith(compareBy({ it.bounds.top / 40 }, { it.bounds.left }))
        }
    }

    fun clearTranslation() {
        // Cancel-and-replace: bump the generation so any in-flight translation
        // aborts before rendering, then clear visuals SYNCHRONOUSLY — never
        // queued behind a long-running network job.
        translationGen.incrementAndGet()
        activeJob?.cancel()
        activeJob = null
        voiceHelper.stopSpeaking()
        bridge.clearTranslations()
        bridge.clearBanner()
    }

    fun shutdown() {
        scope.cancel()
    }
}
