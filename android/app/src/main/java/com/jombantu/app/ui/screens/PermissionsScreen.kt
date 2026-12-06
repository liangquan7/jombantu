package com.jombantu.app.ui.screens

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Accessibility
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PictureInPicture
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.compose.runtime.collectAsState
import com.jombantu.app.accessibility.ElderAccessibilityService
import com.jombantu.app.api.AssistantVoice
import com.jombantu.app.api.IlmuApiClient
import com.jombantu.app.ui.i18n.AppStrings
import com.jombantu.app.ui.i18n.LanguageManager
import com.jombantu.app.ui.components.SeniorButton
import com.jombantu.app.voice.VoiceHelper
import kotlinx.coroutines.launch

@Composable
fun PermissionsScreen(strings: AppStrings) {
    val context = LocalContext.current
    val language by LanguageManager.language.collectAsState()

    var micGranted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED
        )
    }
    var overlayGranted by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var accessibilityEnabledInSettings by remember {
        mutableStateOf(isAccessibilityServiceEnabledInSettings(context))
    }

    // Live connection state straight from the service (updates instantly when
    // the user toggles it in system Settings, no resume needed).
    val accessibilityConnected by ElderAccessibilityService.isConnected.collectAsState()
    val accessibilityGranted = accessibilityConnected && accessibilityEnabledInSettings

    val notificationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    val micLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        micGranted = granted
        // Follow up with the notification permission on Android 13+ so the
        // overlay foreground-service notification displays cleanly.
        if (granted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    var autofillEnabled by remember { mutableStateOf(isJomBantuTheAutofillProvider(context)) }
    var bankingAssistEnabled by remember {
        mutableStateOf(ElderAccessibilityService.isBankingAssistAllowed(context))
    }
    var showBankingAssistDialog by remember { mutableStateOf(false) }
    var showPrivacyConsentDialog by remember { mutableStateOf(false) }
    var consentAccepted by remember {
        mutableStateOf(IlmuApiClient.isPrivacyConsentAccepted(context))
    }

    val privacyConsentReviewLabel = when (language) {
        com.jombantu.app.ui.i18n.AppLanguage.ZH -> "查看 / 撤回隐私同意"
        com.jombantu.app.ui.i18n.AppLanguage.BM -> "Semak / Tarik Balik Persetujuan Privasi"
        com.jombantu.app.ui.i18n.AppLanguage.EN -> "Review / Revoke Privacy Consent"
    }

    // Dynamic sequential step numbering so hiding Restricted Settings on
    // Android 8-12 never leaves a confusing gap (Step 2 -> Step 4).
    fun stepTitle(number: Int, rawTitle: String): String {
        val body = rawTitle
            .replace(Regex("^(?:Step|Langkah)\\s*\\d+\\s*[:\\-–—]?\\s*", RegexOption.IGNORE_CASE), "")
            .replace(Regex("^第\\s*\\d+\\s*步[：: ]*"), "")
            .trim()
        return when (language) {
            com.jombantu.app.ui.i18n.AppLanguage.ZH -> "第 $number 步：$body"
            com.jombantu.app.ui.i18n.AppLanguage.BM -> "Langkah $number: $body"
            com.jombantu.app.ui.i18n.AppLanguage.EN -> "Step $number: $body"
        }
    }

    // Re-check live states whenever we come back from a system Settings page.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                overlayGranted = Settings.canDrawOverlays(context)
                micGranted = ContextCompat.checkSelfPermission(
                    context, Manifest.permission.RECORD_AUDIO
                ) == PackageManager.PERMISSION_GRANTED
                accessibilityEnabledInSettings = isAccessibilityServiceEnabledInSettings(context)
                autofillEnabled = isJomBantuTheAutofillProvider(context)
                bankingAssistEnabled = ElderAccessibilityService.isBankingAssistAllowed(context)
                consentAccepted = IlmuApiClient.isPrivacyConsentAccepted(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(strings.setupTitle, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Text(strings.setupSubtitle, style = MaterialTheme.typography.bodyMedium)

        val showRestrictedCard = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
        var nextStep = 1

        PermissionCard(
            icon = { Icon(Icons.Filled.Mic, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(32.dp)) },
            title = stepTitle(nextStep++, strings.stepMic),
            description = strings.stepMicDesc,
            granted = micGranted,
            strings = strings,
            actionLabel = strings.grantPermission,
            onAction = {
                if (!micGranted) {
                    micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                    PackageManager.PERMISSION_GRANTED
                ) {
                    notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
        )

        PermissionCard(
            icon = { Icon(Icons.Filled.PictureInPicture, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(32.dp)) },
            title = stepTitle(nextStep++, strings.stepOverlay),
            description = strings.stepOverlayDesc,
            granted = overlayGranted,
            strings = strings,
            actionLabel = strings.openSettings,
            onAction = {
                if (!overlayGranted) {
                    context.startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:${context.packageName}")
                        )
                    )
                }
            }
        )

        // Android 13+ Restricted Settings unlock — manual guide + App Info deep link.
        if (showRestrictedCard) {
            PermissionCard(
                icon = { Icon(Icons.Filled.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(32.dp)) },
                title = stepTitle(nextStep++, strings.stepRestricted),
                description = strings.stepRestrictedDesc,
                granted = false,
                strings = strings,
                actionLabel = strings.openSettings,
                showGrantedBadge = false,
                onAction = {
                    context.startActivity(
                        Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:${context.packageName}")
                        )
                    )
                },
                extraGuideLines = listOf(
                    strings.restrictedGuideLine1,
                    strings.restrictedGuideLine2,
                    strings.restrictedGuideLine3
                )
            )
        }

        PermissionCard(
            icon = { Icon(Icons.Filled.Accessibility, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(32.dp)) },
            title = stepTitle(nextStep++, strings.stepAccessibility),
            description = strings.stepAccessibilityDesc,
            granted = accessibilityGranted,
            strings = strings,
            actionLabel = strings.openSettings,
            onAction = {
                context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        )

        // Optional: make JomBantu the system password autofill provider.
        PermissionCard(
            icon = { Icon(Icons.Filled.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(32.dp)) },
            title = stepTitle(nextStep, strings.stepAutofill),
            description = strings.stepAutofillDesc,
            granted = autofillEnabled,
            strings = strings,
            actionLabel = strings.openSettings,
            onAction = {
                runCatching {
                    context.startActivity(
                        Intent(
                            Settings.ACTION_REQUEST_SET_AUTOFILL_SERVICE,
                            Uri.parse("package:${context.packageName}")
                        )
                    )
                }
            }
        )

        VoicePickerCard(strings = strings)

        PrivacyShieldSettingsCard(
            strings = strings,
            enabled = bankingAssistEnabled,
            onToggle = { turnOn ->
                if (turnOn) {
                    showBankingAssistDialog = true
                } else {
                    ElderAccessibilityService.setBankingAssistAllowed(context, false)
                    bankingAssistEnabled = false
                }
            }
        )

        if (showBankingAssistDialog) {
            AlertDialog(
                onDismissRequest = { showBankingAssistDialog = false },
                title = { Text(strings.bankingAssistDialogTitle) },
                text = {
                    // Long trilingual body text must scroll instead of pushing
                    // the action buttons off-screen with large system fonts.
                    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                        Text(strings.bankingAssistDialogBody)
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        ElderAccessibilityService.setBankingAssistAllowed(context, true)
                        bankingAssistEnabled = true
                        showBankingAssistDialog = false
                    }) {
                        Text(strings.bankingAssistConfirm)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showBankingAssistDialog = false }) {
                        Text(strings.bankingAssistCancel)
                    }
                }
            )
        }

        // Secondary, low-prominence entry point for revisiting the first-launch
        // privacy consent — required for meaningful consent review/withdrawal.
        TextButton(
            onClick = { showPrivacyConsentDialog = true },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = privacyConsentReviewLabel,
                style = MaterialTheme.typography.labelLarge,
                textAlign = TextAlign.Center
            )
        }

        if (showPrivacyConsentDialog) {
            val s = when (language) {
                com.jombantu.app.ui.i18n.AppLanguage.ZH -> PrivacyConsentDialogStrings(
                    title = "隐私同意概要",
                    body = "• 屏幕文字脱敏后才送 AI 翻译（银行/电子钱包默认暂停）\n" +
                        "• 首页聊天（打字或语音）会发送到 YTL ILMU 云端；聊天文字同样先脱敏（身份证号、TAC 验证码、电子邮件与账号数字会被遮盖），但请勿在聊天中输入密码或 TAC 验证码！\n" +
                        "• 语音经 ASR 转文字后才处理\n" +
                        "• 仅在非金融应用且视觉模型需要时才截图\n" +
                        "• 密码保险箱 100% 本机硬件加密，绝不联网",
                    revokeLabel = "撤回同意",
                    reenableLabel = "重新同意启用云端助手",
                    closeLabel = "关闭",
                    revokedToast = "已撤回隐私同意，云端 AI 功能已暂停"
                )
                com.jombantu.app.ui.i18n.AppLanguage.BM -> PrivacyConsentDialogStrings(
                    title = "Ringkasan Persetujuan Privasi",
                    body = "• Teks skrin ditapis sebelum dihantar untuk terjemahan AI (bank/e-dompet dijeda secara lalai)\n" +
                        "• Sembang Utama (menaip atau suara) dihantar ke awan YTL ILMU; mesej juga disunting dahulu (IC, kod TAC, e-mel dan nombor akaun disamarkan) — jangan taip kata laluan atau kod TAC dalam sembang!\n" +
                        "• Suara diproses melalui ASR kepada teks dahulu\n" +
                        "• Tangkapan skrin hanya dalam aplikasi bukan kewangan, bila model penglihatan diperlukan\n" +
                        "• Peti Kunci kata laluan 100% disulit dalam telefon, tiada internet",
                    revokeLabel = "Tarik Balik Persetujuan",
                    reenableLabel = "Setuju Semula Aktifkan Pembantu Awan",
                    closeLabel = "Tutup",
                    revokedToast = "Persetujuan ditarik balik, ciri AI awan telah dijeda"
                )
                else -> PrivacyConsentDialogStrings(
                    title = "Privacy Consent Summary",
                    body = "• Screen text is redacted before AI translation (banking/e-wallet paused by default)\n" +
                        "• Home chat (typing or voice) is sent to YTL ILMU Cloud; chat messages are likewise redacted first (IC numbers, TAC codes, emails and account numbers are masked) — never type passwords or TAC codes into chat!\n" +
                        "• Voice is processed via ASR to text first\n" +
                        "• Screenshots only in non-financial apps when the vision fallback is needed\n" +
                        "• Password Vault is 100% hardware-encrypted on this phone, never online",
                    revokeLabel = "Revoke Consent",
                    reenableLabel = "Re-enable Cloud AI Consent",
                    closeLabel = "Close",
                    revokedToast = "Privacy consent revoked, cloud AI features paused"
                )
            }
            AlertDialog(
                onDismissRequest = { showPrivacyConsentDialog = false },
                title = { Text(s.title, fontWeight = FontWeight.Bold) },
                text = {
                    // Scrollable so the full trilingual consent summary stays
                    // readable and the revoke/re-enable buttons remain visible.
                    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                        Text(s.body, style = MaterialTheme.typography.bodyMedium)
                        if (!consentAccepted) {
                            Spacer(Modifier.height(12.dp))
                            Text(
                                "⚠️ " + when (language) {
                                    com.jombantu.app.ui.i18n.AppLanguage.ZH -> "云端 AI 功能目前已被暂停。"
                                    com.jombantu.app.ui.i18n.AppLanguage.BM -> "Ciri AI awan sedang dijeda."
                                    else -> "Cloud AI features are currently paused."
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                },
                confirmButton = {
                    if (consentAccepted) {
                        TextButton(onClick = {
                            context.getSharedPreferences("jombantu_prefs", android.content.Context.MODE_PRIVATE)
                                .edit()
                                .putBoolean("privacy_consent_accepted", false)
                                .putBoolean("privacy_consent_decided", true)
                                .apply()
                            ElderAccessibilityService.setBankingAssistAllowed(context, false)
                            bankingAssistEnabled = false
                            com.jombantu.app.overlay.FloatingOverlayService.stop(context)
                            IlmuApiClient.get(context).cancelAllRequests()
                            consentAccepted = false
                            android.widget.Toast.makeText(
                                context, s.revokedToast, android.widget.Toast.LENGTH_LONG
                            ).show()
                        }) {
                            Text(s.revokeLabel, color = MaterialTheme.colorScheme.error)
                        }
                    } else {
                        TextButton(onClick = {
                            context.getSharedPreferences("jombantu_prefs", android.content.Context.MODE_PRIVATE)
                                .edit()
                                .putBoolean("privacy_consent_accepted", true)
                                .putBoolean("privacy_consent_decided", true)
                                .apply()
                            consentAccepted = true
                            showPrivacyConsentDialog = false
                            android.widget.Toast.makeText(
                                context,
                                when (LanguageManager.language.value) {
                                    com.jombantu.app.ui.i18n.AppLanguage.ZH -> "已重新同意，云端 AI 功能已恢复"
                                    com.jombantu.app.ui.i18n.AppLanguage.BM -> "Persetujuan semula diberikan, ciri AI awan diaktifkan semula"
                                    else -> "Consent re-enabled, cloud AI features restored"
                                },
                                android.widget.Toast.LENGTH_LONG
                            ).show()
                        }) {
                            Text(s.reenableLabel)
                        }
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showPrivacyConsentDialog = false }) {
                        Text(s.closeLabel)
                    }
                }
            )
        }

        Spacer(Modifier.height(16.dp))
    }
}

private data class PrivacyConsentDialogStrings(
    val title: String,
    val body: String,
    val revokeLabel: String,
    val reenableLabel: String,
    val closeLabel: String,
    val revokedToast: String
)

/**
 * Checks Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES for our component. Used
 * together with the service's live StateFlow so the badge shows the true state.
 */
private fun isAccessibilityServiceEnabledInSettings(context: android.content.Context): Boolean {
    val enabled = Settings.Secure.getString(
        context.contentResolver,
        Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
    ) ?: return false
    val expectedClassName = ElderAccessibilityService::class.java.name
    return enabled.split(':').any { entry ->
        // Handles both the full "pkg/pkg.ServiceClass" form and Android's
        // short "pkg/.ServiceClass" form written by some Settings builds.
        val cn = ComponentName.unflattenFromString(entry) ?: return@any false
        cn.packageName == context.packageName && cn.className == expectedClassName
    }
}

/** True when JomBantu is the system's currently enabled autofill provider. */
private fun isJomBantuTheAutofillProvider(context: android.content.Context): Boolean {
    if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.O) return false
    val manager = context.getSystemService(android.view.autofill.AutofillManager::class.java)
        ?: return false
    return manager.hasEnabledAutofillServices()
}

@Composable
private fun VoicePickerCard(strings: AppStrings) {
    val context = LocalContext.current
    var selectedVoiceId by remember { mutableStateOf(IlmuApiClient.getSelectedVoiceId(context)) }
    val scope = rememberCoroutineScope()

    // App-wide singleton (private constructor, factory only): never call shutdown()
    // here — just stop any preview speech when leaving the screen.
    val voiceHelper = remember { VoiceHelper.get(context) }
    DisposableEffect(Unit) {
        onDispose { voiceHelper.stopSpeaking() }
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Filled.Mic,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(32.dp)
                )
                Spacer(Modifier.padding(8.dp))
                Text(
                    strings.voicePickerTitle,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(strings.voicePickerDesc, style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(12.dp))

            val options = listOf(
                AssistantVoice.GENTLE_FEMALE to strings.voiceGentleFemale,
                AssistantVoice.CALM_FEMALE to strings.voiceCalmFemale,
                AssistantVoice.WARM_MALE to strings.voiceWarmMale,
                AssistantVoice.BRIGHT_MALE to strings.voiceBrightMale
            )

            options.chunked(2).forEach { rowOptions ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    rowOptions.forEach { (voice, label) ->
                        val isSelected = voice.apiId == selectedVoiceId
                        Surface(
                            modifier = Modifier
                                .weight(1f)
                                .clickable {
                                    IlmuApiClient.setSelectedVoiceId(context, voice.apiId)
                                    selectedVoiceId = voice.apiId
                                },
                            shape = RoundedCornerShape(12.dp),
                            color = if (isSelected) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.surface,
                            border = if (isSelected) null
                            else BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            contentColor = if (isSelected) MaterialTheme.colorScheme.onPrimary
                            else MaterialTheme.colorScheme.onSurface
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(vertical = 14.dp, horizontal = 8.dp)
                            )
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
            }

            SeniorButton(
                text = strings.voicePreviewButton,
                onClick = {
                    scope.launch {
                        voiceHelper.speak(strings.voicePreviewSample, LanguageManager.language.value)
                    }
                },
                containerColor = MaterialTheme.colorScheme.secondary,
                contentColor = MaterialTheme.colorScheme.onSecondary
            )
        }
    }
}

@Composable
private fun PrivacyShieldSettingsCard(
    strings: AppStrings,
    enabled: Boolean,
    onToggle: (Boolean) -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Filled.Lock,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(32.dp)
                )
                Spacer(Modifier.padding(8.dp))
                Text(
                    strings.bankingAssistTitle,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                Switch(
                    checked = enabled,
                    onCheckedChange = onToggle
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = if (enabled) strings.bankingAssistDescOn else strings.bankingAssistDescOff,
                style = MaterialTheme.typography.bodyMedium
            )
        }
    }
}

@Composable
private fun PermissionCard(
    icon: @Composable () -> Unit,
    title: String,
    description: String,
    granted: Boolean,
    strings: AppStrings,
    actionLabel: String,
    onAction: () -> Unit,
    showGrantedBadge: Boolean = true,
    extraGuideLines: List<String> = emptyList()
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                icon()
                Spacer(Modifier.padding(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    if (showGrantedBadge) {
                        Text(
                            text = if (granted) strings.granted else strings.notGranted,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (granted) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.tertiary,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                if (granted) {
                    Icon(
                        Icons.Filled.CheckCircle,
                        contentDescription = strings.granted,
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(description, style = MaterialTheme.typography.bodyMedium)
            extraGuideLines.forEach { line ->
                Text(
                    text = line,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.height(12.dp))
            if (!granted) {
                SeniorButton(
                    text = actionLabel,
                    onClick = onAction,
                    containerColor = MaterialTheme.colorScheme.secondary,
                    contentColor = MaterialTheme.colorScheme.onSecondary
                )
            }
        }
    }
}
