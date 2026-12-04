package com.jombantu.app.ui.screens

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.jombantu.app.accessibility.ElderAccessibilityService
import com.jombantu.app.overlay.FloatingOverlayService
import com.jombantu.app.ui.i18n.AppLanguage
import com.jombantu.app.ui.i18n.AppStrings
import com.jombantu.app.ui.i18n.LanguageManager
import com.jombantu.app.ui.i18n.stringsFor
import com.jombantu.app.ui.components.SeniorButton
import com.jombantu.app.voice.VoiceHelper
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

data class ChatMessage(
    val isUser: Boolean,
    val text: String
)

private const val MAX_RECORDING_MS = 30_000L

@Composable
fun HomeScreen(strings: AppStrings) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val voiceHelper = remember { VoiceHelper.get(context) }

    var hasMicPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED
        )
    }
    val micPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> hasMicPermission = granted }

    var isListening by remember { mutableStateOf(false) }
    var isThinking by remember { mutableStateOf(false) }
    var isSpeaking by remember { mutableStateOf(false) }
    var textInput by remember { mutableStateOf("") }
    val chatLog = remember { mutableStateListOf<ChatMessage>() }

    val quickTasks = listOf(
        strings.quickTaskFacebook,
        strings.quickTaskTnbBill,
        strings.quickTaskScamCheck,
        strings.quickTaskWhatsapp
    )

    LaunchedEffect(Unit) {
        voiceHelper.setSpeechListener(object : VoiceHelper.SpeechListener {
            override fun onSpeechStarted() { isSpeaking = true }
            override fun onSpeechFinished() { isSpeaking = false }
            override fun onSpeechFailed() { isSpeaking = false }
        })
    }

    // Release the microphone the moment the user leaves the Home tab.
    DisposableEffect(Unit) {
        onDispose { voiceHelper.cancelRecording() }
    }

    // Live floating-helper state (service lifecycle) + accessibility connection.
    val overlayRunning by FloatingOverlayService.runningState.collectAsState()
    val accessibilityConnected by ElderAccessibilityService.isConnected.collectAsState()
    val overlayPermissionGranted = Settings.canDrawOverlays(context)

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
            } catch (e: Exception) {
                chatLog.add(ChatMessage(isUser = false, text = strings.errorGeneric))
            } finally {
                isThinking = false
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
        val spoken = voiceHelper.stopRecordingAndTranscribe()
        isListening = false
        spoken?.let { sendMessage(it) }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp)
    ) {
        // Assistant status banner
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp),
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.primaryContainer
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(14.dp)
                        .background(
                            color = if (isListening) MaterialTheme.colorScheme.secondary
                            else MaterialTheme.colorScheme.primary,
                            shape = CircleShape
                        )
                )
                Spacer(Modifier.size(12.dp))
                Text(
                    text = when {
                        isListening -> strings.assistantListening
                        isThinking -> strings.assistantThinking
                        else -> strings.assistantReady
                    },
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
        }

        Spacer(Modifier.height(8.dp))

        // Floating helper master toggle — most prominent action for seniors.
        SeniorButton(
            text = if (overlayRunning) strings.stopFloatingHelper else strings.startFloatingHelper,
            onClick = { toggleFloatingHelper() },
            containerColor = if (overlayRunning) MaterialTheme.colorScheme.errorContainer
            else MaterialTheme.colorScheme.secondary,
            contentColor = if (overlayRunning) MaterialTheme.colorScheme.onErrorContainer
            else MaterialTheme.colorScheme.onSecondaryContainer
        )
        if (overlayRunning) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(12.dp)
                        .background(
                            color = if (accessibilityConnected) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.tertiary,
                            shape = CircleShape
                        )
                )
                Spacer(Modifier.size(8.dp))
                Text(
                    text = if (accessibilityConnected) strings.floatingHelperRunning
                    else strings.guidanceNeedsAccessibility,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (accessibilityConnected) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.tertiary,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        // Chat conversation list
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(chatLog) { message ->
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
                        }
                    },
                    isSpeaking = isSpeaking
                )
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
                            Text(strings.assistantThinking, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        // Quick action chips (compact 2x2 grid so chat history stays prominent)
        Text(
            text = strings.quickTasksTitle,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold
        )
        Spacer(Modifier.height(6.dp))
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            quickTasks.chunked(2).forEach { pair ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    pair.forEach { task ->
                        SeniorButton(
                            text = task,
                            onClick = { sendMessage(task) },
                            modifier = Modifier.weight(1f),
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        // Giant tap-to-speak button + text input row
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier.size(76.dp),
                contentAlignment = Alignment.Center
            ) {
                androidx.compose.material3.Button(
                    onClick = {
                        if (isListening) {
                            scope.launch {
                                val spoken = voiceHelper.stopRecordingAndTranscribe()
                                isListening = false
                                spoken?.let { sendMessage(it) }
                            }
                        } else if (hasMicPermission) {
                            isListening = voiceHelper.startRecording() != null
                        } else {
                            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    },
                    shape = CircleShape,
                    modifier = Modifier.size(76.dp),
                    colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                        containerColor = if (isListening) MaterialTheme.colorScheme.tertiary
                        else MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                        disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                        disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                ) {
                    Icon(
                        imageVector = if (isListening) Icons.Filled.Stop else Icons.Filled.Mic,
                        contentDescription = if (isListening) strings.stopAndSend else strings.tapToSpeak,
                        modifier = Modifier.size(34.dp)
                    )
                }
            }
            OutlinedTextField(
                value = textInput,
                onValueChange = { textInput = it },
                modifier = Modifier.weight(1f),
                placeholder = { Text(strings.typeYourQuestion, style = MaterialTheme.typography.bodyMedium) },
                textStyle = MaterialTheme.typography.bodyLarge,
                shape = RoundedCornerShape(14.dp),
                maxLines = 3
            )
            androidx.compose.material3.Button(
                onClick = {
                    sendMessage(textInput)
                    textInput = ""
                },
                enabled = textInput.isNotBlank(),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.height(56.dp).widthIn(min = 76.dp),
                colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                    disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant
                )
            ) {
                Text(strings.send, style = MaterialTheme.typography.labelLarge)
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
                        imageVector = if (isSpeaking) Icons.Filled.Stop else Icons.Filled.VolumeUp,
                        contentDescription = "Listen",
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }
    }
}
