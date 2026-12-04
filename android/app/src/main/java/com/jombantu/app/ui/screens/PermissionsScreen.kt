package com.jombantu.app.ui.screens

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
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

    val micLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> micGranted = granted }

    var autofillEnabled by remember { mutableStateOf(isJomBantuTheAutofillProvider(context)) }
    var bankingAssistEnabled by remember {
        mutableStateOf(ElderAccessibilityService.isBankingAssistAllowed(context))
    }
    var showBankingAssistDialog by remember { mutableStateOf(false) }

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

        PermissionCard(
            icon = { Icon(Icons.Filled.Mic, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(32.dp)) },
            title = strings.stepMic,
            description = strings.stepMicDesc,
            granted = micGranted,
            strings = strings,
            actionLabel = strings.grantPermission,
            onAction = {
                if (!micGranted) {
                    micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                }
            }
        )

        PermissionCard(
            icon = { Icon(Icons.Filled.PictureInPicture, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(32.dp)) },
            title = strings.stepOverlay,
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
        PermissionCard(
            icon = { Icon(Icons.Filled.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(32.dp)) },
            title = strings.stepRestricted,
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

        PermissionCard(
            icon = { Icon(Icons.Filled.Accessibility, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(32.dp)) },
            title = strings.stepAccessibility,
            description = strings.stepAccessibilityDesc,
            granted = accessibilityGranted,
            strings = strings,
            actionLabel = strings.openSettings,
            onAction = {
                context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        )

        // Step 5 (optional): make JomBantu the system password autofill provider.
        PermissionCard(
            icon = { Icon(Icons.Filled.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(32.dp)) },
            title = strings.stepAutofill,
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
                text = { Text(strings.bankingAssistDialogBody) },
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

        Spacer(Modifier.height(16.dp))
    }
}

/**
 * Checks Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES for our component. Used
 * together with the service's live StateFlow so the badge shows the true state.
 */
private fun isAccessibilityServiceEnabledInSettings(context: android.content.Context): Boolean {
    val expected = "com.jombantu.app/com.jombantu.app.accessibility.ElderAccessibilityService"
    val enabled = Settings.Secure.getString(
        context.contentResolver,
        Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
    ) ?: return false
    return enabled.split(':').any { it.equals(expected, ignoreCase = true) }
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
                AssistantVoice.BRIGHT_FEMALE to strings.voiceBrightFemale,
                AssistantVoice.WARM_FEMALE to strings.voiceWarmFemale,
                AssistantVoice.CALM_MALE to strings.voiceCalmMale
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
