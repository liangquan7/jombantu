package com.jombantu.app.ui.screens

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.jombantu.app.ui.i18n.AppStrings
import com.jombantu.app.ui.components.SeniorButton
import com.jombantu.app.vault.BiometricAuthHelper
import com.jombantu.app.vault.ClipboardSafetyHelper
import com.jombantu.app.vault.KeystoreVaultRepository
import com.jombantu.app.vault.PasswordGenerator
import com.jombantu.app.vault.VaultEntry
import com.jombantu.app.voice.VoiceHelper
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Phase 3 Password Vault UI: locked state (shield + biometric unlock with a
 * local 4-digit PIN fallback for devices without biometrics), unlocked state
 * (add/generate, list with show/copy/speak/delete), and the offline encrypted
 * backup export/restore dialog. 100% on-device, zero network.
 */
@Composable
fun VaultScreen(
    strings: AppStrings,
    initialPackageFilter: String? = null,
    quickGenerateSignal: Int = 0
) {
    val context = LocalContext.current
    val activity = context as? FragmentActivity
    val vault = remember { KeystoreVaultRepository.get(context) }
    val voiceHelper = remember { VoiceHelper.get(context) }

    val entries by vault.entries.collectAsState()
    // Single source of truth: the repository StateFlow drives the lock state,
    // so the 60s background auto-lock can never desync the UI.
    val isUnlocked by vault.isUnlockedState.collectAsState()
    var showUnlockError by remember { mutableStateOf(false) }
    // True ONLY when decryption actually failed after authentication
    // succeeded — never for a mere biometric sensor error/lockout.
    var showCorruptedVaultReset by remember { mutableStateOf(false) }

    // Local 4-digit Vault PIN fallback for devices with no biometrics/screen
    // lock (fresh emulators, judges' test phones).
    var showPinSetup by remember { mutableStateOf(false) }
    var showPinEnter by remember { mutableStateOf(false) }

    var showAddDialog by remember { mutableStateOf(false) }
    var showBackupDialog by remember { mutableStateOf(false) }
    var deleteTarget by remember { mutableStateOf<VaultEntry?>(null) }
    var showResetVaultConfirm by remember { mutableStateOf(false) }

    // Block screenshots/recents previews while vault secrets may be visible.
    val view = LocalView.current
    DisposableEffect(Unit) {
        val window = (view.context as? FragmentActivity)?.window
        window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE) }
    }

    // Bubble deep-link: pre-filter + quick-generate card for the foreground app.
    // Re-sync on every bubble tap so re-opening the same app restores the
    // filter even if the user previously cleared it with the ✕ chip.
    var packageFilter by remember { mutableStateOf(initialPackageFilter) }
    LaunchedEffect(initialPackageFilter, quickGenerateSignal) {
        if (initialPackageFilter != null) packageFilter = initialPackageFilter
    }
    var showQuickGenerate by remember { mutableStateOf(quickGenerateSignal > 0) }
    LaunchedEffect(quickGenerateSignal) {
        if (quickGenerateSignal > 0) {
            showQuickGenerate = true
            showAddDialog = false
        }
    }

    fun performUnlock() {
        if (vault.unlock()) {
            showUnlockError = false
            showCorruptedVaultReset = false
        } else {
            // Authentication succeeded but decryption failed: only this path
            // may ever offer the destructive vault reset.
            showUnlockError = true
            showCorruptedVaultReset = true
        }
    }

    fun onBiometricUnavailable() {
        if (BiometricAuthHelper.isVaultPinSet(context)) {
            showPinEnter = true
        } else {
            showPinSetup = true
        }
    }

    fun tryBiometricUnlock() {
        if (activity == null) {
            showUnlockError = true
            return
        }
        if (BiometricAuthHelper.canUseBiometrics(context)) {
            BiometricAuthHelper.authenticateWithBiometrics(
                activity = activity,
                title = strings.vaultUnlockTitle,
                subtitle = strings.vaultUnlockSubtitle,
                onSuccess = { performUnlock() },
                onError = { showUnlockError = true },
                onUnavailable = { onBiometricUnavailable() },
                onCancelled = { /* stay locked */ }
            )
        } else {
            onBiometricUnavailable()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp)
            .verticalScroll(rememberScrollState())
    ) {
        Text(strings.vaultTitle, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))
        Text(strings.vaultSubtitle, style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(16.dp))

        if (!isUnlocked) {
            VaultLockedState(
                strings = strings,
                showError = showUnlockError,
                onUnlock = { tryBiometricUnlock() }
            )
            if (showCorruptedVaultReset) {
                Spacer(Modifier.height(10.dp))
                SeniorButton(
                    text = strings.vaultResetCorruptedButton,
                    onClick = { showResetVaultConfirm = true },
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            // Hardware-encryption badge
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.primaryContainer
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Filled.Shield,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(Modifier.padding(start = 8.dp))
                    Text(
                        text = strings.vaultHardwareEncryptedBadge,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }
            Spacer(Modifier.height(12.dp))

            SeniorButton(
                text = strings.vaultAddEntryButton,
                onClick = { showAddDialog = true }
            )
            Spacer(Modifier.height(12.dp))

            if (showQuickGenerate && packageFilter != null) {
                QuickGenerateCard(
                    strings = strings,
                    vault = vault,
                    packageName = packageFilter!!,
                    existingEntries = entries.filter {
                        it.packageName.equals(packageFilter, ignoreCase = true)
                    },
                    onDone = { showQuickGenerate = false }
                )
                Spacer(Modifier.height(12.dp))
            }

            if (!packageFilter.isNullOrBlank()) {
                FilterChip(
                    selected = true,
                    onClick = { packageFilter = null },
                    label = { Text("✕ $packageFilter") }
                )
                Spacer(Modifier.height(8.dp))
            }

            val visibleEntries = if (packageFilter.isNullOrBlank()) {
                entries
            } else {
                entries.filter { it.packageName.equals(packageFilter, ignoreCase = true) }
            }

            if (visibleEntries.isEmpty()) {
                VaultEmptyState(strings)
            } else {
                visibleEntries.forEach { entry ->
                    VaultEntryCard(
                        strings = strings,
                        entry = entry,
                        onCopy = {
                            ClipboardSafetyHelper.copyPassword(
                                context,
                                entry.password,
                                strings.vaultCopiedToast
                            )
                        },
                        onSpeak = {
                            // Spell out secrets via offline Android TTS only — never a network TTS.
                            voiceHelper.speakLocalOnly(
                                PasswordGenerator.spellOut(
                                    entry.password,
                                    com.jombantu.app.ui.i18n.LanguageManager.language.value
                                ),
                                com.jombantu.app.ui.i18n.LanguageManager.language.value
                            )
                        },
                        onDelete = { deleteTarget = entry }
                    )
                    Spacer(Modifier.height(10.dp))
                }
            }

            SeniorButton(
                text = strings.vaultBackupButton,
                onClick = { showBackupDialog = true },
                containerColor = MaterialTheme.colorScheme.secondary,
                contentColor = MaterialTheme.colorScheme.onSecondary
            )
            Spacer(Modifier.height(8.dp))
            SeniorButton(
                text = strings.vaultLockNowButton,
                onClick = {
                    vault.lock()
                },
                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.height(24.dp))
    }

    if (showAddDialog) {
        AddVaultEntryDialog(
            strings = strings,
            initialAppLabel = packageFilter?.substringAfterLast('.')?.replaceFirstChar { it.uppercase() }
                ?: "",
            onSave = { appLabel, username, password, notes ->
                vault.saveOrUpdateEntry(
                    appLabel = appLabel,
                    packageName = packageFilter ?: appLabel,
                    username = username,
                    password = password,
                    notes = notes
                )
                showAddDialog = false
            },
            onDismiss = { showAddDialog = false }
        )
    }

    if (showBackupDialog) {
        BackupDialog(
            strings = strings,
            vault = vault,
            onDismiss = { showBackupDialog = false }
        )
    }

    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text(strings.vaultDeleteConfirmTitle, fontWeight = FontWeight.Bold) },
            text = { Text("${target.appLabel} — ${target.username}\n${strings.vaultDeleteConfirmDesc}") },
            confirmButton = {
                TextButton(onClick = {
                    vault.deleteEntry(target.id)
                    deleteTarget = null
                }) {
                    Text(strings.vaultConfirm, color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) {
                    Text(strings.settingsCancel)
                }
            }
        )
    }

    if (showResetVaultConfirm) {
        AlertDialog(
            onDismissRequest = { showResetVaultConfirm = false },
            title = { Text(strings.vaultResetConfirmTitle, fontWeight = FontWeight.Bold) },
            text = { Text(strings.vaultResetConfirmDesc) },
            confirmButton = {
                TextButton(onClick = {
                    if (vault.resetVaultWithBackup()) {
                        showResetVaultConfirm = false
                        showUnlockError = false
                        showCorruptedVaultReset = false
                    }
                }) {
                    Text(strings.vaultConfirm, color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showResetVaultConfirm = false }) {
                    Text(strings.settingsCancel)
                }
            }
        )
    }

    if (showPinSetup) {
        VaultPinSetupDialog(
            strings = strings,
            onPinSet = {
                showPinSetup = false
                performUnlock()
            },
            onDismiss = { showPinSetup = false }
        )
    }

    if (showPinEnter) {
        VaultPinEntryDialog(
            strings = strings,
            onVerified = {
                showPinEnter = false
                performUnlock()
            },
            onDismiss = { showPinEnter = false }
        )
    }
}

// ------------------------------------------------------------------
// Locked state
// ------------------------------------------------------------------

@Composable
private fun VaultLockedState(
    strings: AppStrings,
    showError: Boolean,
    onUnlock: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.primaryContainer
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Surface(
                modifier = Modifier.size(96.dp),
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.primary
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        Icons.Filled.Lock,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(48.dp)
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
            Text(
                text = strings.vaultUnlockTitle,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onPrimaryContainer
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = strings.vaultHardwareEncryptedBadge,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = strings.vaultUnlockSubtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer
            )
            Spacer(Modifier.height(20.dp))
            SeniorButton(
                text = strings.vaultUnlockButton,
                onClick = onUnlock
            )
            if (showError) {
                Spacer(Modifier.height(10.dp))
                Text(
                    text = strings.vaultUnlockFailed,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

// ------------------------------------------------------------------
// Empty state
// ------------------------------------------------------------------

@Composable
private fun VaultEmptyState(strings: AppStrings) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = strings.vaultEmptyTitle,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = strings.vaultEmptyDesc,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
    Spacer(Modifier.height(12.dp))
}

// ------------------------------------------------------------------
// Saved account card
// ------------------------------------------------------------------

@Composable
private fun VaultEntryCard(
    strings: AppStrings,
    entry: VaultEntry,
    onCopy: () -> Unit,
    onSpeak: () -> Unit,
    onDelete: () -> Unit
) {
    var visible by remember { mutableStateOf(false) }
    val dateFormat = remember { SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()) }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Filled.Shield,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(28.dp)
                )
                Spacer(Modifier.padding(start = 10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = entry.appLabel,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = entry.username,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onDelete) {
                    Icon(
                        Icons.Filled.Delete,
                        contentDescription = strings.vaultDeleteEntry,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(26.dp)
                    )
                }
            }
            Spacer(Modifier.height(10.dp))

            OutlinedTextField(
                value = entry.password,
                onValueChange = {},
                readOnly = true,
                label = {
                    if (visible) Text(strings.vaultShowPassword)
                    else Text(strings.vaultHidePassword)
                },
                textStyle = MaterialTheme.typography.bodyLarge.copy(
                    fontFamily = if (visible) FontFamily.Monospace else FontFamily.Default
                ),
                visualTransformation = if (visible) VisualTransformation.None
                else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { visible = !visible }) {
                        Icon(
                            imageVector = if (visible) Icons.Filled.VisibilityOff
                            else Icons.Filled.Visibility,
                            contentDescription = if (visible) strings.vaultHidePassword
                            else strings.vaultShowPassword,
                            modifier = Modifier.size(26.dp)
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(10.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SeniorButton(
                    text = strings.vaultCopyPassword,
                    onClick = onCopy,
                    modifier = Modifier.weight(1f),
                    containerColor = MaterialTheme.colorScheme.secondary,
                    contentColor = MaterialTheme.colorScheme.onSecondary
                )
                SeniorButton(
                    text = "🔊",
                    onClick = onSpeak,
                    modifier = Modifier.weight(0.25f)
                )
            }

            if (entry.notes.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = entry.notes,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = dateFormat.format(Date(entry.createdAt)),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

// ------------------------------------------------------------------
// Add / generate dialog
// ------------------------------------------------------------------

@Composable
private fun AddVaultEntryDialog(
    strings: AppStrings,
    initialAppLabel: String,
    onSave: (appLabel: String, username: String, password: String, notes: String) -> Unit,
    onDismiss: () -> Unit
) {
    var appLabel by remember { mutableStateOf(initialAppLabel) }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var notes by remember { mutableStateOf("") }
    var mode by remember { mutableStateOf(PasswordGenerator.Mode.MEMORABLE) }
    val context = LocalContext.current

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(strings.vaultAddEntryButton, fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = appLabel,
                    onValueChange = { appLabel = it },
                    label = { Text(strings.vaultEntryDialogAppLabel, style = MaterialTheme.typography.bodySmall) },
                    singleLine = true
                )
                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    label = { Text(strings.vaultEntryDialogUsername, style = MaterialTheme.typography.bodySmall) },
                    singleLine = true
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("密码 / Kata laluan / Password", style = MaterialTheme.typography.bodySmall) },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
                    singleLine = true
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = mode == PasswordGenerator.Mode.MEMORABLE,
                        onClick = { mode = PasswordGenerator.Mode.MEMORABLE },
                        label = { Text(strings.vaultEntryDialogModeMemorable, style = MaterialTheme.typography.labelMedium) }
                    )
                    FilterChip(
                        selected = mode == PasswordGenerator.Mode.RANDOM,
                        onClick = { mode = PasswordGenerator.Mode.RANDOM },
                        label = { Text(strings.vaultEntryDialogModeRandom, style = MaterialTheme.typography.labelMedium) }
                    )
                }
                SeniorButton(
                    text = strings.vaultEntryDialogGenerate,
                    onClick = {
                        password = PasswordGenerator.generate(mode)
                        android.widget.Toast.makeText(
                            context, strings.vaultEntryGeneratedToast, android.widget.Toast.LENGTH_SHORT
                        ).show()
                    },
                    containerColor = MaterialTheme.colorScheme.tertiary,
                    contentColor = MaterialTheme.colorScheme.onTertiary
                )
                OutlinedTextField(
                    value = notes,
                    onValueChange = { notes = it },
                    label = { Text(strings.vaultEntryDialogNotes, style = MaterialTheme.typography.bodySmall) },
                    singleLine = true
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (appLabel.isNotBlank() && password.isNotBlank()) {
                        onSave(appLabel.trim(), username.trim(), password, notes.trim())
                    }
                },
                enabled = appLabel.isNotBlank() && password.isNotBlank()
            ) {
                Text(strings.vaultSaveButton, style = MaterialTheme.typography.labelLarge)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(strings.settingsCancel, style = MaterialTheme.typography.labelLarge)
            }
        }
    )
}

// ------------------------------------------------------------------
// Quick generate card (bubble deep-link for the foreground app)
// ------------------------------------------------------------------

@Composable
private fun QuickGenerateCard(
    strings: AppStrings,
    vault: KeystoreVaultRepository,
    packageName: String,
    existingEntries: List<VaultEntry>,
    onDone: () -> Unit
) {
    val context = LocalContext.current
    // Friendly label from PackageManager (e.g. "Facebook"), falling back to
    // the last package segment when the app is uninstalled/unknown.
    val appName = remember(packageName) {
        runCatching {
            context.packageManager.getApplicationLabel(
                context.packageManager.getApplicationInfo(packageName, 0)
            ).toString()
        }.getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: packageName.substringAfterLast('.').replaceFirstChar { it.uppercase() }
    }
    var generated by remember { mutableStateOf<String?>(null) }
    var appLabel by remember(packageName) { mutableStateOf(appName) }
    var showReplaceConfirm by remember { mutableStateOf(false) }
    var showPasswords by remember { mutableStateOf(false) }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.tertiaryContainer
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(
                text = strings.vaultQuickGenerateTitle,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onTertiaryContainer
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = strings.vaultQuickGenerateDesc,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onTertiaryContainer
            )
            Spacer(Modifier.height(12.dp))

            // Saved credentials come first with 1-tap Copy + Show/Hide —
            // so the senior's existing password is never silently overwritten.
            existingEntries.forEach { entry ->
                // Row is strictly [credential column + show/hide icon] — the
                // full-width Copy button lives on its own line below so it can
                // never be crushed by the Row weight.
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = entry.username.ifBlank { entry.appLabel },
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onTertiaryContainer
                        )
                        Text(
                            text = if (showPasswords) entry.password else "••••••••",
                            style = MaterialTheme.typography.bodyLarge.copy(
                                fontFamily = if (showPasswords) FontFamily.Monospace else FontFamily.Default
                            ),
                            color = MaterialTheme.colorScheme.onTertiaryContainer
                        )
                    }
                    IconButton(onClick = { showPasswords = !showPasswords }) {
                        Icon(
                            imageVector = if (showPasswords) Icons.Filled.VisibilityOff
                            else Icons.Filled.Visibility,
                            contentDescription = if (showPasswords) strings.vaultHidePassword
                            else strings.vaultShowPassword,
                            modifier = Modifier.size(26.dp)
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                SeniorButton(
                    text = strings.vaultCopyPassword,
                    onClick = {
                        ClipboardSafetyHelper.copyPassword(
                            context,
                            entry.password,
                            strings.vaultCopiedToast
                        )
                    },
                    containerColor = MaterialTheme.colorScheme.secondary,
                    contentColor = MaterialTheme.colorScheme.onSecondary
                )
                Spacer(Modifier.height(8.dp))
            }

            generated?.let { pwd ->
                OutlinedTextField(
                    value = pwd,
                    onValueChange = {},
                    readOnly = true,
                    label = { Text("密码 / Kata laluan / Password", style = MaterialTheme.typography.bodySmall) },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(10.dp))
                SeniorButton(
                    text = strings.vaultCopyPassword,
                    onClick = {
                        ClipboardSafetyHelper.copyPassword(
                            context,
                            pwd,
                            strings.vaultCopiedToast
                        )
                    },
                    containerColor = MaterialTheme.colorScheme.secondary,
                    contentColor = MaterialTheme.colorScheme.onSecondary
                )
                Spacer(Modifier.height(10.dp))
            }

            SeniorButton(
                text = if (existingEntries.isEmpty()) strings.vaultQuickGenerateButton
                else "生成并替换密码 / Jana & Ganti / Generate & Replace",
                containerColor = if (existingEntries.isEmpty()) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.surfaceVariant,
                contentColor = if (existingEntries.isEmpty()) MaterialTheme.colorScheme.onPrimary
                else MaterialTheme.colorScheme.onSurfaceVariant,
                onClick = {
                    if (existingEntries.isEmpty()) {
                        val pwd = PasswordGenerator.generate(PasswordGenerator.Mode.MEMORABLE)
                        vault.saveOrUpdateEntry(
                            appLabel = appLabel,
                            packageName = packageName,
                            username = "",
                            password = pwd,
                            notes = ""
                        )
                        generated = pwd
                        android.widget.Toast.makeText(
                            context, strings.vaultQuickSavedToast, android.widget.Toast.LENGTH_SHORT
                        ).show()
                    } else {
                        // Overwriting a saved password is destructive — require
                        // an explicit confirmation first.
                        showReplaceConfirm = true
                    }
                }
            )
        }
    }

    if (showReplaceConfirm) {
        AlertDialog(
            onDismissRequest = { showReplaceConfirm = false },
            title = { Text("替换已保存的密码？ / Ganti kata laluan tersimpan? / Replace saved password?", fontWeight = FontWeight.Bold) },
            text = { Text("替换后将覆盖您已保存的密码——请确保您同时在应用/网站里更新它！\n\nMengganti akan memadam kata laluan tersimpan anda — pastikan anda juga mengemas kininya dalam app/laman web!\n\nReplacing will overwrite your saved password — make sure you also update it in the app/website!") },
            confirmButton = {
                TextButton(onClick = {
                    val pwd = PasswordGenerator.generate(PasswordGenerator.Mode.MEMORABLE)
                    val existing = vault.findEntriesForPackage(packageName).firstOrNull()
                    if (existing != null) {
                        vault.saveOrUpdateEntry(
                            appLabel = appLabel,
                            packageName = packageName,
                            username = existing.username,
                            password = pwd,
                            notes = existing.notes,
                            existingId = existing.id
                        )
                    } else {
                        vault.saveOrUpdateEntry(
                            appLabel = appLabel,
                            packageName = packageName,
                            username = "",
                            password = pwd,
                            notes = ""
                        )
                    }
                    generated = pwd
                    showReplaceConfirm = false
                    android.widget.Toast.makeText(
                        context, strings.vaultQuickSavedToast, android.widget.Toast.LENGTH_SHORT
                    ).show()
                }) {
                    Text(strings.vaultConfirm, color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showReplaceConfirm = false }) {
                    Text(strings.settingsCancel)
                }
            }
        )
    }
}

// ------------------------------------------------------------------
// Backup export / restore dialog
// ------------------------------------------------------------------

@Composable
private fun BackupDialog(
    strings: AppStrings,
    vault: KeystoreVaultRepository,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var isExportMode by remember { mutableStateOf(true) }
    var passphrase by remember { mutableStateOf("") }
    var passphraseConfirm by remember { mutableStateOf("") }
    var backupCodeInput by remember { mutableStateOf("") }
    var backupCodeOutput by remember { mutableStateOf<String?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var importedCount by remember { mutableStateOf<Int?>(null) }
    // The 120k-iteration PBKDF2 inside export/import is CPU-heavy — running
    // it on the Main thread stalls the whole UI on budget phones.
    var isWorking by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(strings.vaultBackupButton, fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = isExportMode,
                        onClick = { isExportMode = true },
                        label = { Text(strings.vaultBackupExportTab, style = MaterialTheme.typography.labelMedium) }
                    )
                    FilterChip(
                        selected = !isExportMode,
                        onClick = { isExportMode = false },
                        label = { Text(strings.vaultBackupImportTab, style = MaterialTheme.typography.labelMedium) }
                    )
                }

                if (isExportMode) {
                    Text(
                        text = strings.vaultBackupExportHint,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = passphrase,
                        onValueChange = { passphrase = it },
                        label = { Text(strings.vaultBackupPassphrase, style = MaterialTheme.typography.bodySmall) },
                        singleLine = true,
                        trailingIcon = {
                            // 1-tap passphrase generator so seniors never
                            // struggle typing an 8+ char passphrase.
                            IconButton(onClick = {
                                val generated = PasswordGenerator.generateBackupPassphrase()
                                passphrase = generated
                                passphraseConfirm = generated
                            }) {
                                Text(
                                    text = "🎲",
                                    style = MaterialTheme.typography.titleMedium
                                )
                            }
                        }
                    )
                    OutlinedTextField(
                        value = passphraseConfirm,
                        onValueChange = { passphraseConfirm = it },
                        label = { Text(strings.vaultBackupPassphraseConfirm, style = MaterialTheme.typography.bodySmall) },
                        singleLine = true
                    )
                    SeniorButton(
                        text = strings.vaultBackupExportButton,
                        enabled = passphrase.length >= 8 && passphrase == passphraseConfirm && !isWorking,
                        onClick = {
                            scope.launch {
                                isWorking = true
                                try {
                                    val code = withContext(Dispatchers.Default) {
                                        vault.exportEncryptedBackup(passphrase)
                                    }
                                    backupCodeOutput = code
                                    errorMessage = null
                                    ClipboardSafetyHelper.copyPassword(
                                        context, code, strings.vaultBackupCodeCopied
                                    )
                                } catch (e: Exception) {
                                    errorMessage = strings.errorGeneric
                                } finally {
                                    isWorking = false
                                }
                            }
                        }
                    )
                    backupCodeOutput?.let { code ->
                        OutlinedTextField(
                            value = code,
                            onValueChange = {},
                            readOnly = true,
                            textStyle = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace
                            ),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                } else {
                    Text(
                        text = strings.vaultBackupImportHint,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = backupCodeInput,
                        onValueChange = { backupCodeInput = it },
                        label = { Text("JOMBANTU-BACKUP-V1:...", style = MaterialTheme.typography.bodySmall) },
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                    )
                    OutlinedTextField(
                        value = passphrase,
                        onValueChange = { passphrase = it },
                        label = { Text(strings.vaultBackupPassphrase, style = MaterialTheme.typography.bodySmall) },
                        singleLine = true
                    )
                    SeniorButton(
                        text = strings.vaultBackupImportButton,
                        enabled = backupCodeInput.isNotBlank() && passphrase.length >= 8 && !isWorking,
                        onClick = {
                            scope.launch {
                                isWorking = true
                                try {
                                    val count = withContext(Dispatchers.Default) {
                                        vault.importEncryptedBackup(
                                            backupCodeInput, passphrase
                                        )
                                    }
                                    importedCount = count
                                    errorMessage = null
                                } catch (e: Exception) {
                                    errorMessage = strings.vaultBackupWrongPassphrase
                                } finally {
                                    isWorking = false
                                }
                            }
                        }
                    )
                    importedCount?.let { count ->
                        Text(
                            text = strings.vaultBackupImportedToast.format(count),
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Bold,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }

                errorMessage?.let { msg ->
                    Text(
                        text = msg,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(strings.settingsCancel, style = MaterialTheme.typography.labelLarge)
            }
        }
    )
}

// ------------------------------------------------------------------
// Local Vault PIN dialogs (fallback when no biometrics / screen lock)
// ------------------------------------------------------------------

@Composable
private fun VaultPinSetupDialog(
    strings: AppStrings,
    onPinSet: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pin by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var mismatch by remember { mutableStateOf(false) }
    // PBKDF2 hashing is CPU-heavy — keep it off the UI thread on budget phones.
    var isWorking by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(strings.vaultPinCreateTitle, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(strings.vaultPinCreateDesc, style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(
                    value = pin,
                    onValueChange = { if (it.length <= 4 && it.all { c -> c.isDigit() }) pin = it },
                    label = { Text("PIN (4)", style = MaterialTheme.typography.bodySmall) },
                    textStyle = MaterialTheme.typography.headlineSmall,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    singleLine = true
                )
                if (pin.length == 4) {
                    OutlinedTextField(
                        value = confirm,
                        onValueChange = {
                            if (it.length <= 4 && it.all { c -> c.isDigit() }) confirm = it
                        },
                        label = { Text(strings.vaultPinConfirmTitle, style = MaterialTheme.typography.bodySmall) },
                        textStyle = MaterialTheme.typography.headlineSmall,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        singleLine = true
                    )
                }
                if (mismatch) {
                    Text(
                        strings.vaultPinMismatch,
                        color = MaterialTheme.colorScheme.error,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = pin.length == 4 && confirm.length == 4 && !isWorking,
                onClick = {
                    if (pin == confirm) {
                        isWorking = true
                        scope.launch {
                            withContext(Dispatchers.Default) {
                                BiometricAuthHelper.setVaultPin(context, pin)
                            }
                            isWorking = false
                            onPinSet()
                        }
                    } else {
                        mismatch = true
                        confirm = ""
                    }
                }
            ) {
                Text(strings.vaultSaveButton, style = MaterialTheme.typography.labelLarge)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(strings.settingsCancel, style = MaterialTheme.typography.labelLarge)
            }
        }
    )
}

@Composable
private fun VaultPinEntryDialog(
    strings: AppStrings,
    onVerified: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pin by remember { mutableStateOf("") }
    var wrong by remember { mutableStateOf(false) }
    var isWorking by remember { mutableStateOf(false) }
    var lockoutSec by remember { mutableStateOf(BiometricAuthHelper.pinLockoutRemainingSec(context)) }

    // Tick the lockout countdown down so the button re-enables when it expires.
    LaunchedEffect(lockoutSec) {
        if (lockoutSec > 0) {
            kotlinx.coroutines.delay(1000L)
            lockoutSec = BiometricAuthHelper.pinLockoutRemainingSec(context)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(strings.vaultPinEnterTitle, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = pin,
                    onValueChange = {
                        if (it.length <= 4 && it.all { c -> c.isDigit() }) pin = it
                    },
                    label = { Text("PIN", style = MaterialTheme.typography.bodySmall) },
                    textStyle = MaterialTheme.typography.headlineSmall,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    singleLine = true
                )
                if (lockoutSec > 0) {
                    Text(
                        strings.vaultPinLockedOut.format(lockoutSec),
                        color = MaterialTheme.colorScheme.error,
                        fontWeight = FontWeight.Bold
                    )
                } else if (wrong) {
                    Text(
                        strings.vaultPinWrong,
                        color = MaterialTheme.colorScheme.error,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = pin.length == 4 && lockoutSec <= 0 && !isWorking,
                onClick = {
                    isWorking = true
                    scope.launch {
                        val ok = withContext(Dispatchers.Default) {
                            BiometricAuthHelper.verifyVaultPin(context, pin)
                        }
                        isWorking = false
                        if (ok) {
                            onVerified()
                        } else {
                            wrong = true
                            pin = ""
                            lockoutSec = BiometricAuthHelper.pinLockoutRemainingSec(context)
                        }
                    }
                }
            ) {
                Text(strings.vaultUnlockButton, style = MaterialTheme.typography.labelLarge)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(strings.settingsCancel, style = MaterialTheme.typography.labelLarge)
            }
        }
    )
}
