package com.jombantu.app.ui.screens

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.ReceiptLong
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.SupportAgent
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.jombantu.app.accessibility.ElderAccessibilityService
import com.jombantu.app.overlay.FloatingOverlayService
import com.jombantu.app.ui.i18n.AppLanguage
import com.jombantu.app.ui.i18n.AppStrings
import com.jombantu.app.ui.i18n.LanguageManager
import com.jombantu.app.voice.VoiceHelper
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

data class ChatMessage(
    val isUser: Boolean,
    val text: String
)

private const val MAX_RECORDING_MS = 30_000L

/** Heuristic: does this assistant reply walk the user through step-by-step guidance? */
private fun mentionsStepByStep(text: String): Boolean =
    text.contains("step", ignoreCase = true) ||
        text.contains("langkah", ignoreCase = true) ||
        text.contains("一步") ||
        text.contains("步骤") ||
        text.contains("红色方框")

@Composable
fun HomeScreen(
    strings: AppStrings,
    chatLog: SnapshotStateList<ChatMessage> = remember { mutableStateListOf() }
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val voiceHelper = remember { VoiceHelper.get(context) }

    var hasMicPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED
        )
    }
    var pendingStartOverlay by remember { mutableStateOf(false) }
    val micPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasMicPermission = granted
        if (pendingStartOverlay) {
            pendingStartOverlay = false
            // Start even if denied: granted mic enables the Android 14+ active-mic
            // FGS type, but non-voice features must still work without it.
            FloatingOverlayService.start(context)
        }
    }

    var isListening by remember { mutableStateOf(false) }
    var isTranscribing by remember { mutableStateOf(false) }
    var isThinking by remember { mutableStateOf(false) }
    var isSpeaking by remember { mutableStateOf(false) }
    var peakAmplitude by remember { mutableStateOf(0) }
    var textInput by remember { mutableStateOf("") }
    var recordingSeconds by remember { mutableIntStateOf(0) }
    val chatListState = rememberLazyListState()

    val pulseAlpha by rememberInfiniteTransition(label = "recording-pulse").animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(600), RepeatMode.Reverse),
        label = "recording-pulse-alpha"
    )
    val micPulseScale by rememberInfiniteTransition(label = "mic-pulse").animateFloat(
        initialValue = 1f,
        targetValue = 1.08f,
        animationSpec = infiniteRepeatable(tween(550), RepeatMode.Reverse),
        label = "mic-pulse-scale"
    )

    val quickTasks: List<Pair<String, ImageVector>> = listOf(
        strings.quickTaskFacebook to Icons.Filled.Share,
        strings.quickTaskTnbBill to Icons.AutoMirrored.Filled.ReceiptLong,
        strings.quickTaskScamCheck to Icons.Filled.Security,
        strings.quickTaskWhatsapp to Icons.AutoMirrored.Filled.Chat
    )

    LaunchedEffect(Unit) {
        voiceHelper.setSpeechListener(object : VoiceHelper.SpeechListener {
            override fun onSpeechStarted() { isSpeaking = true }
            override fun onSpeechFinished() { isSpeaking = false }
            override fun onSpeechFailed() { isSpeaking = false }
        })
    }

    // Detach the speech listener and release the microphone only when the Home
    // tab is actually mid-recording — never kill a floating-bubble recording
    // that is still running just because the user switched tabs.
    DisposableEffect(Unit) {
        onDispose {
            voiceHelper.setSpeechListener(null)
            if (isListening) {
                voiceHelper.cancelRecording()
            }
        }
    }

    // Live floating-helper state (service lifecycle) + accessibility connection.
    val overlayRunning by FloatingOverlayService.runningState.collectAsState()
    val accessibilityConnected by ElderAccessibilityService.isConnected.collectAsState()
    var overlayPermissionGranted by remember { mutableStateOf(Settings.canDrawOverlays(context)) }

    // Refresh permission states the moment we return from system Settings, so
    // the user can tap "Start" immediately without switching tabs.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                overlayPermissionGranted = Settings.canDrawOverlays(context)
                hasMicPermission = ContextCompat.checkSelfPermission(
                    context, Manifest.permission.RECORD_AUDIO
                ) == PackageManager.PERMISSION_GRANTED
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun toggleFloatingHelper() {
        if (overlayRunning) {
            FloatingOverlayService.stop(context)
        } else if (!overlayPermissionGranted) {
            context.startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:${context.packageName}")
                )
            )
        } else if (ContextCompat.checkSelfPermission(
                context, Manifest.permission.RECORD_AUDIO
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            pendingStartOverlay = true
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        } else {
            FloatingOverlayService.start(context)
        }
    }

    fun sendMessage(message: String) {
        if (message.isBlank()) return
        val history = chatLog.takeLast(10)
            .map { (if (it.isUser) "user" else "assistant") to it.text }
        chatLog.add(ChatMessage(isUser = true, text = message))
        isThinking = true
        scope.launch {
            try {
                val client = com.jombantu.app.api.IlmuApiClient.get(context)
                val reply = client.chatWithCompanion(
                    history = history,
                    userMessage = message,
                    language = LanguageManager.language.value
                )
                val finalReply = reply.ifBlank { strings.errorGeneric }
                chatLog.add(ChatMessage(isUser = false, text = finalReply))
                if (reply.isNotBlank()) {
                    voiceHelper.speak(finalReply, LanguageManager.language.value)
                }
            } catch (e: com.jombantu.app.api.PrivacyConsentRequiredException) {
                val consentMsg = when (LanguageManager.language.value) {
                    AppLanguage.ZH -> "您尚未开启或已撤回隐私同意，请在「设置」页重新开启后再使用云端对话。"
                    AppLanguage.BM -> "Persetujuan privasi belum aktif atau telah ditarik balik. Sila aktifkan semula di tab Tetapan."
                    AppLanguage.EN -> "Cloud AI privacy consent is not active. Please re-enable it in the Setup tab to use chat."
                }
                chatLog.add(ChatMessage(isUser = false, text = consentMsg))
            } catch (e: Exception) {
                chatLog.add(ChatMessage(isUser = false, text = strings.errorGeneric))
            } finally {
                isThinking = false
            }
        }
    }

    // Gentle trilingual prompt when no usable speech was captured.
    val noVoiceMessage = when (LanguageManager.language.value) {
        AppLanguage.ZH -> "没有听到声音 — 请再点一下麦克风，靠近一点慢慢说。"
        AppLanguage.BM -> "Tiada suara dikesan — tekan mikrofon sekali lagi dan cakap dengan jelas."
        AppLanguage.EN -> "No voice detected — tap the mic and speak clearly."
    }

    fun stopAndProcessRecording() {
        scope.launch {
            isListening = false
            if (peakAmplitude < 500) {
                voiceHelper.cancelRecording()
                chatLog.add(ChatMessage(isUser = false, text = noVoiceMessage))
                return@launch
            }
            isTranscribing = true
            val spoken = voiceHelper.stopRecordingAndTranscribe()
            isTranscribing = false
            if (spoken.isNullOrBlank() || VoiceHelper.isLikelySilenceOrIncomplete(spoken)) {
                chatLog.add(ChatMessage(isUser = false, text = noVoiceMessage))
            } else {
                sendMessage(spoken)
            }
        }
    }

    // Hard 30-second cap on any recording so the mic can never stay stuck open.
    LaunchedEffect(isListening) {
        if (!isListening) return@LaunchedEffect
        val startedAt = System.currentTimeMillis()
        while (System.currentTimeMillis() - startedAt < MAX_RECORDING_MS) {
            if (!isListening) return@LaunchedEffect
            delay(500)
        }
        if (!isListening) return@LaunchedEffect
        stopAndProcessRecording()
    }

    // Sample the mic's peak amplitude while recording so silence can be
    // detected before wasting an ASR call (or hallucinating speech).
    LaunchedEffect(isListening) {
        if (!isListening) return@LaunchedEffect
        while (isListening) {
            peakAmplitude = maxOf(peakAmplitude, voiceHelper.currentMaxAmplitude())
            delay(200)
        }
    }

    // Live elapsed-seconds counter shown while recording.
    LaunchedEffect(isListening) {
        if (!isListening) {
            recordingSeconds = 0
            return@LaunchedEffect
        }
        recordingSeconds = 0
        while (isListening && recordingSeconds < MAX_RECORDING_MS / 1000) {
            delay(1000)
            if (isListening) recordingSeconds++
        }
    }

    // Keep the newest message comfortably in view.
    LaunchedEffect(chatLog.size, isThinking) {
        val lastVisibleIndex = chatLog.size + if (isThinking) 1 else 0
        if (lastVisibleIndex > 0) {
            chatListState.animateScrollToItem(lastVisibleIndex - 1)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp)
    ) {
        // Unified floating-assistant control card: status + master toggle in one place.
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 10.dp),
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f))
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(12.dp)
                        .background(
                            color = if (overlayRunning) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.outline,
                            shape = CircleShape
                        )
                )
                Spacer(Modifier.size(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (overlayRunning) strings.floatingHelperRunning
                        else strings.helperNotRunning,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = if (accessibilityConnected) strings.accessibilityStatusOn
                        else strings.accessibilityStatusOff,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (overlayRunning && !accessibilityConnected)
                            MaterialTheme.colorScheme.tertiary
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.clickable(
                            enabled = overlayRunning && !accessibilityConnected
                        ) {
                            context.startActivity(
                                Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                            )
                        }
                    )
                }
                Spacer(Modifier.size(12.dp))
                Surface(
                    onClick = { toggleFloatingHelper() },
                    shape = RoundedCornerShape(24.dp),
                    color = if (overlayRunning) MaterialTheme.colorScheme.errorContainer
                    else MaterialTheme.colorScheme.primary,
                    contentColor = if (overlayRunning) MaterialTheme.colorScheme.onErrorContainer
                    else MaterialTheme.colorScheme.onPrimary
                ) {
                    Text(
                        text = if (overlayRunning) strings.actionStop else strings.actionStart,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp)
                    )
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        // Main content area: spacious chat, or a warm welcome with quick tasks.
        Box(modifier = Modifier.weight(1f)) {
            if (chatLog.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically)
                ) {
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(64.dp)
                                    .background(
                                        color = MaterialTheme.colorScheme.primary,
                                        shape = CircleShape
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.SupportAgent,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.size(38.dp)
                                )
                            }
                            Spacer(Modifier.height(14.dp))
                            Text(
                                text = strings.homeGreeting,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                textAlign = TextAlign.Center
                            )
                        }
                    }

                    Text(
                        text = strings.quickTasksTitle,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        quickTasks.chunked(2).forEach { pair ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                pair.forEach { (task, icon) ->
                                    Surface(
                                        onClick = { sendMessage(task) },
                                        shape = RoundedCornerShape(14.dp),
                                        color = MaterialTheme.colorScheme.surface,
                                        border = BorderStroke(
                                            1.dp,
                                            MaterialTheme.colorScheme.outline.copy(alpha = 0.6f)
                                        ),
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(72.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 12.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Icon(
                                                imageVector = icon,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(26.dp)
                                            )
                                            Spacer(Modifier.size(10.dp))
                                            Text(
                                                text = task,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurface,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                Column(modifier = Modifier.fillMaxSize()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Spacer(Modifier.weight(1f))
                        IconButton(
                            onClick = {
                                voiceHelper.stopSpeaking()
                                chatLog.clear()
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Filled.DeleteSweep,
                                contentDescription = strings.clearChat,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    LazyColumn(
                        state = chatListState,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(chatLog) { message ->
                            Column {
                                ChatBubble(
                                    message = message,
                                    onListen = {
                                        if (!isSpeaking) {
                                            scope.launch {
                                                voiceHelper.speak(
                                                    text = message.text,
                                                    language = LanguageManager.language.value
                                                )
                                            }
                                        } else {
                                            voiceHelper.stopSpeaking()
                                            isSpeaking = false
                                        }
                                    },
                                    isSpeaking = isSpeaking
                                )
                                if (!message.isUser && !overlayRunning &&
                                    mentionsStepByStep(message.text)
                                ) {
                                    Surface(
                                        onClick = { toggleFloatingHelper() },
                                        shape = RoundedCornerShape(18.dp),
                                        color = MaterialTheme.colorScheme.primaryContainer,
                                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                        modifier = Modifier.padding(start = 32.dp, top = 6.dp)
                                    ) {
                                        Text(
                                            text = strings.launchHelperPill,
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier.padding(
                                                horizontal = 14.dp,
                                                vertical = 8.dp
                                            )
                                        )
                                    }
                                }
                            }
                        }
                        if (isThinking) {
                            item {
                                Surface(
                                    shape = RoundedCornerShape(16.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant,
                                    modifier = Modifier.padding(start = 32.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.padding(14.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(22.dp),
                                            strokeWidth = 3.dp,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                        Spacer(Modifier.size(10.dp))
                                        Text(
                                            strings.assistantThinking,
                                            style = MaterialTheme.typography.bodyMedium
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        // Elevated voice & input dock.
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 2.dp,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f))
        ) {
            Column(
                modifier = Modifier
                    .imePadding()
                    .padding(12.dp)
            ) {
                if (isTranscribing) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 10.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Spacer(Modifier.size(10.dp))
                            Text(
                                text = strings.assistantThinking,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                if (isListening) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 10.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(10.dp)
                                    .background(
                                        color = MaterialTheme.colorScheme.error.copy(
                                            alpha = pulseAlpha
                                        ),
                                        shape = CircleShape
                                    )
                            )
                            Spacer(Modifier.size(10.dp))
                            Text(
                                text = strings.listeningWithSeconds.format(recordingSeconds),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = {
                            if (isListening) {
                                stopAndProcessRecording()
                            } else if (hasMicPermission) {
                                peakAmplitude = 0
                                isListening = voiceHelper.startRecording() != null
                            } else {
                                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            }
                        },
                        enabled = !isTranscribing,
                        shape = CircleShape,
                        modifier = Modifier
                            .size(60.dp)
                            .graphicsLayer(
                                scaleX = if (isListening) micPulseScale else 1f,
                                scaleY = if (isListening) micPulseScale else 1f
                            ),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isListening) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onError.takeIf { isListening }
                                ?: MaterialTheme.colorScheme.onPrimary,
                            disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                            disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    ) {
                        Icon(
                            imageVector = if (isListening) Icons.Filled.Stop else Icons.Filled.Mic,
                            contentDescription = if (isListening) strings.stopAndSend
                            else strings.tapToSpeak,
                            modifier = Modifier.size(30.dp)
                        )
                    }
                    OutlinedTextField(
                        value = textInput,
                        onValueChange = { textInput = it },
                        modifier = Modifier.weight(1f),
                        placeholder = {
                            Text(
                                strings.typeYourQuestion,
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        textStyle = MaterialTheme.typography.bodyMedium,
                        shape = RoundedCornerShape(14.dp),
                        singleLine = false,
                        maxLines = 3
                    )
                    FilledIconButton(
                        onClick = {
                            sendMessage(textInput)
                            textInput = ""
                        },
                        enabled = textInput.isNotBlank(),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.size(52.dp),
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                            disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                            disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Send,
                            contentDescription = strings.send,
                            modifier = Modifier.size(26.dp)
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun ChatBubble(
    message: ChatMessage,
    onListen: () -> Unit,
    isSpeaking: Boolean
) {
    val isUser = message.isUser
    Surface(
        shape = RoundedCornerShape(
            topStart = if (isUser) 16.dp else 4.dp,
            topEnd = if (isUser) 4.dp else 16.dp,
            bottomStart = 16.dp,
            bottomEnd = 16.dp
        ),
        color = if (isUser) MaterialTheme.colorScheme.primary
        else MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = if (isUser) 40.dp else 0.dp, end = if (isUser) 0.dp else 40.dp)
    ) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                text = message.text,
                style = MaterialTheme.typography.bodyLarge,
                color = if (isUser) MaterialTheme.colorScheme.onPrimary
                else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .weight(1f)
                    .padding(14.dp)
            )
            if (!isUser) {
                IconButton(
                    onClick = onListen,
                    modifier = Modifier.padding(end = 6.dp, bottom = 6.dp)
                ) {
                    Icon(
                        imageVector = if (isSpeaking) Icons.Filled.Stop else Icons.AutoMirrored.Filled.VolumeUp,
                        contentDescription = "Listen",
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }
    }
}
