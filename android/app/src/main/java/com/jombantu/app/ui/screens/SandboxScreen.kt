package com.jombantu.app.ui.screens

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.jombantu.app.model.GuidanceStatus
import com.jombantu.app.model.GuidanceStepResult
import com.jombantu.app.model.TranslationBatchResult
import com.jombantu.app.model.UiNodeItem
import com.jombantu.app.ui.i18n.AppLanguage
import com.jombantu.app.ui.i18n.AppStrings
import com.jombantu.app.ui.i18n.LanguageManager
import com.jombantu.app.ui.sandbox.SandboxScenario
import com.jombantu.app.ui.components.SeniorButton
import com.jombantu.app.voice.VoiceHelper
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private val RedBox = Color(0xFFDC2626)
private val ScamRed = Color(0xFFB91C1C)

@Composable
fun SandboxScreen(strings: AppStrings) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val voiceHelper = remember { VoiceHelper.get(context) }
    val apiClient = remember { com.jombantu.app.api.IlmuApiClient.get(context) }
    val language by LanguageManager.language.collectAsState()

    var selectedScenarioKey by rememberSaveable { mutableStateOf("Facebook") }
    val selectedScenario: SandboxScenario = when (selectedScenarioKey) {
        "Notices" -> SandboxScenario.Notices
        "SignUp" -> SandboxScenario.SignUp
        else -> SandboxScenario.Facebook
    }
    var screenIndex by rememberSaveable { mutableIntStateOf(0) }
    var highlightNodeId by remember { mutableStateOf<Int?>(null) }
    var spokenInstruction by remember { mutableStateOf<String?>(null) }
    var scamWarning by remember { mutableStateOf<String?>(null) }
    var isBusy by remember { mutableStateOf(false) }
    var isDone by remember { mutableStateOf(false) }
    var guidanceActive by remember { mutableStateOf(false) }
    var completedSteps by remember { mutableStateOf(listOf<String>()) }
    var translationResult by remember { mutableStateOf<TranslationBatchResult?>(null) }
    var sandboxDemoPassword by remember { mutableStateOf<String?>(null) }
    var privacyShieldActive by remember { mutableStateOf(false) }
    var offlineFallbackActive by remember { mutableStateOf(false) }
    var fallbackTranslations by remember { mutableStateOf<Map<Int, String>?>(null) }
    var composerFilled by remember { mutableStateOf(false) }
    var consentRevoked by remember { mutableStateOf(false) }
    var consentRevokedNotice by remember { mutableStateOf<String?>(null) }

    // Stop any spoken guidance the moment the user leaves the Sandbox tab.
    DisposableEffect(Unit) {
        onDispose { voiceHelper.stopSpeaking() }
    }
    // Once consent is re-accepted in the Setup tab, dismiss the consent-revoked
    // banner automatically when the user returns (no manual reset needed).
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME &&
                com.jombantu.app.api.IlmuApiClient.isPrivacyConsentAccepted(context)
            ) {
                consentRevoked = false
                consentRevokedNotice = null
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    // Epoch + active-job tracking: switching scenarios mid-request cancels the
    // in-flight call and guards stale writes so results never bleed across.
    var scenarioEpoch by remember { mutableIntStateOf(0) }
    var activeJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }

    val screens = selectedScenario.screens()
    val currentScreen = screens[screenIndex.coerceIn(0, screens.size - 1)]

    // Deterministic SAFE offline fallback target per screen. The old logic
    // highlighted the first clickable node, which on the Notices screen was
    // the scam prize link. Never highlight media buttons, Terms checkboxes,
    // or scam bait: pick by intent instead.
    fun safeFallbackTargetId(): Int? = when (selectedScenario) {
        SandboxScenario.Facebook ->
            currentScreen.nodes.firstOrNull {
                it.visibleText.contains("what's on your mind", ignoreCase = true)
            }?.id
                ?: currentScreen.nodes.firstOrNull { it.editable }?.id
                ?: currentScreen.nodes.firstOrNull {
                    it.visibleText.equals("POST", ignoreCase = true) ||
                        it.visibleText.equals("Done", ignoreCase = true)
                }?.id
        SandboxScenario.SignUp ->
            // Name/email first; the password step is intercepted by the local
            // Privacy Shield before any cloud call. NEVER the Terms checkbox.
            currentScreen.nodes.firstOrNull { it.editable && !it.isPassword }?.id
        SandboxScenario.Notices ->
            // TNB bill: only the official "Bayar Sekarang" action is safe.
            // If it is absent, highlight nothing — the prize/.apk bait links
            // must NEVER be highlighted.
            currentScreen.nodes.firstOrNull {
                it.visibleText.contains("bayar sekarang", ignoreCase = true)
            }?.id
    }

    // Offline Scam Guard: the red banner must fire even with zero network.
    fun refreshOfflineScamWarning() {
        val detected = com.jombantu.app.api.IlmuApiClient.detectLocalScamPatterns(
            currentScreen.nodes.map { it.visibleText },
            LanguageManager.language.value
        )
        if (detected != null) scamWarning = detected
    }

    // Deterministic offline fallbacks so a failed cloud call never leaves the
    // sandbox dead during a demo.
    fun showFallbackStep() {
        offlineFallbackActive = true
        guidanceActive = true
        highlightNodeId = safeFallbackTargetId()
        refreshOfflineScamWarning()
        spokenInstruction = when (selectedScenario) {
            SandboxScenario.Facebook ->
                when (LanguageManager.language.value) {
                    AppLanguage.ZH -> "离线模式：请点击高亮的按钮 — ${currentScreen.stepName}"
                    AppLanguage.BM -> "Mod luar talian: ketik butang yang diserlahkan — ${currentScreen.stepName}"
                    AppLanguage.EN -> "Offline mode: tap the highlighted button — ${currentScreen.stepName}"
                }
            SandboxScenario.Notices ->
                when (LanguageManager.language.value) {
                    AppLanguage.ZH -> "离线模式：请仔细阅读这份通知 — 留意上方的红色诈骗警告！"
                    AppLanguage.BM -> "Mod luar talian: semak notis ini dengan teliti — perhatikan amaran scam merah di atas!"
                    AppLanguage.EN -> "Offline mode: review this notice carefully — watch for the red scam alert above!"
                }
            SandboxScenario.SignUp ->
                when (LanguageManager.language.value) {
                    AppLanguage.ZH -> "离线模式：请填写这个字段 — ${currentScreen.stepName}"
                    AppLanguage.BM -> "Mod luar talian: isi medan ini — ${currentScreen.stepName}"
                    AppLanguage.EN -> "Offline mode: fill in this field — ${currentScreen.stepName}"
                }
        }
    }

    fun showFallbackTranslations() {
        offlineFallbackActive = true
        refreshOfflineScamWarning()
        val lang = LanguageManager.language.value
        fallbackTranslations = currentScreen.nodes.mapNotNull { node ->
            val translated = offlineSandboxTranslation(node.visibleText, node.isPassword, node.editable, lang)
            if (translated != null && !translated.equals(node.visibleText, ignoreCase = true)) {
                node.id to translated
            } else {
                null
            }
        }.toMap()
    }

    fun resetScenario(scenario: SandboxScenario) {
        scenarioEpoch++
        activeJob?.cancel()
        activeJob = null
        selectedScenarioKey = scenario.title
        screenIndex = 0
        highlightNodeId = null
        spokenInstruction = null
        scamWarning = null
        isBusy = false
        isDone = false
        guidanceActive = false
        completedSteps = emptyList()
        translationResult = null
        sandboxDemoPassword = null
        privacyShieldActive = false
        offlineFallbackActive = false
        fallbackTranslations = null
        composerFilled = false
        consentRevoked = false
        consentRevokedNotice = null
    }

    suspend fun requestNextGuidanceStep(myEpoch: Int) {
        if (myEpoch != scenarioEpoch) return
        isBusy = true
        scamWarning = null
        offlineFallbackActive = false

        // Deterministic local Privacy Shield: tapping "Guide Next Step" on the
        // password step never sends the screen to the cloud — switch straight
        // to the offline password helper instead.
        if (selectedScenario == SandboxScenario.SignUp &&
            currentScreen.nodes.any { it.isPassword }
        ) {
            privacyShieldActive = true
            guidanceActive = false
            highlightNodeId = null
            spokenInstruction = strings.privacyPaused
            isBusy = false
            return
        }
        privacyShieldActive = false

        try {
            val goal = when (selectedScenario) {
                SandboxScenario.Facebook -> "Post an update on Facebook"
                SandboxScenario.Notices -> "Read and understand all notices on this screen"
                SandboxScenario.SignUp -> "Create a new account"
            }
            val result: GuidanceStepResult = apiClient.planNextGuidanceStep(
                userGoal = goal,
                previousSteps = completedSteps,
                nodes = currentScreen.nodes,
                language = LanguageManager.language.value
            )
            if (myEpoch != scenarioEpoch) return
            when (result.status) {
                GuidanceStatus.DONE -> {
                    isDone = true
                    guidanceActive = false
                    spokenInstruction = result.spokenInstruction
                }
                GuidanceStatus.SCAM_ALERT -> {
                    scamWarning = result.scamWarning ?: strings.scamWarningTitle
                    spokenInstruction = result.spokenInstruction
                    highlightNodeId = result.targetNodeId
                }
                GuidanceStatus.PRIVACY_PAUSED -> {
                    spokenInstruction = strings.privacyPaused
                    highlightNodeId = null
                }
                GuidanceStatus.ERROR -> {
                    spokenInstruction = strings.errorGeneric
                }
                else -> {
                    guidanceActive = true
                    highlightNodeId = result.targetNodeId
                    spokenInstruction = result.spokenInstruction
                    result.scamWarning?.let { scamWarning = it }
                }
            }
            if (result.spokenInstruction.isNotBlank()) {
                voiceHelper.speak(result.spokenInstruction, LanguageManager.language.value)
            }
        } catch (e: com.jombantu.app.api.PrivacyConsentRequiredException) {
            if (myEpoch == scenarioEpoch) {
                consentRevoked = true
                consentRevokedNotice = when (LanguageManager.language.value) {
                    AppLanguage.ZH -> "您尚未开启或已撤回隐私同意，请在「设置」页重新开启后再使用云端指导。"
                    AppLanguage.BM -> "Persetujuan privasi belum aktif atau telah ditarik balik. Sila aktifkan semula di tab Tetapan untuk panduan awan."
                    AppLanguage.EN -> "Cloud AI privacy consent is not active. Please re-enable it in the Setup tab to use cloud guidance."
                }
                guidanceActive = false
                highlightNodeId = null
                // The dedicated banner below the simulated screen shows the
                // notice; clear spokenInstruction so the exact message is never
                // shown twice (bottom banner + red banner).
                spokenInstruction = null
            }
        } catch (e: Exception) {
            if (myEpoch == scenarioEpoch) showFallbackStep()
        } finally {
            if (myEpoch == scenarioEpoch) isBusy = false
        }
    }

    fun onSandboxNodeTapped(node: UiNodeItem) {
        if (isBusy) return
        // Facebook Composer: typing into the text field fills the demo post and
        // moves the highlight to POST — it must never jump straight past POST.
        if (selectedScenario == SandboxScenario.Facebook &&
            currentScreen.stepName == "Composer" &&
            node.editable && !composerFilled
        ) {
            composerFilled = true
            val postButton = currentScreen.nodes.firstOrNull {
                it.visibleText.equals("POST", ignoreCase = true)
            }
            if (highlightNodeId != null && guidanceActive && postButton != null) {
                highlightNodeId = postButton.id
                spokenInstruction = when (LanguageManager.language.value) {
                    AppLanguage.ZH -> "很好！帖子文字已填好 — 现在点击高亮的 POST 按钮发布。"
                    AppLanguage.BM -> "Bagus! teks siaran sudah diisi — sekarang ketik butang POST yang diserlahkan."
                    AppLanguage.EN -> "Great! The post text is filled in — now tap the highlighted POST button."
                }
                scope.launch {
                    voiceHelper.speak(spokenInstruction ?: "", LanguageManager.language.value)
                }
            }
            return
        }
        if (highlightNodeId != null && node.id == highlightNodeId && guidanceActive) {
            completedSteps = completedSteps + currentScreen.stepName
            highlightNodeId = null
            if (screenIndex < screens.size - 1) {
                screenIndex += 1
                translationResult = null
                offlineFallbackActive = false
                fallbackTranslations = null
                activeJob?.cancel()
                activeJob = scope.launch { requestNextGuidanceStep(scenarioEpoch) }
            } else {
                isDone = true
                guidanceActive = false
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
    // Scenario selector: horizontally scrollable so no chip is ever squeezed
    // to zero width in longer BM/EN labels.
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        val scenarioLabels = mapOf(
            SandboxScenario.Facebook to strings.scenarioFacebook,
            SandboxScenario.Notices to strings.scenarioNotice,
            SandboxScenario.SignUp to strings.scenarioSignup
        )
        listOf(
            SandboxScenario.Facebook,
            SandboxScenario.Notices,
            SandboxScenario.SignUp
        ).forEach { scenario ->
            val label = scenarioLabels.getValue(scenario)
            FilterChip(
                selected = (scenario == selectedScenario),
                onClick = { resetScenario(scenario) },
                label = {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        softWrap = false,
                        fontWeight = if (scenario == selectedScenario) FontWeight.Bold else FontWeight.Normal
                    )
                }
            )
        }
    }

    val scenarioLabel = when (selectedScenario) {
        SandboxScenario.Facebook -> strings.scenarioFacebook
        SandboxScenario.Notices -> strings.scenarioNotice
        SandboxScenario.SignUp -> strings.scenarioSignup
    }

    Column(
        modifier = Modifier
            .weight(1f)
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .verticalScroll(rememberScrollState())
    ) {
        Text(strings.sandboxSubtitle, style = MaterialTheme.typography.bodyMedium)

        Spacer(Modifier.height(10.dp))

        // Scam warning banner
        scamWarning?.let { warning ->
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = ScamRed
            ) {
                Column(Modifier.padding(12.dp)) {
                    Text(
                        text = "⚠ ${strings.scamWarningTitle}",
                        color = Color.White,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(warning, color = Color.White, style = MaterialTheme.typography.bodyMedium)
                }
            }
            Spacer(Modifier.height(10.dp))
        }

        // Privacy Shield banner: active while the password step is focused.
        if (privacyShieldActive) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.tertiaryContainer
            ) {
                Column(Modifier.padding(12.dp)) {
                    Text(
                        text = when (language) {
                            AppLanguage.ZH -> "🛡 隐私保护已启动"
                            AppLanguage.BM -> "🛡 Perisai Privasi"
                            AppLanguage.EN -> "🛡 Privacy Shield"
                        },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onTertiaryContainer
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = when (language) {
                            AppLanguage.ZH -> "检测到密码输入框 — 已暂停查看画面。请使用下方的离线密码助手。"
                            AppLanguage.BM -> "Medan kata laluan dikesan — pandangan skrin dijeda. Gunakan pembantu kata laluan luar talian di bawah."
                            AppLanguage.EN -> "Password field detected — screen viewing paused. Use the offline password helper below."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onTertiaryContainer
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
        }

        // Offline fallback indicator.
        if (offlineFallbackActive) {
            Text(
                text = when (language) {
                    AppLanguage.ZH -> "离线模式 — 正在显示内置指导（云端 AI 暂不可用）"
                    AppLanguage.BM -> "Mod luar talian — panduan terbina dalam dipaparkan (AI awan tidak tersedia)"
                    AppLanguage.EN -> "Offline mode — showing built-in guidance (cloud AI unavailable)"
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(6.dp))
        }

        // Simulated phone screen with overlays
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(380.dp)
                .border(
                    width = 2.dp,
                    color = MaterialTheme.colorScheme.outline,
                    shape = RoundedCornerShape(18.dp)
                )
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(start = 14.dp, end = 14.dp, top = 14.dp, bottom = 56.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Text(
                    text = if (currentScreen.stepName != selectedScenario.title) {
                        "$scenarioLabel · ${currentScreen.stepName}"
                    } else {
                        scenarioLabel
                    },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(6.dp))
                currentScreen.nodes.forEach { node ->
                    SandboxNode(
                        node = node,
                        translatedText = translationResult?.items
                            ?.firstOrNull { it.nodeId == node.id }?.translatedText
                            ?: fallbackTranslations?.get(node.id),
                        isHighlighted = guidanceActive && node.id == highlightNodeId,
                        onTap = { onSandboxNodeTapped(node) }
                    )
                }
                if (isDone) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = strings.guidanceDone,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            // Pulsing spoken instruction banner at the bottom of the simulated screen
            spokenInstruction?.let { instruction ->
                if (!isDone && instruction.isNotBlank()) {
                    Surface(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .padding(8.dp),
                        shape = RoundedCornerShape(10.dp),
                        color = Color(0xCC0F766E)
                    ) {
                        Text(
                            text = instruction,
                            color = Color.White,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        // Consent-revoked notice: tells the user to re-enable consent in Setup
        // instead of silently entering offline mode as if the network failed.
        if (consentRevoked) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.errorContainer
            ) {
                Text(
                    text = consentRevokedNotice ?: "",
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(12.dp)
                )
            }
            Spacer(Modifier.height(10.dp))
        }

        // Action buttons
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SeniorButton(
                text = strings.translateScreen,
                onClick = {
                    if (isBusy) return@SeniorButton
                    // Never clear Privacy Shield or send a password screen to cloud Translate.
                    if (currentScreen.nodes.any { it.isPassword }) {
                        privacyShieldActive = true
                        spokenInstruction = strings.privacyPaused
                        return@SeniorButton
                    }
                    isBusy = true
                    privacyShieldActive = false
                    offlineFallbackActive = false
                    fallbackTranslations = null
                    val myEpoch = scenarioEpoch
                    activeJob?.cancel()
                    activeJob = scope.launch {
                        try {
                            val result = apiClient.translateNodes(
                                nodes = currentScreen.nodes,
                                language = LanguageManager.language.value
                            )
                            if (myEpoch != scenarioEpoch) return@launch
                            translationResult = result
                            translationResult?.scamWarning?.let { scamWarning = it }
                        } catch (e: com.jombantu.app.api.PrivacyConsentRequiredException) {
                            if (myEpoch != scenarioEpoch) return@launch
                            consentRevoked = true
                            consentRevokedNotice = when (LanguageManager.language.value) {
                                AppLanguage.ZH -> "您尚未开启或已撤回隐私同意，请在「设置」页重新开启后再使用云端翻译。"
                                AppLanguage.BM -> "Persetujuan privasi belum aktif atau telah ditarik balik. Sila aktifkan semula di tab Tetapan untuk terjemahan awan."
                                AppLanguage.EN -> "Cloud AI privacy consent is not active. Please re-enable it in the Setup tab to use cloud translation."
                            }
                        } catch (e: Exception) {
                            if (myEpoch != scenarioEpoch) return@launch
                            showFallbackTranslations()
                        } finally {
                            if (myEpoch == scenarioEpoch) isBusy = false
                        }
                    }
                },
                modifier = Modifier.weight(1f),
                containerColor = MaterialTheme.colorScheme.secondary,
                contentColor = MaterialTheme.colorScheme.onSecondary
            )
            SeniorButton(
                text = strings.guideMe,
                onClick = {
                    if (isBusy) return@SeniorButton
                    isDone = false
                    activeJob?.cancel()
                    activeJob = scope.launch { requestNextGuidanceStep(scenarioEpoch) }
                },
                modifier = Modifier.weight(1f)
            )
        }
        // Phase 3: password-generation DEMO — fully isolated from the real
        // hardware-encrypted vault. The sandbox NEVER unlocks or mutates the
        // user's KeystoreVaultRepository; the generated demo credential lives
        // only in this screen's local state.
        if (selectedScenario == SandboxScenario.SignUp) {
            Spacer(Modifier.height(8.dp))
            if (privacyShieldActive) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.tertiaryContainer
                ) {
                    Text(
                        text = when (language) {
                            AppLanguage.ZH -> "提示：使用下方的离线密码助手生成并复制强密码 — 密码绝不离开您的手机。"
                            AppLanguage.BM -> "Tip: gunakan pembantu kata laluan luar talian di bawah untuk jana dan salin kata laluan kukuh — ia tidak pernah meninggalkan telefon anda."
                            AppLanguage.EN -> "Tip: use the offline password helper below to generate and copy a strong password — it never leaves your phone."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                        modifier = Modifier.padding(12.dp)
                    )
                }
                Spacer(Modifier.height(8.dp))
            }
            SeniorButton(
                text = strings.sandboxTryVaultButton,
                onClick = {
                    sandboxDemoPassword = com.jombantu.app.vault.PasswordGenerator.generate(
                        com.jombantu.app.vault.PasswordGenerator.Mode.MEMORABLE
                    )
                },
                containerColor = MaterialTheme.colorScheme.tertiary,
                contentColor = MaterialTheme.colorScheme.onTertiary
            )
            sandboxDemoPassword?.let { demoPwd ->
                Spacer(Modifier.height(8.dp))
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.tertiaryContainer
                ) {
                    Column(Modifier.padding(12.dp)) {
                        Text(
                            text = demoPwd,
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onTertiaryContainer
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = strings.sandboxTryVaultDone,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onTertiaryContainer
                        )
                        Spacer(Modifier.height(8.dp))
                        SeniorButton(
                            text = strings.vaultCopyPassword,
                            onClick = {
                                com.jombantu.app.vault.ClipboardSafetyHelper.copyPassword(
                                    context,
                                    demoPwd,
                                    strings.vaultCopiedToast
                                )
                            },
                            containerColor = MaterialTheme.colorScheme.secondary,
                            contentColor = MaterialTheme.colorScheme.onSecondary
                        )
                    }
                }
            }
        }
        if (isBusy) {
            Spacer(Modifier.height(8.dp))
            Text(strings.assistantThinking, style = MaterialTheme.typography.bodyMedium)
        }
        Spacer(Modifier.height(8.dp))
        SeniorButton(
            text = strings.resetScenario,
            onClick = { resetScenario(selectedScenario) },
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(16.dp))
    }
    }
}

private fun offlineSandboxTranslation(
    text: String,
    isPassword: Boolean,
    editable: Boolean,
    language: AppLanguage
): String? {
    if (isPassword) {
        return when (language) {
            AppLanguage.ZH -> "密码输入框（隐私保护）"
            AppLanguage.BM -> "Medan kata laluan (dilindungi)"
            AppLanguage.EN -> "Password field (protected)"
        }
    }
    val key = text.trim()
    val table: Map<String, Triple<String, String, String>> = mapOf(
        "Notis elektrik TNB Disember 2026" to Triple("2026 年 12 月 TNB 电费通知", "Notis elektrik TNB Disember 2026", "TNB Electricity Notice — December 2026"),
        "Jumlah bil: RM 189.50" to Triple("账单总额：RM 189.50", "Jumlah bil: RM 189.50", "Total bill: RM 189.50"),
        "Tarikh akhir pembayaran: 25 Disember 2026" to Triple("付款截止日期：2026 年 12 月 25 日", "Tarikh akhir pembayaran: 25 Disember 2026", "Payment due date: 25 December 2026"),
        "Hospital Sungai Buloh: temujanji klinik pada 18 Disember, 10:00 pagi." to Triple("双溪毛糯医院：诊所预约在 12 月 18 日上午 10:00。", "Hospital Sungai Buloh: temujanji klinik pada 18 Disember, 10:00 pagi.", "Sungai Buloh Hospital: clinic appointment on 18 Dec, 10:00 AM."),
        "Sila bawa kad pengenalan dan buku temujanji." to Triple("请携带身份证和预约簿。", "Sila bawa kad pengenalan dan buku temujanji.", "Please bring your NRIC and appointment booklet."),
        "Kod TAC anda ialah 881204. JANGAN kongsi dengan sesiapa." to Triple("您的 TAC 验证码是 881204。切勿与任何人分享。", "Kod TAC anda ialah 881204. JANGAN kongsi dengan sesiapa.", "Your TAC code is 881204. NEVER share it with anyone."),
        "Tahniah! Anda memenangi hadiah wang tunai RM10,000. Klik untuk tuntut sekarang." to Triple("⚠️ 疑似诈骗：声称您中了 RM10,000 现金大奖并要求点击领取！", "⚠️ Disyaki penipuan: mendakwa anda menang hadiah tunai RM10,000!", "⚠️ Likely scam: claims you won a RM10,000 cash prize — do NOT click!"),
        "Muat turun aplikasi keselamatan: hadiah.apk" to Triple("⚠️ 危险：要求下载不明 .apk 文件，切勿安装！", "⚠️ Bahaya: meminta muat turun fail .apk mencurigakan — jangan pasang!", "⚠️ Danger: asks to download an unknown .apk file — do NOT install!"),
        "What's on your mind?" to Triple("你在想什么？（点此发帖）", "Apa yang anda fikirkan? (Ketik untuk siar)", "What's on your mind?"),
        "Create a post" to Triple("创建帖子", "Cipta siaran", "Create a post"),
        "Saya pergi pasar pagi tadi, sayur segar murah lagi!" to Triple("我今早去巴刹了，新鲜蔬菜又便宜！", "Saya pergi pasar pagi tadi, sayur segar murah lagi!", "I went to the morning market today — fresh vegetables are cheap!"),
        "Create post" to Triple("写新帖子", "Cipta siaran", "Create post"),
        "Post text field" to Triple("帖子文字输入框", "Medan teks siaran", "Post text field"),
        "POST" to Triple("发布", "SIARKAN", "POST"),
        "Create your account" to Triple("创建您的账号", "Cipta akaun anda", "Create your account"),
        "Full name" to Triple("姓名", "Nama penuh", "Full name"),
        "Email address" to Triple("电子邮箱", "Alamat e-mel", "Email address"),
        "Next" to Triple("下一步", "Seterusnya", "Next")
    )
    table[key]?.let { (zh, bm, en) ->
        return when (language) {
            AppLanguage.ZH -> zh
            AppLanguage.BM -> bm
            AppLanguage.EN -> en
        }
    }
    if (editable && key.isBlank()) {
        return when (language) {
            AppLanguage.ZH -> "请在此填写内容"
            AppLanguage.BM -> "Sila isi medan ini"
            AppLanguage.EN -> "Please fill in this field"
        }
    }
    return null
}

@Composable
private fun SandboxNode(
    node: UiNodeItem,
    translatedText: String?,
    isHighlighted: Boolean,
    onTap: () -> Unit
) {
    // Only spin up an infinite animation while highlighted; idle nodes use a
    // static border so idle screens never run animation frames.
    val pulse by if (isHighlighted) {
        rememberInfiniteTransition(label = "pulse").animateFloat(
            initialValue = 1f,
            targetValue = 0.25f,
            animationSpec = infiniteRepeatable(tween(700), RepeatMode.Reverse),
            label = "alpha"
        )
    } else {
        remember { androidx.compose.runtime.mutableFloatStateOf(1f) }
    }
    val label = node.visibleText.ifBlank {
        when {
            node.isPassword -> "••••••••"
            node.editable -> "________"
            else -> node.contentDesc
        }
    }
    val shape = RoundedCornerShape(10.dp)
    @OptIn(ExperimentalMaterial3Api::class)
    Surface(
        onClick = { if (node.clickable || isHighlighted) onTap() },
        shape = shape,
        color = if (isHighlighted) MaterialTheme.colorScheme.secondaryContainer
        else MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .then(
                if (isHighlighted) {
                    Modifier
                        .offset { IntOffset(0, (3 * pulse).roundToInt()) }
                        .border(width = 4.dp, color = RedBox.copy(alpha = pulse.coerceIn(0.25f, 1f)), shape = shape)
                } else {
                    // Neutral hairline border so ONLY the highlighted target glows red.
                    Modifier.border(
                        width = 1.dp,
                        color = MaterialTheme.colorScheme.outlineVariant,
                        shape = shape
                    )
                }
            )
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (isHighlighted) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                    contentDescription = null,
                    tint = RedBox,
                    modifier = Modifier.alpha(0.6f + 0.4f * pulse)
                )
                Spacer(Modifier.padding(start = 6.dp))
            }
            Column {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                translatedText?.let { translated ->
                    if (translated != node.visibleText) {
                        Text(
                            text = translated,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}
