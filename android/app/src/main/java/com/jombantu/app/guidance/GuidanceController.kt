package com.jombantu.app.guidance

import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.view.WindowManager
import com.jombantu.app.accessibility.ElderAccessibilityService
import com.jombantu.app.accessibility.PrivacyPauseReason
import com.jombantu.app.accessibility.PrivacyShieldState
import com.jombantu.app.api.IlmuApiClient
import com.jombantu.app.model.GuidanceStatus
import com.jombantu.app.model.GuidanceStepResult
import com.jombantu.app.overlay.BannerKind
import com.jombantu.app.overlay.BubbleVisualState
import com.jombantu.app.ui.i18n.AppLanguage
import com.jombantu.app.ui.i18n.LanguageManager
import com.jombantu.app.voice.VoiceHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Event-driven multi-step guidance state machine.
 *
 * Coordinates ElderAccessibilityService + IlmuApiClient + VoiceHelper + the
 * overlay bridge. Token protection: a 1200ms debounce after user interaction,
 * a screenSignature cache so identical screens never re-query the model, and
 * a hard cap of 12 steps per goal. The UI-tree plan is the primary path; when
 * the tree lacks meaningful labels the controller falls back to a vision step
 * (normalized [ymin, xmin, ymax, xmax] boxes mapped to real screen pixels).
 */
class GuidanceController(
    context: Context,
    private val overlay: OverlayBridge
) {
    companion object {
        private const val MAX_STEPS = 12
        private const val DEBOUNCE_MS = 650L
        private const val EVENT_POLL_MS = 200L

        /** Cap on the total debounce wait from the first pending event. */
        private const val MAX_DEBOUNCE_WAIT_MS = 1_500L

        /** Minimum interval between zero-token local screen-diff checks. */
        private const val CONTENT_DIFF_INTERVAL_MS = 650L

        /** Max cloud TTS wait during live guidance before instant local TTS fallback. */
        private const val GUIDANCE_TTS_MAX_CLOUD_WAIT_MS = 3_200L

        /** Abandoned guidance sessions auto-stop after this idle period. */
        private const val SESSION_IDLE_TIMEOUT_MS = 180_000L

        /**
         * Pure-Kotlin structural screen diff: returns true when visible screen
         * labels changed substantially enough to indicate a real page or tab
         * transition (e.g., Facebook Home -> Profile inside a single Activity),
         * while ignoring minor in-place churn like rotating ad banners or search
         * tickers (where most visible labels remain identical).
         */
        fun hasSubstantialScreenChange(
            previousLabels: Set<String>,
            currentLabels: Set<String>
        ): Boolean {
            if (previousLabels.isEmpty() || currentLabels.isEmpty()) return false
            val unionSize = (previousLabels + currentLabels).size
            if (unionSize == 0) return false
            val sharedSize = previousLabels.intersect(currentLabels).size
            val diffCount = unionSize - sharedSize
            val changedRatio = diffCount.toDouble() / unionSize.toDouble()
            return changedRatio >= 0.38 && diffCount >= 4
        }
    }

    interface OverlayBridge {
        fun showHighlight(rect: Rect, label: String)
        fun clearHighlight()
        /** [isLoading] hides the action bar while a request is in flight. */
        fun showBanner(kind: BannerKind, text: String, isLoading: Boolean = false)
        fun clearBanner()
        fun updateBubbleState(state: BubbleVisualState)
        suspend fun hideOverlayForScreenshot()
        fun restoreOverlayAfterScreenshot()
    }

    private val appContext = context.applicationContext
    private val apiClient = IlmuApiClient.get(appContext)
    private val voiceHelper = VoiceHelper.get(appContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val stateMutex = Mutex()

    /** Serializes step planning so rapid "Next" taps and event pumps never race. */
    private val pumpMutex = Mutex()

    @Volatile private var activeGoal: String? = null
    @Volatile private var completedSteps = mutableListOf<String>()
    @Volatile private var stepCount = 0
    @Volatile private var lastScreenSignature: String? = null
    @Volatile private var visionFailed = false
    @Volatile private var earlyFinishVoiceRequested = false
    @Volatile private var privacyPauseAnnounced = false

    /** Last interaction time whose effects (highlight clearing) we handled. */
    @Volatile private var lastHandledInteractionAt = 0L
    @Volatile private var lastHighlightRect: Rect? = null
    @Volatile private var lastHighlightLabel: String? = null

    /** De-duplication state so dynamic screens never loop the same speech. */
    @Volatile private var lastSpokenInstruction: String? = null
    @Volatile private var lastGuidedPackage: String? = null
    @Volatile private var lastTargetNodeId: Int? = null

    /**
     * Signature of the last guided target: package + screen signature + target
     * text + quantized rect. Matching on this (rather than the transient node
     * id alone) keeps dynamic-screen refresh silent while still letting a NEW
     * step on a DIFFERENT screen with the same node id speak fresh.
     */
    @Volatile private var lastTargetSignature: String? = null
    @Volatile private var lastTargetScreenSignature: String? = null
    /** Stable element key (pkg + label + quantized rect), immune to rotating ad banners elsewhere on screen. */
    @Volatile private var lastTargetElementKey: String? = null
    /** Visible labels of the last guided screen for zero-token structural page-change detection. */
    @Volatile private var lastGuidedScreenLabels: Set<String> = emptySet()

    /** Cross-app session drift guard: the app this guidance session belongs to. */
    @Volatile private var sessionTargetPackage: String? = null
    @Volatile private var sessionLastActivityAt: Long = 0L

    private var loopJob: Job? = null
    private var voiceCaptureJob: Job? = null
    private var activePlanJob: Job? = null
    private val sessionToken = java.util.concurrent.atomic.AtomicLong(0L)

    val isGuidanceActive: Boolean
        get() = activeGoal != null

    val isRecordingVoiceGoal: Boolean
        get() = voiceCaptureJob?.isActive == true && voiceHelper.isCurrentlyRecording()

    fun finishVoiceGoalEarly() {
        earlyFinishVoiceRequested = true
    }

    // ------------------------------------------------------------------
    // Public API
    // ------------------------------------------------------------------

    /** Starts a guidance loop for [goal] (language-neutral English goal text). */
    fun startGuidance(goal: String) {
        val myToken = sessionToken.incrementAndGet()
        scope.launch {
            stateMutex.withLock {
                activeGoal = goal
                completedSteps = mutableListOf()
                stepCount = 0
                lastScreenSignature = null
                lastHighlightRect = null
                lastHighlightLabel = null
                lastSpokenInstruction = null
                lastGuidedPackage = null
                lastTargetNodeId = null
                lastTargetSignature = null
                lastTargetScreenSignature = null
                lastTargetElementKey = null
                lastGuidedScreenLabels = emptySet()
                sessionTargetPackage = null
                sessionLastActivityAt = System.currentTimeMillis()
                visionFailed = false
                privacyPauseAnnounced = false
                activePlanJob?.cancel()
                activePlanJob = null
            }
            // No clearBanner() here: the "Heard: ..." feedback card must survive
            // until the first step result replaces it in place.
            overlay.updateBubbleState(BubbleVisualState.THINKING)
            if (myToken != sessionToken.get()) return@launch
            beginEventLoop()
            pumpOnce(force = true)
        }
    }

    /**
     * Manual next-step trigger from the interactive top card's "⏭ Next" button:
     * forces an immediate fresh plan, bypassing the debounce/screen-signature
     * cache so the senior never waits after tapping a button.
     */
    fun triggerNextStepManually() {
        if (activeGoal == null) return
        scope.launch {
            pumpOnce(force = true)
        }
    }

    /**
     * Explicit completion triggered by the user tapping "✓ Done" on the
     * floating guidance card: immediately stops the guidance loop, cancels any
     * in-flight step planning, clears the red highlight box, and displays a
     * celebratory completion card until the user manually taps Close.
     */
    fun markCompletedByUser() {
        val myToken = sessionToken.incrementAndGet()
        voiceCaptureJob?.cancel()
        voiceCaptureJob = null
        earlyFinishVoiceRequested = false
        loopJob?.cancel()
        loopJob = null
        activePlanJob?.cancel()
        activePlanJob = null
        activeGoal = null
        scope.launch {
            stateMutex.withLock {
                activeGoal = null
                completedSteps = mutableListOf()
                stepCount = 0
                lastScreenSignature = null
                lastHighlightRect = null
                lastHighlightLabel = null
                lastSpokenInstruction = null
                lastGuidedPackage = null
                lastTargetNodeId = null
                lastTargetSignature = null
                lastTargetScreenSignature = null
                lastTargetElementKey = null
                lastGuidedScreenLabels = emptySet()
                loopJob?.cancel()
                loopJob = null
                activePlanJob?.cancel()
                activePlanJob = null
            }
            voiceHelper.cancelRecording()
            overlay.clearHighlight()
            overlay.updateBubbleState(BubbleVisualState.IDLE)
            if (myToken != sessionToken.get()) return@launch
            val strings = currentStrings()
            overlay.showBanner(BannerKind.INSTRUCTION, "🎉 ${strings.guidanceDone}", isLoading = false)
            speak(strings.guidanceDone, fastGuidance = true)
        }
    }

    /**
     * Records voice goal via ilmu-asr-v4.2 (VoiceHelper) and starts guidance.
     * Preset-goal buttons avoid this path when the room is noisy.
     */
    fun startVoiceGoalCapture() {
        // Cancel any previous lingering capture job cleanly so repeated taps always work!
        voiceCaptureJob?.cancel()
        voiceHelper.cancelRecording()
        earlyFinishVoiceRequested = false

        // Kill any running guidance session BEFORE recording so an old red
        // highlight box can never pop back up mid-recording of a new command.
        sessionToken.incrementAndGet()
        loopJob?.cancel()
        loopJob = null
        activePlanJob?.cancel()
        activePlanJob = null
        activeGoal = null
        lastHighlightRect = null
        lastHighlightLabel = null

        val strings = currentStrings()
        voiceHelper.stopSpeaking()
        overlay.clearHighlight()
        overlay.updateBubbleState(BubbleVisualState.LISTENING)
        overlay.showBanner(BannerKind.INSTRUCTION, "🎤 ${strings.guidanceListeningForGoal}", isLoading = true)
        voiceCaptureJob = scope.launch {
            // Brief 150ms settle after stopping TTS so audio focus releases cleanly
            delay(150)
            val file = voiceHelper.startRecording()
            if (file == null) {
                overlay.updateBubbleState(BubbleVisualState.IDLE)
                overlay.clearBanner()
                speak(strings.errorGeneric)
                return@launch
            }
            // Give seniors up to 15 seconds to speak comfortably, with gentle auto-stop
            // after 2.2s of silence once speech is detected (or tap red bubble anytime).
            // 600 detects real speech AND refreshes the silence timer, so
            // soft-spoken seniors (amplitude 600-1000) are never cut off early.
            // An explicit bubble tap to finish accepts quieter speech (>= 250):
            // only true dead silence (< 250) is dropped.
            val maxRecordMs = 15_000L
            val silenceStopMs = 2_200L
            val speechAmpThreshold = 600
            val manualStopAmpThreshold = 250
            val startedAt = System.currentTimeMillis()
            var speechDetected = false
            var peakAmplitude = 0
            var lastSpeechAt = startedAt
            while (scope.isActive && !earlyFinishVoiceRequested) {
                val now = System.currentTimeMillis()
                val elapsed = now - startedAt
                if (elapsed >= maxRecordMs) break

                val amp = voiceHelper.currentMaxAmplitude()
                if (amp > peakAmplitude) peakAmplitude = amp
                if (amp >= speechAmpThreshold) {
                    speechDetected = true
                    lastSpeechAt = now
                }
                if (speechDetected && elapsed >= 2200L && (now - lastSpeechAt) >= silenceStopMs) {
                    break
                }

                val remainSec = ((maxRecordMs - elapsed + 999L) / 1000L).coerceAtLeast(1L)
                overlay.showBanner(
                    BannerKind.INSTRUCTION,
                    "🎤 ${strings.guidanceListeningForGoal} (${remainSec}s · ${strings.guidanceTapBubbleToSend})",
                    isLoading = true
                )
                delay(250)
            }
            // Early-finish tap: the user explicitly asked to send, so quiet
            // speech counts too (peak >= 250); only dead silence is dropped.
            // A silent auto-timeout still requires the full 600 threshold.
            val userRequestedFinish = earlyFinishVoiceRequested && peakAmplitude >= manualStopAmpThreshold
            if (!speechDetected && !userRequestedFinish) {
                // User never spoke: skip uploading silent audio to ASR entirely.
                voiceHelper.cancelRecording()
                overlay.updateBubbleState(BubbleVisualState.IDLE)
                val noVoiceText = when (LanguageManager.language.value) {
                    AppLanguage.ZH -> "未检测到您的声音，请点击悬浮球后再说出完整指令（例如：帮我缴电费、翻译页面）"
                    AppLanguage.BM -> "Tiada suara dikesan. Tekan butang lagi dan sebut arahan penuh anda (contoh: bantu saya bayar bil)."
                    AppLanguage.EN -> "No voice detected. Tap the bubble again and say your full request (e.g., help me pay my bill)."
                }
                overlay.showBanner(BannerKind.INSTRUCTION, noVoiceText)
                speak(noVoiceText)
                return@launch
            }
            overlay.updateBubbleState(BubbleVisualState.THINKING)
            overlay.showBanner(BannerKind.INSTRUCTION, "⏳ ${strings.assistantThinking}", isLoading = true)
            val transcribeResult = voiceHelper.stopRecordingAndTranscribeDetailed()
            val spoken = when (transcribeResult) {
                is com.jombantu.app.voice.TranscribeResult.Success -> transcribeResult.text
                is com.jombantu.app.voice.TranscribeResult.ConsentRequired -> {
                    showConsentRevokedNotice()
                    return@launch
                }
                is com.jombantu.app.voice.TranscribeResult.NetworkError -> {
                    overlay.updateBubbleState(BubbleVisualState.IDLE)
                    val netErr = when (LanguageManager.language.value) {
                        AppLanguage.ZH -> "语音识别暂时连接不上网络，请检查网络后再试。"
                        AppLanguage.BM -> "Perkhidmatan suara tidak dapat disambungkan — semak sambungan internet anda."
                        AppLanguage.EN -> "Voice recognition could not connect right now — please check your internet."
                    }
                    overlay.showBanner(BannerKind.INSTRUCTION, netErr, isLoading = false)
                    speak(netErr)
                    return@launch
                }
                is com.jombantu.app.voice.TranscribeResult.Empty -> {
                    overlay.updateBubbleState(BubbleVisualState.IDLE)
                    overlay.showBanner(BannerKind.INSTRUCTION, strings.guidanceVoiceNotHeard)
                    speak(strings.guidanceVoiceNotHeard)
                    return@launch
                }
            }
            if (VoiceHelper.isLikelySilenceOrIncomplete(spoken)) {
                // ASR hallucination / bare greeting: never launch a bogus session.
                overlay.updateBubbleState(BubbleVisualState.IDLE)
                val incompleteText = when (LanguageManager.language.value) {
                    AppLanguage.ZH -> "未收到完整指令（刚才听到：「$spoken」）。请再说一次您想做什么，例如「帮我缴电费」或「翻译屏幕」。"
                    AppLanguage.BM -> "Arahan belum lengkap (didengar: \"$spoken\"). Sila sebut semula apa yang anda mahu buat, contohnya \"bantu saya bayar bil\"."
                    AppLanguage.EN -> "That doesn't sound like a complete instruction (heard: \"$spoken\"). Please say what you'd like to do, e.g. \"help me pay my bill\"."
                }
                overlay.showBanner(BannerKind.INSTRUCTION, incompleteText)
                speak(incompleteText)
                return@launch
            }
            // Reassuring immediate feedback: the senior knows they were heard
            // before the model starts looking at the screen.
            overlay.showBanner(BannerKind.INSTRUCTION, heardFeedback(spoken), isLoading = true)
            startGuidance(spoken)
        }
    }

    private fun heardFeedback(spoken: String): String =
        when (LanguageManager.language.value) {
            AppLanguage.ZH -> "已听懂：「$spoken」\n正在为您看屏幕找下一步…"
            AppLanguage.BM -> "Difahami: \"$spoken\"\nSedang mencari langkah seterusnya…"
            AppLanguage.EN -> "Heard: \"$spoken\"\nLooking at the screen for your next step…"
        }

    /** Explains the current screen directly without entering step-by-step guidance or saying "Done". */
    fun explainCurrentScreen() {
        val myToken = sessionToken.incrementAndGet()
        voiceCaptureJob?.cancel()
        voiceCaptureJob = null
        scope.launch {
            stateMutex.withLock {
                activeGoal = null
                completedSteps = mutableListOf()
                stepCount = 0
                lastScreenSignature = null
                lastHighlightRect = null
                lastHighlightLabel = null
                lastSpokenInstruction = null
                lastGuidedPackage = null
                lastTargetNodeId = null
                lastTargetSignature = null
                lastTargetScreenSignature = null
                lastTargetElementKey = null
                lastGuidedScreenLabels = emptySet()
                loopJob?.cancel()
                loopJob = null
                activePlanJob?.cancel()
                activePlanJob = null
            }
            voiceHelper.stopSpeaking()
            overlay.clearHighlight()

            val strings = currentStrings()
            val service = ElderAccessibilityService.instance
            if (service == null) {
                speak(strings.guidanceNeedsAccessibility)
                return@launch
            }
            service.refreshShieldStateLive()
            if (service.currentShieldState == PrivacyShieldState.PAUSED) {
                val pauseMsg = privacyPauseMessage(service, strings)
                overlay.showBanner(BannerKind.PRIVACY, pauseMsg)
                speak(pauseMsg)
                return@launch
            }

            val loadingText = when (LanguageManager.language.value) {
                AppLanguage.ZH -> "👀 正在帮您看这个页面…"
                AppLanguage.BM -> "👀 Sedang meneliti halaman ini…"
                AppLanguage.EN -> "👀 Reading this screen for you…"
            }
            overlay.showBanner(BannerKind.INSTRUCTION, loadingText, isLoading = true)

            val snapshot = service.captureScreenSnapshot()
            if (snapshot == null) {
                if (myToken != sessionToken.get()) return@launch
                if (service.currentShieldState == PrivacyShieldState.PAUSED) {
                    val pauseMsg = privacyPauseMessage(service, strings)
                    overlay.showBanner(BannerKind.PRIVACY, pauseMsg)
                    speak(pauseMsg)
                } else {
                    overlay.clearBanner()
                    speak(strings.guidanceNoScreen)
                }
                return@launch
            }

            val language = LanguageManager.language.value
            // Offline-first scam check BEFORE any cloud call so Explain Screen
            // still catches high-risk scams immediately even when offline or
            // when cloud privacy consent is revoked.
            val localScam = IlmuApiClient.detectLocalScamPatterns(
                snapshot.nodes.map { it.visibleText },
                language
            )
            if (localScam != null) {
                if (myToken != sessionToken.get()) return@launch
                val warnText = "${strings.scamWarningTitle} $localScam"
                overlay.showBanner(BannerKind.SCAM, warnText, isLoading = false)
                speak(warnText)
                return@launch
            }

            // Consent gate BEFORE any fallback screenshot so Offline-Only mode
            // never triggers a local screen capture when explaining an image page.
            if (!IlmuApiClient.isPrivacyConsentAccepted(appContext)) {
                if (myToken != sessionToken.get()) return@launch
                showConsentRevokedNotice()
                return@launch
            }

            try {
                val snapGen = service.windowGeneration.get()
                val snapPkg = snapshot.packageName
                val meaningful = snapshot.nodes.count { it.visibleText.isNotBlank() }
                val hasBodyText = com.jombantu.app.translation.ScreenTranslator
                    .hasMainBodyAccessibilityTextFromNodes(snapshot.nodes, realScreenBounds().height())
                val (explanation, scamWarning) = if (meaningful >= 2 && hasBodyText) {
                    apiClient.explainScreen(snapshot.nodes, language)
                } else {
                    val shot = service.captureCompressedScreenshotBase64(
                        hideOverlayFirst = { overlay.hideOverlayForScreenshot() },
                        restoreOverlayAfter = { overlay.restoreOverlayAfterScreenshot() }
                    )
                    if (shot != null) apiClient.explainScreenVision(shot, language)
                    else apiClient.explainScreen(snapshot.nodes, language)
                }

                if (myToken != sessionToken.get()) return@launch
                // Stale-window guard: never explain a screen the user already left.
                if (!isResultStillValid(myToken, snapPkg, snapGen, language, service)) return@launch
                if (scamWarning != null) {
                    val warnText = "${strings.scamWarningTitle} $scamWarning"
                    overlay.showBanner(BannerKind.SCAM, warnText)
                    speak("$warnText $explanation")
                } else if (explanation.isNotBlank()) {
                    overlay.showBanner(BannerKind.INSTRUCTION, explanation)
                    speak(explanation)
                } else {
                    overlay.clearBanner()
                    speak(strings.guidanceNoScreen)
                }
            } catch (e: com.jombantu.app.api.PrivacyConsentRequiredException) {
                if (myToken != sessionToken.get()) return@launch
                showConsentRevokedNotice()
            } catch (e: com.jombantu.app.api.DailyQuotaExceededException) {
                if (myToken != sessionToken.get()) return@launch
                showQuotaExceededNotice()
            } catch (e: Exception) {
                android.util.Log.e("JomBantuGuidance", "explainCurrentScreen failed", e)
                if (myToken != sessionToken.get()) return@launch
                overlay.clearBanner()
                speak(strings.errorGeneric)
            }
        }
    }

    /** Synchronously cancels any active guidance loop without wiping a newly shown banner. */
    fun cancelActiveGuidanceOnly() {
        sessionToken.incrementAndGet()
        voiceCaptureJob?.cancel()
        voiceCaptureJob = null
        earlyFinishVoiceRequested = false
        activeGoal = null
        lastHighlightRect = null
        lastHighlightLabel = null
        loopJob?.cancel()
        loopJob = null
        activePlanJob?.cancel()
        activePlanJob = null
        voiceHelper.cancelRecording()
        overlay.clearHighlight()
        overlay.updateBubbleState(BubbleVisualState.IDLE)
    }

    /** Clears all guidance visuals and stops the active loop. */
    fun stopGuidance(showNotice: Boolean = true) {
        val myToken = sessionToken.incrementAndGet()
        voiceCaptureJob?.cancel()
        voiceCaptureJob = null
        earlyFinishVoiceRequested = false
        loopJob?.cancel()
        activePlanJob?.cancel()
        activeGoal = null
        scope.launch {
            stateMutex.withLock {
                activeGoal = null
                completedSteps = mutableListOf()
                stepCount = 0
                lastScreenSignature = null
                lastHighlightRect = null
                lastHighlightLabel = null
                lastSpokenInstruction = null
                lastGuidedPackage = null
                lastTargetNodeId = null
                lastTargetSignature = null
                lastTargetScreenSignature = null
                lastTargetElementKey = null
                lastGuidedScreenLabels = emptySet()
                loopJob?.cancel()
                loopJob = null
                activePlanJob?.cancel()
                activePlanJob = null
            }
            voiceHelper.cancelRecording()
            overlay.clearHighlight()
            overlay.clearBanner()
            overlay.updateBubbleState(BubbleVisualState.IDLE)
            if (showNotice && myToken == sessionToken.get()) {
                speak(currentStrings().guidanceStopped)
            }
        }
    }

    fun shutdown() {
        sessionToken.incrementAndGet()
        loopJob?.cancel()
        voiceCaptureJob?.cancel()
        activePlanJob?.cancel()
        voiceHelper.cancelRecording()
        scope.cancel()
    }

    // ------------------------------------------------------------------
    // Event loop
    // ------------------------------------------------------------------

    /**
     * True for launcher/home/recents and other transient system packages: a
     * session started on the launcher waits for the first real app, and these
     * packages never count as "the user switched to an unrelated app".
     */
    private fun isLauncherOrSystemTransient(pkg: String): Boolean {
        if (ElderAccessibilityService.isTransientSystemOverlayPackage(pkg)) return true
        val lower = pkg.lowercase()
        return lower.contains("launcher") ||
            lower.contains("home") && !lower.contains("whatsapp") ||
            lower.contains("recents") ||
            lower.contains("permissioncontroller") ||
            lower.contains("documentsui") ||
            lower.contains("packageinstaller") ||
            lower.contains("chooser") ||
            lower.contains("com.android.settings.intents") ||
            lower.contains("media") && lower.endsWith(".photos") ||
            lower.contains("camera") && lower.contains("com.android.")
    }

    /**
     * Guard for ALL async results: after a suspending API/vision call, the
     * session token, live shield state, foreground package, window generation
     * and app language must ALL still match the pre-call snapshot — otherwise
     * the result belongs to a stale screen and must never be drawn or spoken.
     */
    private fun isResultStillValid(
        myToken: Long,
        snapPkg: String,
        snapGen: Long,
        snapLang: AppLanguage,
        service: ElderAccessibilityService
    ): Boolean {
        if (myToken != sessionToken.get()) return false
        service.refreshShieldStateLive()
        if (service.currentShieldState == PrivacyShieldState.PAUSED) return false
        if (service.currentForegroundPackage() != snapPkg) return false
        if (service.windowGeneration.get() != snapGen) return false
        if (LanguageManager.language.value != snapLang) return false
        return true
    }

    /**
     * Clears the stale highlight box when the user scrolls vertically so the
     * red box never floats over scrolled-away content.
     */
    fun onUserScrolled() {
        overlay.clearHighlight()
        lastHighlightRect = null
        lastHighlightLabel = null
    }

    /**
     * Watches REAL user interactions (window switches, taps, tab selections,
     * pane changes, and non-carousel vertical scrolls), PLUS a lightweight
     * zero-token local screen-diff fallback for single-Activity apps (like
     * Facebook's Litho bottom tabs) that switch entire screens via plain
     * TYPE_WINDOW_CONTENT_CHANGED. Rotating ad carousels and search tickers
     * change <20% of labels and are ignored completely, while real tab/page
     * transitions immediately stop stale speech, clear the old red box, and
     * plan the next step.
     */
    private fun beginEventLoop() {
        loopJob?.cancel()
        loopJob = scope.launch {
            var lastSeenInteractionAt = ElderAccessibilityService.instance?.lastInteractionEventAt ?: 0L
            var lastSeenContentAt = ElderAccessibilityService.instance?.lastWindowEventAt ?: 0L
            var lastContentDiffCheckAt = 0L
            var didPostLoadRetry = false
            while (isActive && activeGoal != null) {
                val service = ElderAccessibilityService.instance
                if (service == null) {
                    delay(EVENT_POLL_MS * 2)
                    continue
                }
                if (service.isTransientOverlayInFront()) {
                    delay(EVENT_POLL_MS)
                    continue
                }
                val now = System.currentTimeMillis()
                val interactionAt = service.lastInteractionEventAt
                val contentAt = service.lastWindowEventAt
                val shouldPostLoadRetry = !didPostLoadRetry &&
                    lastHighlightRect == null &&
                    lastSeenInteractionAt > 0L &&
                    contentAt > lastSeenContentAt &&
                    (now - lastSeenInteractionAt) <= 8_000L

                var structuralPageChanged = false
                if (interactionAt <= lastSeenInteractionAt &&
                    !shouldPostLoadRetry &&
                    contentAt > lastSeenContentAt &&
                    lastGuidedScreenLabels.isNotEmpty() &&
                    (now - lastContentDiffCheckAt) >= CONTENT_DIFF_INTERVAL_MS
                ) {
                    lastContentDiffCheckAt = now
                    val probe = service.captureScreenSnapshot()
                    if (probe != null) {
                        val probeLabels = probe.nodes
                            .map { it.visibleText.trim() }
                            .filter { it.isNotBlank() }
                            .toSet()
                        val switchedRealApp = lastGuidedPackage != null &&
                            probe.packageName != lastGuidedPackage &&
                            !isLauncherOrSystemTransient(probe.packageName)
                        if (switchedRealApp || hasSubstantialScreenChange(lastGuidedScreenLabels, probeLabels)) {
                            structuralPageChanged = true
                        } else {
                            // Minor in-place churn (ad banner / search ticker): mark checked without calling AI.
                            lastSeenContentAt = contentAt
                        }
                    } else {
                        lastSeenContentAt = contentAt
                    }
                }

                if (interactionAt > lastSeenInteractionAt || shouldPostLoadRetry || structuralPageChanged) {
                    val isRealNav = interactionAt > lastSeenInteractionAt || structuralPageChanged
                    if (interactionAt > lastSeenInteractionAt) {
                        lastSeenInteractionAt = interactionAt
                        didPostLoadRetry = false
                        sessionLastActivityAt = now
                    } else if (structuralPageChanged) {
                        didPostLoadRetry = false
                        sessionLastActivityAt = now
                    } else {
                        didPostLoadRetry = true
                    }
                    // On real navigation (tap/tab switch/substantial page change),
                    // immediately stop obsolete previous-step TTS and clear the
                    // stale red box so the UI feels instant and never speaks an
                    // outdated step on the new screen.
                    if (structuralPageChanged || service.lastNavigationEventAt > lastHandledInteractionAt) {
                        if (service.lastNavigationEventAt > lastHandledInteractionAt) {
                            lastHandledInteractionAt = service.lastNavigationEventAt
                        }
                        if (isRealNav) {
                            voiceHelper.stopSpeaking()
                        }
                        if (service.currentShieldState != PrivacyShieldState.PAUSED) {
                            overlay.clearHighlight()
                        }
                    }
                    // Wait briefly for the screen to settle before re-planning.
                    val settledAt = waitAndCheckDebounce(service.lastWindowEventAt, service)
                    if (settledAt && activeGoal != null) {
                        pumpOnce(force = false)
                        lastSeenContentAt = service.lastWindowEventAt
                        lastContentDiffCheckAt = System.currentTimeMillis()
                    }
                } else {
                    if (now - sessionLastActivityAt >= SESSION_IDLE_TIMEOUT_MS) {
                        pauseSessionForAppSwitch(idleTimeout = true)
                        break
                    }
                    delay(EVENT_POLL_MS)
                }
            }
        }
    }

    /**
     * Suspends until [DEBOUNCE_MS] of quiet or the goal is cancelled. A
     * [MAX_DEBOUNCE_WAIT_MS] cap from the FIRST pending event ensures
     * continuously animating screens can never starve guidance indefinitely.
     */
    private suspend fun waitAndCheckDebounce(
        initialEventAt: Long,
        service: ElderAccessibilityService
    ): Boolean {
        var latest = initialEventAt
        val firstEventAt = System.currentTimeMillis()
        while (scope.isActive && activeGoal != null) {
            delay(150)
            val now = service.lastWindowEventAt
            if (now > latest) {
                latest = now
                if (service.lastNavigationEventAt > lastHandledInteractionAt) {
                    lastHandledInteractionAt = service.lastNavigationEventAt
                    overlay.clearHighlight()
                }
            }
            if (System.currentTimeMillis() - latest >= DEBOUNCE_MS) {
                return true
            }
            if (System.currentTimeMillis() - firstEventAt >= MAX_DEBOUNCE_WAIT_MS) {
                return true
            }
        }
        return false
    }

    // ------------------------------------------------------------------
    // Step planning
    // ------------------------------------------------------------------

    private suspend fun pumpOnce(force: Boolean) {
        pumpMutex.withLock {
            pumpOnceLocked(force)
        }
    }

    private suspend fun pumpOnceLocked(force: Boolean) {
        val myToken = sessionToken.get()
        activePlanJob = currentCoroutineContext()[Job]
        val goal = activeGoal ?: return
        val service = ElderAccessibilityService.instance ?: run {
            speak(currentStrings().guidanceNeedsAccessibility)
            stopGuidanceQuietly()
            return
        }

        // Never interrupt or complain on automatic background pumps while a
        // system screenshot or screen-recorder overlay is transiently in front.
        if (!force && service.isTransientOverlayInFront()) {
            return
        }

        // Privacy Shield has absolute priority over any reading.
        // Refresh LIVE state first: an in-Activity password dialog may have
        // closed without a fresh window event, and a stale PAUSED would trap
        // guidance forever. Announce ONLY ONCE per paused screen so
        // animations/banners never trigger a speech loop.
        service.refreshShieldStateLive()
        if (service.currentShieldState == PrivacyShieldState.PAUSED) {
            overlay.clearHighlight()
            overlay.updateBubbleState(BubbleVisualState.IDLE)
            if (!privacyPauseAnnounced) {
                privacyPauseAnnounced = true
                val strings = currentStrings()
                val pauseMsg = privacyPauseMessage(service, strings)
                overlay.showBanner(BannerKind.PRIVACY, pauseMsg)
                speak(pauseMsg)
            }
            return
        }

        var snapshot = service.captureScreenSnapshot()
        if (snapshot == null && force && service.currentShieldState != PrivacyShieldState.PAUSED &&
            service.isTransientOverlayInFront()
        ) {
            delay(450)
            if (myToken != sessionToken.get()) return
            snapshot = service.captureScreenSnapshot()
        }
        if (snapshot == null) {
            when (service.currentShieldState) {
                PrivacyShieldState.PAUSED -> {
                    overlay.clearHighlight()
                    overlay.updateBubbleState(BubbleVisualState.IDLE)
                    if (!privacyPauseAnnounced) {
                        privacyPauseAnnounced = true
                        val strings = currentStrings()
                        val pauseMsg = privacyPauseMessage(service, strings)
                        overlay.showBanner(BannerKind.PRIVACY, pauseMsg)
                        speak(pauseMsg)
                    }
                }
                else -> {
                    // On automatic background pumps, a momentary null root (e.g.,
                    // while taking a screenshot or during window transition) must
                    // stay quiet and wait for the underlying app to settle instead
                    // of speaking a confusing "cannot read screen" error.
                    if (force) {
                        overlay.updateBubbleState(BubbleVisualState.IDLE)
                        speak(currentStrings().guidanceNoScreen)
                    }
                }
            }
            return
        }
        // Returned to a non-banking/non-password screen: allow future privacy alerts if re-entered.
        privacyPauseAnnounced = false

        // Cross-app session drift guard: latch the first real (non-launcher,
        // non-transient) app as the session's target. Once latched, switching
        // to a DIFFERENT real app never silently reads that app — the session
        // pauses with a friendly notice instead.
        if (sessionTargetPackage == null && !isLauncherOrSystemTransient(snapshot.packageName)) {
            sessionTargetPackage = snapshot.packageName
        }
        if (sessionTargetPackage != null && snapshot.packageName != sessionTargetPackage &&
            !isLauncherOrSystemTransient(snapshot.packageName)
        ) {
            pauseSessionForAppSwitch(idleTimeout = false)
            return
        }

        // Offline-first scam detection BEFORE any cloud call: works 100%
        // offline, never blocked by a network outage, and clears any stale
        // highlight so the warning banner is the single focus.
        val language: AppLanguage = LanguageManager.language.value
        val localScam = IlmuApiClient.detectLocalScamPatterns(
            snapshot.nodes.map { it.visibleText },
            language
        )
        if (localScam != null) {
            overlay.clearHighlight()
            lastHighlightRect = null
            lastHighlightLabel = null
            lastScreenSignature = null
            overlay.updateBubbleState(BubbleVisualState.IDLE)
            val warning = "${currentStrings().scamWarningTitle} $localScam"
            overlay.showBanner(BannerKind.SCAM, warning, isLoading = false)
            speak(warning)
            return
        }

        overlay.updateBubbleState(BubbleVisualState.THINKING)

        if (stepCount >= MAX_STEPS) {
            finishGuidance(reachedLimit = true)
            return
        }

        if (!force && snapshot.screenSignature == lastScreenSignature) {
            // Identical screen: keep showing the cached highlight box so a
            // cleared (or partially covered) box never leaves a blank screen.
            // The bubble must also leave THINKING so a cache hit never strands
            // it in the loading state forever.
            lastHighlightRect?.let { rect ->
                overlay.showHighlight(rect, lastHighlightLabel ?: "")
            }
            lastSpokenInstruction?.takeIf { it.isNotBlank() }?.let { prev ->
                overlay.showBanner(BannerKind.INSTRUCTION, prev, isLoading = false)
            }
            overlay.updateBubbleState(
                if (lastHighlightRect != null) BubbleVisualState.GUIDING else BubbleVisualState.IDLE
            )
            return
        }
        lastScreenSignature = snapshot.screenSignature
        // New screen: reset the transient Vision failure latch so one throttled
        // or momentary Vision error never disables Vision for the whole goal.
        visionFailed = false

        // Give immediate visual acknowledgment when advancing to a subsequent
        // step so the senior never stares at an outdated instruction while the
        // next step is being planned.
        if (stepCount > 0) {
            val lookingNextText = when (language) {
                AppLanguage.ZH -> "⏳ 正在为您看下一步…"
                AppLanguage.BM -> "⏳ Sedang mencari langkah seterusnya…"
                AppLanguage.EN -> "⏳ Looking for the next step…"
            }
            overlay.showBanner(BannerKind.INSTRUCTION, lookingNextText, isLoading = true)
        }

        val meaningfulLabels = snapshot.nodes.count { it.visibleText.isNotBlank() }

        // Snapshot pre-call context: results are only usable when the window,
        // language and session are all unchanged after the network returns.
        val snapGen = service.windowGeneration.get()
        val snapPkg = snapshot.packageName

        try {
            var result: GuidanceStepResult? = null
            var usedVision = false

            if (meaningfulLabels >= 2) {
                result = apiClient.planNextGuidanceStep(
                    userGoal = goal,
                    previousSteps = completedSteps.toList(),
                    nodes = snapshot.nodes,
                    language = language,
                    bankingAssistAllowed = ElderAccessibilityService.isBankingAssistAllowed(appContext)
                )
            }

            if (result != null && !isResultStillValid(myToken, snapPkg, snapGen, language, service)) {
                lastScreenSignature = null
                return
            }

            if (!visionFailed && (result?.status == GuidanceStatus.NEED_VISION ||
                (result == null && meaningfulLabels < 2))
            ) {
                usedVision = true
                result = planWithVision(goal, language, service)
                if (result != null && !isResultStillValid(myToken, snapPkg, snapGen, language, service)) {
                    lastScreenSignature = null
                    return
                }
            }

            if (myToken != sessionToken.get()) return
            handleStepResult(goal, result, snapshot, usedVision, myToken, force)
        } catch (e: com.jombantu.app.api.PrivacyConsentRequiredException) {
            if (myToken != sessionToken.get()) return
            lastScreenSignature = null
            showConsentRevokedNotice()
            stopGuidanceQuietly()
        } catch (e: com.jombantu.app.api.DailyQuotaExceededException) {
            if (myToken != sessionToken.get()) return
            lastScreenSignature = null
            showQuotaExceededNotice()
            stopGuidanceQuietly()
        } catch (e: Exception) {
            android.util.Log.e("JomBantuGuidance", "pumpOnce failed", e)
            if (myToken != sessionToken.get()) return
            // Reset the screen signature so the user can retry on the SAME
            // screen after the error, and never leave the bubble thinking.
            overlay.updateBubbleState(BubbleVisualState.IDLE)
            lastScreenSignature = null
            val errorText = currentStrings().errorGeneric
            overlay.showBanner(BannerKind.INSTRUCTION, errorText, isLoading = false)
            speak(errorText)
        }
    }

    private suspend fun planWithVision(
        goal: String,
        language: AppLanguage,
        service: ElderAccessibilityService
    ): GuidanceStepResult? {
        if (visionFailed) {
            // Vision already failed once this goal — do not retry per step.
            return null
        }
        val screenshot = service.captureCompressedScreenshotBase64(
            hideOverlayFirst = { overlay.hideOverlayForScreenshot() },
            restoreOverlayAfter = { overlay.restoreOverlayAfterScreenshot() }
        )
        if (screenshot == null) {
            visionFailed = true
            return null
        }
        return try {
            apiClient.planVisionGuidanceStep(
                userGoal = goal,
                jpegBase64 = screenshot,
                language = language,
                bankingAssistAllowed = ElderAccessibilityService.isBankingAssistAllowed(appContext)
            )
        } catch (e: Exception) {
            visionFailed = true
            null
        }
    }

    private suspend fun handleStepResult(
        goal: String,
        result: GuidanceStepResult?,
        snapshot: com.jombantu.app.accessibility.ScreenSnapshot,
        usedVision: Boolean,
        myToken: Long,
        force: Boolean
    ) {
        val strings = currentStrings()

        if (result == null) {
            // Reset the signature so the user can retry on the SAME screen,
            // and never leave the bubble stuck in THINKING.
            overlay.updateBubbleState(BubbleVisualState.IDLE)
            lastScreenSignature = null
            overlay.showBanner(BannerKind.INSTRUCTION, strings.guidanceNoScreen, isLoading = false)
            speak(strings.guidanceNoScreen)
            return
        }

        // Scam alerts take precedence over the normal step rendering: any
        // stale highlight box must be cleared so the warning is the focus.
        if (result.status == GuidanceStatus.SCAM_ALERT || result.scamWarning != null) {
            overlay.clearHighlight()
            lastHighlightRect = null
            lastHighlightLabel = null
            lastScreenSignature = null
            val warning = "${strings.scamWarningTitle} ${result.scamWarning ?: ""}".trim()
            overlay.updateBubbleState(BubbleVisualState.IDLE)
            overlay.showBanner(BannerKind.SCAM, warning, isLoading = false)
            speak(warning)
            return
        }

        when (result.status) {
            GuidanceStatus.DONE -> {
                completedSteps.add(result.spokenInstruction.ifBlank { "done" })
                finishGuidance(reachedLimit = false, message = result.spokenInstruction)
                return
            }
            GuidanceStatus.PRIVACY_PAUSED -> {
                val bankingAllowed = ElderAccessibilityService.isBankingAssistAllowed(appContext)
                android.util.Log.i(
                    "JomBantuShield",
                    "LLM PRIVACY_PAUSED pkg=${snapshot.packageName} bankingAssist=$bankingAllowed"
                )
                val pauseMsg = if (bankingAllowed) strings.privacyPausedPasswordOnly else strings.privacyPaused
                overlay.clearHighlight()
                overlay.updateBubbleState(BubbleVisualState.IDLE)
                overlay.showBanner(BannerKind.PRIVACY, pauseMsg, isLoading = false)
                speak(pauseMsg)
                return
            }
            GuidanceStatus.ERROR -> {
                overlay.updateBubbleState(BubbleVisualState.IDLE)
                lastScreenSignature = null
                overlay.showBanner(BannerKind.INSTRUCTION, strings.errorGeneric, isLoading = false)
                speak(strings.errorGeneric)
                return
            }
            else -> { /* CONTINUE / NEED_VISION handled below */ }
        }

        // CONTINUE: resolve the target rect (node id or vision box) and highlight.
        // Real full-screen metrics (incl. 3-button nav bar) so vision boxes are
        // never vertically offset by displayMetrics' app-window size.
        val realBounds = realScreenBounds()
        val screenW = realBounds.width()
        val screenH = realBounds.height()
        var targetRect: Rect? = when {
            usedVision -> result.normalizedBox?.let { box ->
                normalizedToRect(box, screenW, screenH)
            }
            else -> result.targetNodeId?.let { id ->
                val node = snapshot.nodes.firstOrNull { it.id == id }
                if (node != null && !node.clickable && !node.editable) {
                    // The model picked a static label — never highlight a
                    // non-interactive node. Prefer a clickable/editable node
                    // whose text overlaps or whose bounds contain this label.
                    val fallbackNode = snapshot.nodes.firstOrNull { candidate ->
                        (candidate.clickable || candidate.editable) && (
                            (candidate.visibleText.isNotBlank() &&
                                node.visibleText.isNotBlank() &&
                                candidate.visibleText == node.visibleText) ||
                                Rect.intersects(candidate.bounds, node.bounds) ||
                                candidate.bounds.contains(node.bounds)
                            )
                    }
                    fallbackNode?.bounds
                } else {
                    node?.bounds
                }
            }
        }

        if (targetRect == null && !usedVision && result.targetNodeId != null && !visionFailed) {
            // Unresolvable non-interactive target: one vision check may still
            // pinpoint the real tappable element before giving up on the box.
            val service = ElderAccessibilityService.instance
            if (service != null) {
                val snapLang = LanguageManager.language.value
                val snapPkg = snapshot.packageName
                val snapGen = service.windowGeneration.get()
                val visionResult = planWithVision(goal, snapLang, service)
                if (myToken != sessionToken.get()) return
                // Stale-window guard BEFORE drawing anything from the vision call.
                if (!isResultStillValid(myToken, snapPkg, snapGen, snapLang, service)) return
                // SCAM_ALERT / privacy pause from the vision fallback must be
                // honored BEFORE any box is drawn, exactly like the primary path.
                if (visionResult != null &&
                    (visionResult.status == GuidanceStatus.SCAM_ALERT || visionResult.scamWarning != null)
                ) {
                    overlay.clearHighlight()
                    lastHighlightRect = null
                    lastHighlightLabel = null
                    lastScreenSignature = null
                    val warning = "${strings.scamWarningTitle} ${visionResult.scamWarning ?: ""}".trim()
                    overlay.updateBubbleState(BubbleVisualState.IDLE)
                    overlay.showBanner(BannerKind.SCAM, warning, isLoading = false)
                    speak(warning)
                    return
                }
                if (visionResult != null && visionResult.status == GuidanceStatus.PRIVACY_PAUSED) {
                    val bankingAllowed = ElderAccessibilityService.isBankingAssistAllowed(appContext)
                    android.util.Log.i(
                        "JomBantuShield",
                        "VISION PRIVACY_PAUSED pkg=${snapshot.packageName} bankingAssist=$bankingAllowed"
                    )
                    val pauseMsg = if (bankingAllowed) strings.privacyPausedPasswordOnly else strings.privacyPaused
                    overlay.clearHighlight()
                    overlay.updateBubbleState(BubbleVisualState.IDLE)
                    overlay.showBanner(BannerKind.PRIVACY, pauseMsg, isLoading = false)
                    speak(pauseMsg)
                    return
                }
                if (visionResult != null && visionResult.normalizedBox != null) {
                    targetRect = normalizedToRect(visionResult.normalizedBox!!, screenW, screenH)
                    overlay.showHighlight(targetRect, visionResult.shortLabel.ifBlank { result.shortLabel })
                    if (visionResult.spokenInstruction.isNotBlank()) {
                        completedSteps.add(visionResult.spokenInstruction)
                        stepCount++
                        // Vision fallback success: end the loading card cleanly
                        // with the interactive action bar before speaking. The
                        // red box is live, so the bubble must stay GUIDING.
                        overlay.updateBubbleState(BubbleVisualState.GUIDING)
                        overlay.showBanner(
                            BannerKind.INSTRUCTION,
                            visionResult.spokenInstruction,
                            isLoading = false
                        )
                        lastSpokenInstruction = visionResult.spokenInstruction
                        lastGuidedPackage = snapshot.packageName
                        lastTargetNodeId = null
                        lastTargetSignature = "${snapshot.packageName}|${snapshot.screenSignature}|" +
                            "${quantizeRect(targetRect!!)}|-1"
                        lastTargetScreenSignature = snapshot.screenSignature
                        lastTargetElementKey = "${snapshot.packageName}|" +
                            "${normalizeStepText(visionResult.shortLabel.ifBlank { result.shortLabel })}|" +
                            quantizeRect(targetRect!!)
                        lastGuidedScreenLabels = snapshot.nodes
                            .map { it.visibleText.trim() }
                            .filter { it.isNotBlank() }
                            .toSet()
                        speak(visionResult.spokenInstruction, fastGuidance = true)
                        return
                    }
                }
            }
        }

        // Fallback highlight match by shortLabel: buttons like "账单" / "Bills"
        // still get a red box even when the node id could not be resolved.
        if (targetRect == null && !usedVision && result.shortLabel.isNotBlank()) {
            val wanted = result.shortLabel.trim()
            if (wanted.length >= 2) {
                targetRect = snapshot.nodes.firstOrNull { node ->
                    node.clickable && node.visibleText.isNotBlank() &&
                        node.visibleText.length >= 2 && (
                        node.visibleText.contains(wanted, ignoreCase = true) ||
                            wanted.contains(node.visibleText, ignoreCase = true)
                        )
                }?.bounds
            }
        }

        val instruction = result.spokenInstruction.ifBlank { strings.guidanceNextStepFallback }

        // Automatic background pump on a dynamic screen (ad carousels etc.):
        // when this is the SAME step we already guided, silently refresh the
        // highlight box and return WITHOUT re-speaking or counting a step —
        // the speech loop must never repeat on churn-refreshed screens.
        val targetSignature = "${snapshot.packageName}|${snapshot.screenSignature}|" +
            "${targetRect?.let { quantizeRect(it) } ?: "no-box"}|" +
            "${result.targetNodeId ?: -1}"
        val resolvedTargetLabel = result.targetNodeId
            ?.let { id -> snapshot.nodes.firstOrNull { it.id == id }?.visibleText }
            ?.takeIf { it.isNotBlank() }
            ?: result.shortLabel
        val targetElementKey = if (targetRect != null && !targetRect.isEmpty) {
            "${snapshot.packageName}|${normalizeStepText(resolvedTargetLabel)}|${quantizeRect(targetRect)}"
        } else {
            null
        }
        if (!force && isSameStepAsLast(
                snapshot.packageName,
                snapshot.screenSignature,
                result.targetNodeId,
                targetSignature,
                targetElementKey,
                instruction
            )
        ) {
            if (targetRect != null && !targetRect.isEmpty) {
                overlay.updateBubbleState(BubbleVisualState.GUIDING)
                overlay.showHighlight(targetRect, result.shortLabel)
                lastHighlightRect = Rect(targetRect)
                lastHighlightLabel = result.shortLabel
            } else {
                overlay.updateBubbleState(BubbleVisualState.IDLE)
            }
            // End the loading card (no re-speaking) so the bubble never stays THINKING.
            overlay.showBanner(BannerKind.INSTRUCTION, instruction, isLoading = false)
            return
        }

        if (targetRect != null && !targetRect.isEmpty) {
            overlay.updateBubbleState(BubbleVisualState.GUIDING)
            overlay.showHighlight(targetRect, result.shortLabel)
            lastHighlightRect = Rect(targetRect)
            lastHighlightLabel = result.shortLabel
        } else {
            // No resolvable target — still speak the instruction so the senior
            // is never left without guidance.
            overlay.clearHighlight()
            lastHighlightRect = null
            lastHighlightLabel = null
        }

        if (result.spokenInstruction.isNotBlank()) {
            completedSteps.add(result.spokenInstruction)
            stepCount++
        }
        // The loading card ALWAYS finishes cleanly here: end the loading state
        // and restore the interactive top card (Replay/Next/Close buttons).
        // The bubble only drops to IDLE when NO highlight box is active — a
        // live red box keeps it GUIDING.
        if (targetRect == null || targetRect.isEmpty) {
            overlay.updateBubbleState(BubbleVisualState.IDLE)
        }
        lastSpokenInstruction = instruction
        lastGuidedPackage = snapshot.packageName
        lastTargetNodeId = result.targetNodeId
        lastTargetSignature = targetSignature
        lastTargetScreenSignature = snapshot.screenSignature
        lastTargetElementKey = targetElementKey
        lastGuidedScreenLabels = snapshot.nodes
            .map { it.visibleText.trim() }
            .filter { it.isNotBlank() }
            .toSet()
        overlay.showBanner(BannerKind.INSTRUCTION, instruction, isLoading = false)
        speak(instruction, fastGuidance = true)
    }

    /**
     * True when this step is the same one we already guided: same package AND
     * either the same target signature, the same button element key (package +
     * button label + quantized bounds, immune to rotating ad banners elsewhere
     * on the screen), or a near-identical spoken instruction on the same screen.
     */
    private fun isSameStepAsLast(
        pkg: String,
        screenSignature: String,
        targetId: Int?,
        targetSignature: String,
        targetElementKey: String?,
        instruction: String
    ): Boolean {
        if (pkg != lastGuidedPackage) return false
        if (targetSignature == lastTargetSignature) return true
        if (targetElementKey != null && targetElementKey == lastTargetElementKey) return true
        // Transient node ids alone never match across screens.
        if (targetId != null && targetId == lastTargetNodeId &&
            screenSignature == lastTargetScreenSignature
        ) return true
        val last = lastSpokenInstruction ?: return false
        if (screenSignature != lastTargetScreenSignature) return false
        val a = normalizeStepText(instruction)
        val b = normalizeStepText(last)
        if (a.isEmpty() || b.isEmpty()) return false
        if (a == b) return true
        if (a.length >= 8 && b.length >= 8 && (a.contains(b) || b.contains(a))) return true
        return false
    }

    /** Rect quantized to 16px buckets so tiny jitter never looks like a new step. */
    private fun quantizeRect(rect: Rect): String =
        "${rect.left / 16},${rect.top / 16},${rect.right / 16},${rect.bottom / 16}"

    private fun normalizeStepText(text: String): String =
        text.lowercase().replace(Regex("[\\p{P}\\p{S}\\s]"), "")

    private fun normalizedToRect(box: IntArray, screenW: Int, screenH: Int): Rect {
        // [ymin, xmin, ymax, xmax] normalized 0..1000 -> screen pixels.
        val ymin = box[0].coerceIn(0, 1000)
        val xmin = box[1].coerceIn(0, 1000)
        val ymax = box[2].coerceIn(0, 1000)
        val xmax = box[3].coerceIn(0, 1000)
        val top = (ymin * screenH / 1000f).toInt()
        val left = (xmin * screenW / 1000f).toInt()
        val bottom = (maxOf(ymax, ymin + 30) * screenH / 1000f).toInt()
        val right = (maxOf(xmax, xmin + 30) * screenW / 1000f).toInt()
        return Rect(left, top, right, bottom)
    }

    /**
     * Real full-screen bounds including the navigation bar area, so vision
     * boxes map to true pixel coordinates. resources.displayMetrics excludes
     * the 3-button nav bar and would vertically offset every box.
     */
    private fun realScreenBounds(): Rect {
        val wm = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            wm.maximumWindowMetrics.bounds
        } else {
            @Suppress("DEPRECATION")
            val metrics = android.util.DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(metrics)
            Rect(0, 0, metrics.widthPixels, metrics.heightPixels)
        }
    }

    private suspend fun finishGuidance(reachedLimit: Boolean, message: String? = null) {
        val strings = currentStrings()
        val hadSteps = stepCount > 0
        stateMutex.withLock {
            activeGoal = null
            loopJob?.cancel()
            loopJob = null
        }
        overlay.updateBubbleState(BubbleVisualState.IDLE)
        overlay.clearHighlight()
        lastHighlightRect = null
        lastHighlightLabel = null
        lastSpokenInstruction = null
        lastGuidedPackage = null
        lastTargetNodeId = null
        lastTargetSignature = null
        lastTargetScreenSignature = null
        lastTargetElementKey = null
        lastGuidedScreenLabels = emptySet()
        val cleanMsg = message?.trim().orEmpty()
        val bannerText = when {
            cleanMsg.isNotBlank() -> cleanMsg
            reachedLimit -> strings.guidanceLimitReached
            else -> strings.guidanceDone
        }
        val spoken = when {
            cleanMsg.isNotBlank() && hadSteps -> "$cleanMsg ${strings.guidanceDone}"
            cleanMsg.isNotBlank() -> cleanMsg
            reachedLimit -> strings.guidanceLimitReached
            else -> strings.guidanceDone
        }
        overlay.showBanner(BannerKind.INSTRUCTION, bannerText)
        speak(spoken)
    }

    /**
     * Cleanly pauses the guidance session when the user leaves the session's
     * target app (or the session idles out): clears highlights, drops the
     * loop, and shows a friendly trilingual notice telling the senior how to
     * restart guidance on the new page.
     */
    private suspend fun pauseSessionForAppSwitch(idleTimeout: Boolean) {
        stateMutex.withLock {
            activeGoal = null
            loopJob?.cancel()
            loopJob = null
            lastSpokenInstruction = null
            lastGuidedPackage = null
            lastTargetNodeId = null
            lastTargetSignature = null
            lastTargetScreenSignature = null
            lastTargetElementKey = null
            lastGuidedScreenLabels = emptySet()
        }
        overlay.clearHighlight()
        lastHighlightRect = null
        lastHighlightLabel = null
        lastScreenSignature = null
        overlay.updateBubbleState(BubbleVisualState.IDLE)
        val notice = if (idleTimeout) {
            when (LanguageManager.language.value) {
                AppLanguage.ZH -> "引导已闲置暂停。需要时请重新点击悬浮球。"
                AppLanguage.BM -> "Panduan dijeda kerana tidak aktif. Tekan butang terapung semula bila diperlukan."
                AppLanguage.EN -> "Guidance paused after inactivity. Tap the floating bubble again when you need help."
            }
        } else {
            when (LanguageManager.language.value) {
                AppLanguage.ZH -> "您已切换到其他应用，引导已暂停。如需在此页面帮助请重新点击悬浮球。"
                AppLanguage.BM -> "Anda telah bertukar ke aplikasi lain, panduan dijeda. Tekan butang terapung semula untuk bantuan di halaman ini."
                AppLanguage.EN -> "You switched to a different app, so guidance is paused. Tap the floating bubble again if you need help on this page."
            }
        }
        overlay.showBanner(BannerKind.INSTRUCTION, notice, isLoading = false)
        speak(notice)
    }

    private suspend fun stopGuidanceQuietly() {
        stateMutex.withLock {
            activeGoal = null
            loopJob?.cancel()
            loopJob = null
            lastSpokenInstruction = null
            lastGuidedPackage = null
            lastTargetNodeId = null
            lastTargetSignature = null
            lastTargetScreenSignature = null
            lastTargetElementKey = null
            lastGuidedScreenLabels = emptySet()
        }
        overlay.clearHighlight()
    }

    private fun speak(text: String, fastGuidance: Boolean = false) {
        val language = LanguageManager.language.value
        val maxCloudWaitMs = if (fastGuidance) GUIDANCE_TTS_MAX_CLOUD_WAIT_MS else 0L
        scope.launch {
            voiceHelper.speak(text, language, maxCloudWaitMs = maxCloudWaitMs)
        }
    }

    /** Explicit trilingual notice when the proxy returns HTTP 429 quota/rate limit. */
    private fun showQuotaExceededNotice() {
        val notice = when (LanguageManager.language.value) {
            AppLanguage.ZH -> "今日云端体验名额已满，请稍后再试。密码箱和离线防诈骗功能仍可正常使用。"
            AppLanguage.BM -> "Had penggunaan awan hari ini penuh, sila cuba lagi nanti. Peti Kunci dan semakan penipuan luar talian masih aktif."
            AppLanguage.EN -> "Today's cloud demo quota is full — please try again later. The offline Password Vault and scam check still work."
        }
        overlay.clearHighlight()
        overlay.updateBubbleState(BubbleVisualState.IDLE)
        overlay.showBanner(BannerKind.INSTRUCTION, notice, isLoading = false)
        speak(notice)
    }

    /** Explicit trilingual notice shown/spoken when privacy consent was revoked. */
    private fun showConsentRevokedNotice() {
        val notice = when (LanguageManager.language.value) {
            AppLanguage.ZH -> "请在「设置」页重新开启隐私同意后再使用屏幕助手"
            AppLanguage.BM -> "Sila aktifkan semula persetujuan privasi di halaman Tetapan sebelum menggunakan pembantu skrin."
            AppLanguage.EN -> "Please re-enable the privacy consent on the Setup page before using the screen assistant."
        }
        overlay.clearHighlight()
        overlay.updateBubbleState(BubbleVisualState.IDLE)
        overlay.showBanner(BannerKind.INSTRUCTION, notice, isLoading = false)
        speak(notice)
    }

    private fun privacyPauseMessage(
        service: ElderAccessibilityService?,
        strings: com.jombantu.app.ui.i18n.AppStrings
    ): String {
        val reason = service?.lastPauseReason
        val passwordOrPin = reason == PrivacyPauseReason.PASSWORD_FIELD ||
            reason == PrivacyPauseReason.SENSITIVE_PROMPT ||
            ElderAccessibilityService.isBankingAssistAllowed(appContext)
        return if (passwordOrPin) strings.privacyPausedPasswordOnly else strings.privacyPaused
    }

    private fun currentStrings() =
        com.jombantu.app.ui.i18n.stringsFor(LanguageManager.language.value)
}
