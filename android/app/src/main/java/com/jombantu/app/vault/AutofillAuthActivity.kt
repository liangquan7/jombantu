package com.jombantu.app.vault

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.service.autofill.FillResponse
import android.service.autofill.SaveInfo
import android.view.WindowManager
import android.view.autofill.AutofillId
import android.view.autofill.AutofillManager
import androidx.activity.compose.setContent
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.jombantu.app.R
import com.jombantu.app.ui.i18n.LanguageManager
import com.jombantu.app.ui.i18n.stringsFor
import com.jombantu.app.ui.theme.JomBantuTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Dedicated authentication Activity launched by Android's Autofill framework
 * when the senior taps the "Unlock Vault" dataset on a login form.
 *
 * Authenticates via BiometricPrompt or the previously registered local Vault
 * PIN, unlocks [KeystoreVaultRepository], constructs a [FillResponse] bound to
 * the exact originating field IDs and lookup key, and returns it via
 * [AutofillManager.EXTRA_AUTHENTICATION_RESULT] so the login screen fills
 * seamlessly in a single round-trip.
 */
@RequiresApi(Build.VERSION_CODES.O)
class AutofillAuthActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_LOOKUP_KEY = "autofill_lookup_key"
        const val EXTRA_USERNAME_IDS = "autofill_username_ids"
        const val EXTRA_PASSWORD_IDS = "autofill_password_ids"
        const val EXTRA_NEW_PASSWORD_IDS = "autofill_new_password_ids"
        const val EXTRA_IS_REGISTRATION = "autofill_is_registration"
        const val EXTRA_IS_CHANGE_PASSWORD = "autofill_is_change_password"
    }

    private var lookupKey: String? = null
    private var usernameIds: List<AutofillId> = emptyList()
    private var passwordIds: List<AutofillId> = emptyList()
    private var newPasswordIds: List<AutofillId> = emptyList()
    private var isRegistration: Boolean = false
    private var isChangePassword: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        LanguageManager.init(this)

        lookupKey = intent.getStringExtra(EXTRA_LOOKUP_KEY)
        usernameIds = readAutofillIds(EXTRA_USERNAME_IDS)
        passwordIds = readAutofillIds(EXTRA_PASSWORD_IDS)
        newPasswordIds = readAutofillIds(EXTRA_NEW_PASSWORD_IDS)
        isRegistration = intent.getBooleanExtra(EXTRA_IS_REGISTRATION, false)
        isChangePassword = intent.getBooleanExtra(EXTRA_IS_CHANGE_PASSWORD, false)

        if (lookupKey.isNullOrBlank() || (usernameIds.isEmpty() && passwordIds.isEmpty())) {
            cancelAndFinish()
            return
        }

        val vault = KeystoreVaultRepository.get(applicationContext)
        if (vault.isUnlocked) {
            deliverFillResponse(vault)
            return
        }

        val strings = stringsFor(LanguageManager.language.value)
        if (BiometricAuthHelper.canUseBiometrics(this)) {
            BiometricAuthHelper.authenticateWithBiometrics(
                activity = this,
                title = strings.vaultUnlockTitle,
                subtitle = strings.vaultUnlockSubtitle,
                onSuccess = { completeUnlockAndDeliver() },
                onError = { cancelAndFinish() },
                onUnavailable = { launchPinFallbackIfAllowed(vault) },
                onCancelled = { cancelAndFinish() }
            )
        } else {
            launchPinFallbackIfAllowed(vault)
        }
    }

    @Suppress("DEPRECATION")
    private fun readAutofillIds(key: String): List<AutofillId> {
        val list = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableArrayListExtra(key, AutofillId::class.java)
        } else {
            intent.getParcelableArrayListExtra(key)
        }
        return list?.filterNotNull().orEmpty()
    }

    private fun launchPinFallbackIfAllowed(vault: KeystoreVaultRepository) {
        if (!BiometricAuthHelper.isVaultPinSet(this)) {
            // Never allow registering a brand-new PIN from an autofill prompt
            // to bypass authentication on an existing vault.
            cancelAndFinish()
            return
        }
        setContent {
            JomBantuTheme {
                AutofillPinPrompt(
                    onVerified = { completeUnlockAndDeliver() },
                    onDismiss = { cancelAndFinish() }
                )
            }
        }
    }

    private fun completeUnlockAndDeliver() {
        val vault = KeystoreVaultRepository.get(applicationContext)
        if (!vault.unlock()) {
            cancelAndFinish()
            return
        }
        deliverFillResponse(vault)
    }

    private fun deliverFillResponse(vault: KeystoreVaultRepository) {
        val key = lookupKey ?: run {
            cancelAndFinish()
            return
        }
        val builder = FillResponse.Builder()
        var hasContent = false

        val matching = vault.findEntriesForPackage(key)
        val fillPrefix = getString(R.string.autofill_fill_saved)
        matching.forEach { entry ->
            ElderAutofillService.buildDatasetFromIds(
                packageName = packageName,
                usernameIds = usernameIds,
                passwordIds = ElderAutofillService.loginPasswordTargetIds(passwordIds),
                presentationText = "$fillPrefix ${entry.username.ifBlank { entry.appLabel }}",
                usernameValue = entry.username,
                passwordValue = entry.password
            )?.let { dataset ->
                builder.addDataset(dataset)
                hasContent = true
            }
        }

        if (ElderAutofillService.shouldOfferGeneratedPassword(
                isRegistration = isRegistration,
                isChangePassword = isChangePassword,
                hasSavedEntries = matching.isNotEmpty(),
                hasPasswordFields = passwordIds.isNotEmpty(),
                hasNewPasswordHint = newPasswordIds.isNotEmpty()
            )
        ) {
            val targetPwdIds = ElderAutofillService.generatedPasswordTargetIds(
                passwordIds = passwordIds,
                newPasswordIds = newPasswordIds
            )
            val generatedPwd = PasswordGenerator.generate(PasswordGenerator.Mode.RANDOM)
            ElderAutofillService.buildDatasetFromIds(
                packageName = packageName,
                usernameIds = emptyList(),
                passwordIds = targetPwdIds,
                presentationText = getString(R.string.autofill_generate_new),
                usernameValue = null,
                passwordValue = generatedPwd
            )?.let { dataset ->
                builder.addDataset(dataset)
                hasContent = true
            }
        }

        // Preserve SaveInfo so first-time logins after unlock still prompt save,
        // provided the device has system auth or a registered local Vault PIN.
        val canSave = ElderAutofillService.canPersistAutofillSave(
            hasSystemAuth = BiometricAuthHelper.canUseBiometrics(this),
            hasVaultPin = BiometricAuthHelper.isVaultPinSet(this)
        )
        if (passwordIds.isNotEmpty() && canSave) {
            val requiredIds = passwordIds.distinct().toTypedArray()
            val optionalIds = usernameIds.filterNot { it in requiredIds }.distinct().toTypedArray()
            val saveTypes = if (usernameIds.isNotEmpty()) {
                SaveInfo.SAVE_DATA_TYPE_USERNAME or SaveInfo.SAVE_DATA_TYPE_PASSWORD
            } else {
                SaveInfo.SAVE_DATA_TYPE_PASSWORD
            }
            val saveBuilder = SaveInfo.Builder(saveTypes, requiredIds)
            if (optionalIds.isNotEmpty()) {
                saveBuilder.setOptionalIds(optionalIds)
            }
            builder.setSaveInfo(saveBuilder.build())
            hasContent = true
        }

        if (!hasContent) {
            cancelAndFinish()
            return
        }

        val reply = Intent().putExtra(AutofillManager.EXTRA_AUTHENTICATION_RESULT, builder.build())
        setResult(Activity.RESULT_OK, reply)
        finish()
    }

    private fun cancelAndFinish() {
        setResult(Activity.RESULT_CANCELED)
        finish()
    }
}

@Composable
private fun AutofillPinPrompt(
    onVerified: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val language by LanguageManager.language.collectAsState()
    val strings = stringsFor(language)
    val scope = rememberCoroutineScope()
    var pin by remember { mutableStateOf("") }
    var wrong by remember { mutableStateOf(false) }
    var isWorking by remember { mutableStateOf(false) }
    var lockoutSec by remember { mutableLongStateOf(BiometricAuthHelper.pinLockoutRemainingSec(context)) }

    LaunchedEffect(lockoutSec) {
        if (lockoutSec > 0L) {
            delay(1000L)
            lockoutSec = BiometricAuthHelper.pinLockoutRemainingSec(context)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(strings.vaultPinEnterTitle, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(strings.vaultUnlockSubtitle, style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(
                    value = pin,
                    onValueChange = { if (it.length <= 4 && it.all { c -> c.isDigit() }) pin = it },
                    label = { Text("PIN (4)", style = MaterialTheme.typography.bodySmall) },
                    textStyle = MaterialTheme.typography.headlineSmall,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    singleLine = true
                )
                if (lockoutSec > 0L) {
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
                enabled = pin.length == 4 && !isWorking && lockoutSec == 0L,
                onClick = {
                    isWorking = true
                    val entered = pin
                    scope.launch {
                        val ok = withContext(Dispatchers.Default) {
                            BiometricAuthHelper.verifyVaultPin(context, entered)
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
