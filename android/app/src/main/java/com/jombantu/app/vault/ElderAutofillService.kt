package com.jombantu.app.vault

import android.app.PendingIntent
import android.app.assist.AssistStructure
import android.content.Intent
import android.os.Build
import android.os.CancellationSignal
import android.service.autofill.AutofillService
import android.service.autofill.Dataset
import android.service.autofill.FillCallback
import android.service.autofill.FillContext
import android.service.autofill.FillRequest
import android.service.autofill.FillResponse
import android.service.autofill.SaveCallback
import android.service.autofill.SaveInfo
import android.service.autofill.SaveRequest
import android.text.InputType
import android.view.View
import android.view.autofill.AutofillId
import android.view.autofill.AutofillValue
import android.widget.RemoteViews
import androidx.annotation.RequiresApi
import com.jombantu.app.R
import com.jombantu.app.accessibility.ElderAccessibilityService
import java.util.concurrent.atomic.AtomicInteger

/**
 * Mode A of the dual-mode offline password assistant: the official Android
 * AutofillService. Strictly binds credentials to verified app package IDs or
 * per-field web domains inside verified browser packages (never falling back to
 * display names), blocks native and web banking logins consistently on both
 * fill and save, returns SaveInfo even on first-time logins when the vault is
 * empty, and authenticates locked vaults via [AutofillAuthActivity] returning
 * EXTRA_AUTHENTICATION_RESULT. 100% on-device, zero cloud.
 */
@RequiresApi(Build.VERSION_CODES.O)
class ElderAutofillService : AutofillService() {

    companion object {
        private const val HINT_NEW_PASSWORD = "newPassword"
        private const val HINT_NEW_USERNAME = "newUsername"

        private val authRequestCode = AtomicInteger(1000)

        // Explicit allowlist of verified browser packages where webDomain from
        // AssistStructure is trusted to key credentials as web:<domain>.
        // Untrusted packages containing "browser"/"chrome" substrings are NOT
        // treated as browsers and stay bound strictly to their own package ID.
        internal val VERIFIED_BROWSER_PACKAGES = setOf(
            "com.android.chrome",
            "com.chrome.beta",
            "com.chrome.dev",
            "com.chrome.canary",
            "org.mozilla.firefox",
            "org.mozilla.fenix",
            "org.mozilla.focus",
            "com.microsoft.emmx",
            "com.sec.android.app.sbrowser",
            "com.brave.browser",
            "com.opera.browser",
            "com.opera.mini.native",
            "com.duckduckgo.mobile.android",
            "com.vivaldi.browser",
            "com.kiwibrowser.browser"
        )

        private const val UNLOCK_DATASET_LABEL =
            "🔓 解锁 JomBantu 密码箱 / Buka Peti Kunci / Unlock Vault"

        fun isVerifiedBrowser(packageName: String): Boolean =
            packageName.lowercase() in VERIFIED_BROWSER_PACKAGES

        /**
         * True when Autofill is allowed to persist a credential into the vault:
         * requires either system biometrics/screen lock OR a registered local
         * 4-digit Vault PIN. On lockless devices where no PIN has been set yet,
         * silently creating `vault_encrypted.bin` from Autofill would trigger
         * the existing-vault anti-bypass check and lock the user out before
         * they ever set a PIN.
         */
        fun canPersistAutofillSave(hasSystemAuth: Boolean, hasVaultPin: Boolean): Boolean =
            hasSystemAuth || hasVaultPin

        /**
         * Resolves the strict vault lookup/save key for [targetPackage] and
         * [webDomain]. Verified browsers MUST supply a non-blank domain and
         * return `web:<domain>` — if domain is missing, returns `null` so
         * unrelated websites never share the browser's package bucket.
         */
        fun resolveLookupKey(targetPackage: String, webDomain: String?): String? {
            if (targetPackage.isBlank()) return null
            if (isVerifiedBrowser(targetPackage)) {
                val cleanDomain = webDomain?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
                return cleanDomain?.let { "web:$it" }
            }
            return targetPackage
        }

        /**
         * Returns the single normalized web domain when all non-blank domains
         * bound to detected fields agree, or `null` if none exist or multiple
         * conflicting domains are present (fail closed on mixed-domain forms).
         */
        fun resolveSingleConsistentDomain(domains: List<String?>): String? {
            val normalized = domains
                .mapNotNull { it?.trim()?.lowercase()?.takeIf { d -> d.isNotBlank() } }
                .distinct()
            return if (normalized.size == 1) normalized.first() else null
        }

        fun isChangePasswordForm(allTexts: List<String>): Boolean {
            val changePasswordMarkers = listOf(
                "current password", "old password", "existing password",
                "kata laluan lama", "kata laluan semasa",
                "当前密码", "旧密码", "原密码", "舊密碼"
            )
            return allTexts.any { text ->
                val lower = text.lowercase()
                changePasswordMarkers.any { lower.contains(it) }
            }
        }

        /**
         * Offers one-tap strong password generation on verified registration
         * forms AND on WebView/single-field password screens with zero saved
         * credentials (since Chromium's AssistStructure strips non-input `<h1>`
         * headings like Google's "Create a strong password"), while never
         * clobbering an unmarked current-password field on change-password forms.
         */
        fun shouldOfferGeneratedPassword(
            isRegistration: Boolean,
            isChangePassword: Boolean,
            hasSavedEntries: Boolean,
            hasPasswordFields: Boolean,
            hasNewPasswordHint: Boolean
        ): Boolean {
            if (!hasPasswordFields) return false
            if (isRegistration) return true
            if (isChangePassword) return hasNewPasswordHint
            return !hasSavedEntries
        }

        /**
         * Pure-Kotlin registration form classifier that avoids misclassifying
         * standard login pages with a "Don't have an account? Sign up" link or
         * change-password forms containing a "Current password" field.
         */
        fun isLikelyRegistrationForm(
            hasNewPasswordHint: Boolean,
            passwordFieldCount: Int,
            allTexts: List<String>
        ): Boolean {
            if (hasNewPasswordHint) return true

            if (isChangePasswordForm(allTexts)) return false

            if (passwordFieldCount == 2) return true

            val registrationKeywords = listOf(
                "sign up", "signup", "create account", "create your account",
                "register", "registration", "daftar", "pendaftaran",
                "注册", "创建账号", "註冊", "創建賬號",
                // Multi-step sign-up password screens (e.g. Google Account
                // "Create a strong password" / "设置安全系数高的密码") that show
                // a single password box without repeating "Create account".
                "create a strong password", "create strong password",
                "create a password", "create password",
                "set a password", "set password", "choose a password",
                "cipta kata laluan", "tetapkan kata laluan",
                "设置安全系数高的密码", "设置密码", "设置新密码",
                "创建密码", "设定密码", "設定密碼", "建立密碼"
            )
            val footerLinkExclusions = listOf(
                "don't have", "don’t have", "no account", "already have",
                "forgot", "还没有", "沒有賬號", "没有账号", "忘记", "忘記",
                "belum ada", "tiada akaun", "lupa"
            )
            val loginMarkers = listOf(
                "log in", "login", "sign in", "signin", "log masuk", "登录", "登入"
            )

            val hasDedicatedRegistrationCta = allTexts.any { raw ->
                val trimmed = raw.trim()
                val lower = trimmed.lowercase()
                trimmed.length <= 36 &&
                    registrationKeywords.any { lower.contains(it) } &&
                    footerLinkExclusions.none { lower.contains(it) }
            }
            val hasLoginHeading = allTexts.any { raw ->
                val trimmed = raw.trim()
                val lower = trimmed.lowercase()
                trimmed.length <= 24 &&
                    loginMarkers.any { lower == it || lower.startsWith("$it ") }
            }
            return hasDedicatedRegistrationCta && !hasLoginHeading
        }

        /** Saved-credential login fills only the first password field on multi-field screens. */
        internal fun loginPasswordTargetIds(passwordIds: List<AutofillId>): List<AutofillId> =
            if (passwordIds.size >= 2) listOf(passwordIds.first()) else passwordIds

        /**
         * Generated passwords prefer explicitly marked `newPassword` fields;
         * on 3-field change-password forms (current/new/confirm) they target
         * only the last two fields so the current password is never clobbered.
         */
        internal fun generatedPasswordTargetIds(
            passwordIds: List<AutofillId>,
            newPasswordIds: List<AutofillId>
        ): List<AutofillId> = when {
            newPasswordIds.isNotEmpty() -> newPasswordIds
            passwordIds.size >= 3 -> passwordIds.takeLast(2)
            else -> passwordIds
        }

        private val generateRequestCode = AtomicInteger(9000)

        fun friendlyAppLabel(
            context: android.content.Context,
            lookupKey: String,
            targetPackage: String
        ): String {
            if (lookupKey.startsWith("web:")) return lookupKey.removePrefix("web:")
            if (targetPackage == "com.google.android.gms" || targetPackage == "com.google.android.gsf") {
                return "Google"
            }
            return runCatching {
                context.packageManager.getApplicationLabel(
                    context.packageManager.getApplicationInfo(targetPackage, 0)
                ).toString()
            }.getOrDefault(targetPackage.substringAfterLast('.').replaceFirstChar { it.uppercase() })
        }

        /**
         * Builds a Dataset-level authenticated "Generate & Save Strong Password"
         * suggestion. Using a dedicated PendingIntent -> AutofillAuthActivity
         * guarantees the generated password is saved atomically into the vault
         * BEFORE filling the field, avoiding Android's SaveUi suppression when
         * submitted form text matches the filled Dataset unchanged.
         */
        internal fun buildGenerateAndSaveDataset(
            context: android.content.Context,
            lookupKey: String,
            appLabel: String,
            prefilledUsername: String,
            targetPwdIds: List<AutofillId>,
            presentationText: String
        ): Dataset? {
            if (targetPwdIds.isEmpty()) return null
            val intent = Intent(context.applicationContext, AutofillAuthActivity::class.java).apply {
                putExtra(AutofillAuthActivity.EXTRA_ACTION, AutofillAuthActivity.ACTION_GENERATE_AND_SAVE)
                putExtra(AutofillAuthActivity.EXTRA_LOOKUP_KEY, lookupKey)
                putExtra(AutofillAuthActivity.EXTRA_APP_LABEL, appLabel)
                putExtra(AutofillAuthActivity.EXTRA_PREFILLED_USERNAME, prefilledUsername)
                putParcelableArrayListExtra(
                    AutofillAuthActivity.EXTRA_PASSWORD_IDS,
                    ArrayList(targetPwdIds)
                )
            }
            val reqCode = generateRequestCode.incrementAndGet()
            val pendingIntent = PendingIntent.getActivity(
                context.applicationContext,
                reqCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val presentation = RemoteViews(context.packageName, R.layout.autofill_dataset_item).apply {
                setTextViewText(R.id.autofill_dataset_label, presentationText)
            }
            return try {
                val dsBuilder = Dataset.Builder()
                    .setAuthentication(pendingIntent.intentSender)
                targetPwdIds.distinct().forEach { id ->
                    @Suppress("DEPRECATION")
                    dsBuilder.setValue(id, null, presentation)
                }
                dsBuilder.build()
            } catch (e: Exception) {
                null
            }
        }

        internal fun buildDatasetFromIds(
            packageName: String,
            usernameIds: List<AutofillId>,
            passwordIds: List<AutofillId>,
            presentationText: String,
            usernameValue: String?,
            passwordValue: String?
        ): Dataset? {
            val builder = Dataset.Builder()
            var added = false
            val presentation = RemoteViews(packageName, R.layout.autofill_dataset_item).apply {
                setTextViewText(R.id.autofill_dataset_label, presentationText)
            }

            if (!usernameValue.isNullOrBlank()) {
                usernameIds.distinct().forEach { id ->
                    builder.setValue(id, AutofillValue.forText(usernameValue), presentation)
                    added = true
                }
            }
            passwordValue?.takeIf { it.isNotBlank() }?.let { pwd ->
                passwordIds.distinct().forEach { id ->
                    builder.setValue(id, AutofillValue.forText(pwd), presentation)
                    added = true
                }
            }
            return if (added) builder.build() else null
        }
    }

    private data class BoundField(
        val node: AssistStructure.ViewNode,
        val webDomain: String?,
        val isNewPassword: Boolean = false
    )

    private data class DetectedFields(
        val usernameFields: List<BoundField>,
        val passwordFields: List<BoundField>,
        val allTexts: List<String>,
        val webDomain: String?
    ) {
        val hasUsername: Boolean get() = usernameFields.isNotEmpty()
        val hasPassword: Boolean get() = passwordFields.isNotEmpty()
        val usernameIds: List<AutofillId> get() = usernameFields.mapNotNull { it.node.autofillId }.distinct()
        val passwordIds: List<AutofillId> get() = passwordFields.mapNotNull { it.node.autofillId }.distinct()
        val newPasswordIds: List<AutofillId>
            get() = passwordFields.filter { it.isNewPassword }.mapNotNull { it.node.autofillId }.distinct()
        val hasNewPasswordHint: Boolean get() = passwordFields.any { it.isNewPassword }
    }

    private fun detectFields(context: FillContext): DetectedFields {
        val username = mutableListOf<BoundField>()
        val password = mutableListOf<BoundField>()
        val texts = mutableListOf<String>()
        val fallbackWindowDomains = mutableListOf<String>()
        val structure = context.structure

        for (i in 0 until structure.windowNodeCount) {
            walk(
                node = structure.getWindowNodeAt(i).rootViewNode,
                inheritedDomain = null,
                inheritedPasswordContainer = false,
                username = username,
                password = password,
                texts = texts,
                allDomains = fallbackWindowDomains
            )
        }
        // Prefer the domain bound directly to the detected credential fields.
        // If fields span multiple distinct domains, fail closed with null.
        val credentialDomains = (username + password).map { it.webDomain }
        val resolvedDomain = if (credentialDomains.any { !it.isNullOrBlank() }) {
            resolveSingleConsistentDomain(credentialDomains)
        } else {
            resolveSingleConsistentDomain(fallbackWindowDomains)
        }
        return DetectedFields(username, password, texts, resolvedDomain)
    }

    /**
     * Unconditionally traverses the entire view subtree while propagating
     * [inheritedDomain] and [inheritedPasswordContainer] downwards so child
     * inputs inside WebViews (e.g., Google MinuteMaid's `<div id="password">`
     * after ticking "Show password" flips `type="password"` to `type="text"`)
     * are still detected reliably.
     */
    private fun walk(
        node: AssistStructure.ViewNode?,
        inheritedDomain: String?,
        inheritedPasswordContainer: Boolean,
        username: MutableList<BoundField>,
        password: MutableList<BoundField>,
        texts: MutableList<String>,
        allDomains: MutableList<String>
    ) {
        node ?: return

        val ownDomain = node.webDomain?.trim()?.takeIf { it.isNotBlank() }
        if (ownDomain != null) allDomains.add(ownDomain)
        val effectiveDomain = ownDomain ?: inheritedDomain

        node.text?.toString()?.takeIf { it.isNotBlank() }?.let { texts.add(it) }
        node.contentDescription?.toString()?.takeIf { it.isNotBlank() }?.let { texts.add(it) }
        node.hint?.takeIf { it.isNotBlank() }?.let { texts.add(it) }

        val inputType = node.inputType
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        val klass = inputType and InputType.TYPE_MASK_CLASS

        val htmlAttrs = node.htmlInfo?.attributes.orEmpty()
        val isPasswordHtml = htmlAttrs.any { pair ->
            val key = pair.first.lowercase()
            val value = pair.second.lowercase()
            (key == "type" && value == "password") ||
                (key == "autocomplete" && (value.contains("new-password") || value.contains("current-password"))) ||
                ((key == "name" || key == "id") && looksLikePasswordById(value)) ||
                ((key == "aria-label" || key == "placeholder") && looksLikePasswordByLabel(value))
        }
        val isNewPasswordHtml = htmlAttrs.any { pair ->
            pair.first.equals("autocomplete", ignoreCase = true) &&
                pair.second.contains("new-password", ignoreCase = true)
        }

        val hints = node.autofillHints
        val isNewPwd = hints?.contains(HINT_NEW_PASSWORD) == true || isNewPasswordHtml
        val isTextInput = node.autofillType == View.AUTOFILL_TYPE_TEXT && !node.isCheckable
        val hasExplicitPasswordSignal =
            hints?.contains(View.AUTOFILL_HINT_PASSWORD) == true ||
                isNewPwd ||
                (klass == InputType.TYPE_CLASS_TEXT &&
                    (variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                        variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
                        variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)) ||
                isPasswordHtml ||
                looksLikePasswordById(node.idEntry) ||
                looksLikePasswordByLabel(node.hint)
        val hasExplicitUsernameSignal =
            hints?.any {
                it == View.AUTOFILL_HINT_USERNAME ||
                    it == HINT_NEW_USERNAME ||
                    it == View.AUTOFILL_HINT_EMAIL_ADDRESS ||
                    it == View.AUTOFILL_HINT_PHONE
            } == true || (klass == InputType.TYPE_CLASS_TEXT && (
                variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS ||
                    variation == InputType.TYPE_TEXT_VARIATION_URI
                )) ||
                looksLikeUsernameById(node.idEntry)

        if (isTextInput && hasExplicitPasswordSignal) {
            password.add(BoundField(node, effectiveDomain, isNewPassword = isNewPwd))
        } else if (isTextInput && hasExplicitUsernameSignal) {
            username.add(BoundField(node, effectiveDomain))
        } else if (isTextInput && inheritedPasswordContainer) {
            password.add(BoundField(node, effectiveDomain, isNewPassword = isNewPwd))
        }

        val childInPasswordContainer = inheritedPasswordContainer ||
            (node.autofillType != View.AUTOFILL_TYPE_TEXT && looksLikePasswordById(node.idEntry))

        // Always visit every child — never short-circuit on webDomain!
        for (i in 0 until node.childCount) {
            walk(
                node.getChildAt(i),
                effectiveDomain,
                childInPasswordContainer,
                username,
                password,
                texts,
                allDomains
            )
        }
    }

    private fun looksLikeUsernameById(idEntry: String?): Boolean {
        if (idEntry.isNullOrBlank()) return false
        val lower = idEntry.lowercase()
        return listOf("username", "email", "phone", "userid", "user_id", "account", "login")
            .any { lower.contains(it) }
    }

    private fun looksLikePasswordById(idEntry: String?): Boolean {
        if (idEntry.isNullOrBlank()) return false
        val lower = idEntry.lowercase()
        return lower.contains("password") || lower.contains("passwd") || lower.contains("kata_laluan")
    }

    private fun looksLikePasswordByLabel(label: String?): Boolean {
        if (label.isNullOrBlank()) return false
        val lower = label.trim().lowercase()
        if (lower.length > 40) return false
        return lower.contains("password") ||
            lower.contains("kata laluan") ||
            lower.contains("密码") ||
            lower.contains("密碼")
    }

    override fun onFillRequest(
        request: FillRequest,
        cancellationSignal: CancellationSignal,
        callback: FillCallback
    ) {
        val context = request.fillContexts.lastOrNull() ?: run {
            callback.onSuccess(null)
            return
        }
        val targetPackage = context.structure.activityComponent?.packageName
            ?: applicationContext.packageName
        if (targetPackage == applicationContext.packageName ||
            ElderAccessibilityService.isBankingPackage(targetPackage)
        ) {
            callback.onSuccess(null)
            return
        }

        val fields = detectFields(context)
        android.util.Log.d(
            "ElderAutofillService",
            "onFillRequest pkg=$targetPackage pwd=${fields.passwordIds.size} user=${fields.usernameIds.size} newPwd=${fields.hasNewPasswordHint}"
        )
        if (!fields.hasPassword && !fields.hasUsername) {
            callback.onSuccess(null)
            return
        }

        // Consistent banking-domain block on BOTH fill and save: banking web
        // portals opened in Chrome/Edge/Firefox never get autofill or auto-save.
        val webDomain = fields.webDomain
        if (webDomain != null && ElderAccessibilityService.isBankingDomain(webDomain)) {
            callback.onSuccess(null)
            return
        }

        // Verified browsers MUST have a resolved webDomain; otherwise fail closed.
        val lookupKey = resolveLookupKey(targetPackage, webDomain) ?: run {
            callback.onSuccess(null)
            return
        }

        val vault = KeystoreVaultRepository.get(applicationContext)
        val isChangePassword = isChangePasswordForm(fields.allTexts)
        val isRegistration = isLikelyRegistrationForm(
            hasNewPasswordHint = fields.hasNewPasswordHint,
            passwordFieldCount = fields.passwordFields.size,
            allTexts = fields.allTexts
        )
        val friendlyLabel = friendlyAppLabel(applicationContext, lookupKey, targetPackage)
        val prefilledUsername = fields.usernameFields
            .firstOrNull()
            ?.node?.autofillValue?.textValue?.toString()?.trim().orEmpty()

        val builder = FillResponse.Builder()
        var offered = false
        var hasSaveInfo = false

        if (!vault.isUnlocked) {
            // Use FillResponse-level authentication (NOT Dataset-level) so
            // AutofillAuthActivity's returned FillResponse with unlocked saved
            // credentials + generated password is accepted and displayed by
            // Android's AutofillSession immediately after biometric/PIN unlock.
            val allFieldIds = (fields.usernameIds + fields.passwordIds).distinct()
            val intentSender = buildUnlockIntentSender(
                fields = fields,
                lookupKey = lookupKey,
                appLabel = friendlyLabel,
                prefilledUsername = prefilledUsername,
                isRegistration = isRegistration,
                isChangePassword = isChangePassword
            )
            if (allFieldIds.isNotEmpty() && intentSender != null) {
                @Suppress("DEPRECATION")
                builder.setAuthentication(
                    allFieldIds.toTypedArray(),
                    intentSender,
                    datasetPresentation(UNLOCK_DATASET_LABEL)
                )
                offered = true
            }
        } else {
            // Strict exact-identity lookup ONLY — never fall back to display name.
            val fillPrefix = getString(R.string.autofill_fill_saved)
            val matching = vault.findEntriesForPackage(lookupKey)
            matching.forEach { entry ->
                buildDatasetFromIds(
                    packageName = packageName,
                    usernameIds = fields.usernameIds,
                    passwordIds = loginPasswordTargetIds(fields.passwordIds),
                    presentationText = "$fillPrefix ${entry.username.ifBlank { entry.appLabel }}",
                    usernameValue = entry.username,
                    passwordValue = entry.password
                )?.let {
                    builder.addDataset(it)
                    offered = true
                }
            }

            if (shouldOfferGeneratedPassword(
                    isRegistration = isRegistration,
                    isChangePassword = isChangePassword,
                    hasSavedEntries = matching.isNotEmpty(),
                    hasPasswordFields = fields.passwordIds.isNotEmpty(),
                    hasNewPasswordHint = fields.hasNewPasswordHint
                )
            ) {
                val targetPwdIds = generatedPasswordTargetIds(fields.passwordIds, fields.newPasswordIds)
                buildGenerateAndSaveDataset(
                    context = applicationContext,
                    lookupKey = lookupKey,
                    appLabel = friendlyLabel,
                    prefilledUsername = prefilledUsername,
                    targetPwdIds = targetPwdIds,
                    presentationText = getString(R.string.autofill_generate_new)
                )?.let {
                    builder.addDataset(it)
                    offered = true
                }
            }
        }

        // Offer SaveInfo on password forms ONLY when the user can actually
        // unlock the vault afterwards (system biometrics/screen lock OR local PIN).
        val canSave = canPersistAutofillSave(
            hasSystemAuth = BiometricAuthHelper.canUseBiometrics(applicationContext),
            hasVaultPin = BiometricAuthHelper.isVaultPinSet(applicationContext)
        )
        if (fields.passwordIds.isNotEmpty() && canSave) {
            val requiredIds = fields.passwordIds.toTypedArray()
            val optionalIds = fields.usernameIds.filterNot { it in requiredIds }.toTypedArray()
            val saveTypes = if (fields.usernameIds.isNotEmpty()) {
                SaveInfo.SAVE_DATA_TYPE_USERNAME or SaveInfo.SAVE_DATA_TYPE_PASSWORD
            } else {
                SaveInfo.SAVE_DATA_TYPE_PASSWORD
            }
            val saveBuilder = SaveInfo.Builder(saveTypes, requiredIds)
            if (optionalIds.isNotEmpty()) {
                saveBuilder.setOptionalIds(optionalIds)
            }
            builder.setSaveInfo(saveBuilder.build())
            hasSaveInfo = true
        }

        if (offered || hasSaveInfo) {
            callback.onSuccess(builder.build())
        } else {
            callback.onSuccess(null)
        }
    }

    /**
     * Builds the [android.content.IntentSender] for FillResponse-level
     * authentication when the vault is locked. Launches [AutofillAuthActivity],
     * which unlocks the vault and returns a full [FillResponse] via
     * EXTRA_AUTHENTICATION_RESULT so Android displays all matching credentials
     * and the one-tap strong password generator immediately.
     */
    private fun buildUnlockIntentSender(
        fields: DetectedFields,
        lookupKey: String,
        appLabel: String,
        prefilledUsername: String,
        isRegistration: Boolean,
        isChangePassword: Boolean
    ): android.content.IntentSender? {
        val intent = Intent(applicationContext, AutofillAuthActivity::class.java).apply {
            putExtra(AutofillAuthActivity.EXTRA_ACTION, AutofillAuthActivity.ACTION_UNLOCK_RESPONSE)
            putExtra(AutofillAuthActivity.EXTRA_LOOKUP_KEY, lookupKey)
            putExtra(AutofillAuthActivity.EXTRA_APP_LABEL, appLabel)
            putExtra(AutofillAuthActivity.EXTRA_PREFILLED_USERNAME, prefilledUsername)
            putParcelableArrayListExtra(
                AutofillAuthActivity.EXTRA_USERNAME_IDS,
                ArrayList(fields.usernameIds)
            )
            putParcelableArrayListExtra(
                AutofillAuthActivity.EXTRA_PASSWORD_IDS,
                ArrayList(fields.passwordIds)
            )
            putParcelableArrayListExtra(
                AutofillAuthActivity.EXTRA_NEW_PASSWORD_IDS,
                ArrayList(fields.newPasswordIds)
            )
            putExtra(AutofillAuthActivity.EXTRA_IS_REGISTRATION, isRegistration)
            putExtra(AutofillAuthActivity.EXTRA_IS_CHANGE_PASSWORD, isChangePassword)
        }
        val reqCode = authRequestCode.incrementAndGet()
        return runCatching {
            PendingIntent.getActivity(
                applicationContext,
                reqCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            ).intentSender
        }.getOrNull()
    }

    private fun datasetPresentation(label: String): RemoteViews =
        RemoteViews(packageName, R.layout.autofill_dataset_item).apply {
            setTextViewText(R.id.autofill_dataset_label, label)
        }

    override fun onSaveRequest(
        request: SaveRequest,
        callback: SaveCallback
    ) {
        val context = request.fillContexts.lastOrNull()
        val structure = context?.structure
        if (structure == null) {
            callback.onSuccess()
            return
        }

        val targetPackage = structure.activityComponent?.packageName
            ?: applicationContext.packageName
        if (targetPackage == applicationContext.packageName ||
            ElderAccessibilityService.isBankingPackage(targetPackage)
        ) {
            callback.onSuccess()
            return
        }

        // Collect all filled credential nodes with their inherited per-node webDomain.
        var username: String? = null
        // Require positive username likelihood (> 0) so unrelated score-0 text
        // inputs (search bars, notes, full-name fields) never become usernames.
        var usernameScore = 0
        var password: String? = null
        var preferredNewPassword: String? = null
        val credentialDomains = mutableListOf<String?>()
        val windowDomains = mutableListOf<String>()

        for (i in 0 until structure.windowNodeCount) {
            collectSavedValues(
                node = structure.getWindowNodeAt(i).rootViewNode,
                inheritedDomain = null,
                inheritedPasswordContainer = false
            ) { node, effectiveDomain, inPasswordContainer ->
                if (!node.webDomain.isNullOrBlank()) {
                    windowDomains.add(node.webDomain!!.trim())
                }
                if (node.autofillType != View.AUTOFILL_TYPE_TEXT || node.isCheckable) return@collectSavedValues
                val value = node.autofillValue?.textValue?.toString()
                if (!value.isNullOrBlank()) {
                    if (isPasswordNode(node, inPasswordContainer)) {
                        credentialDomains.add(effectiveDomain)
                        if (node.autofillHints?.contains(HINT_NEW_PASSWORD) == true) {
                            preferredNewPassword = value
                        } else {
                            password = value
                        }
                    } else {
                        val score = usernameLikelihood(node)
                        if (score > usernameScore) {
                            usernameScore = score
                            username = value
                            credentialDomains.add(effectiveDomain)
                        }
                    }
                }
            }
        }

        val resolvedDomain = if (credentialDomains.any { !it.isNullOrBlank() }) {
            resolveSingleConsistentDomain(credentialDomains)
        } else {
            resolveSingleConsistentDomain(windowDomains)
        }

        if (resolvedDomain != null && ElderAccessibilityService.isBankingDomain(resolvedDomain)) {
            callback.onSuccess()
            return
        }

        val saveKey = resolveLookupKey(targetPackage, resolvedDomain)
        if (saveKey == null) {
            callback.onSuccess()
            return
        }

        val finalPassword = preferredNewPassword ?: password
        if (finalPassword.isNullOrBlank()) {
            callback.onSuccess()
            return
        }

        val saveLabel = friendlyAppLabel(applicationContext, saveKey, targetPackage)

        if (!canPersistAutofillSave(
                hasSystemAuth = BiometricAuthHelper.canUseBiometrics(applicationContext),
                hasVaultPin = BiometricAuthHelper.isVaultPinSet(applicationContext)
            )
        ) {
            callback.onSuccess()
            return
        }

        try {
            val vault = KeystoreVaultRepository.get(applicationContext)
            vault.saveEntryFromAutofill(
                appLabel = saveLabel,
                packageName = saveKey,
                username = username ?: "",
                password = finalPassword
            )
            callback.onSuccess()
        } catch (e: Exception) {
            callback.onFailure("Could not save password locally")
        }
    }

    private fun collectSavedValues(
        node: AssistStructure.ViewNode?,
        inheritedDomain: String?,
        inheritedPasswordContainer: Boolean,
        visit: (AssistStructure.ViewNode, String?, Boolean) -> Unit
    ) {
        node ?: return
        val ownDomain = node.webDomain?.trim()?.takeIf { it.isNotBlank() }
        val effectiveDomain = ownDomain ?: inheritedDomain
        visit(node, effectiveDomain, inheritedPasswordContainer)
        val childInPasswordContainer = inheritedPasswordContainer ||
            (node.autofillType != View.AUTOFILL_TYPE_TEXT && looksLikePasswordById(node.idEntry))
        for (i in 0 until node.childCount) {
            collectSavedValues(node.getChildAt(i), effectiveDomain, childInPasswordContainer, visit)
        }
    }

    private fun isPasswordNode(
        node: AssistStructure.ViewNode,
        inheritedPasswordContainer: Boolean = false
    ): Boolean {
        val hints = node.autofillHints
        if (hints?.contains(View.AUTOFILL_HINT_PASSWORD) == true ||
            hints?.contains(HINT_NEW_PASSWORD) == true
        ) return true
        val isPasswordHtml = node.htmlInfo?.attributes?.any { pair ->
            val key = pair.first.lowercase()
            val value = pair.second.lowercase()
            (key == "type" && value == "password") ||
                (key == "autocomplete" && (value.contains("new-password") || value.contains("current-password"))) ||
                ((key == "name" || key == "id") && looksLikePasswordById(value)) ||
                ((key == "aria-label" || key == "placeholder") && looksLikePasswordByLabel(value))
        } ?: false
        if (isPasswordHtml) return true
        val variation = node.inputType and InputType.TYPE_MASK_VARIATION
        val klass = node.inputType and InputType.TYPE_MASK_CLASS
        if ((klass == InputType.TYPE_CLASS_TEXT && (
                variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                )) || looksLikePasswordById(node.idEntry) || looksLikePasswordByLabel(node.hint)
        ) return true
        return inheritedPasswordContainer && usernameLikelihood(node) == 0
    }

    private fun usernameLikelihood(node: AssistStructure.ViewNode): Int {
        val hints = node.autofillHints
        if (hints != null) {
            if (hints.contains(View.AUTOFILL_HINT_USERNAME) || hints.contains(HINT_NEW_USERNAME)) return 3
            if (hints.contains(View.AUTOFILL_HINT_EMAIL_ADDRESS)) return 2
            if (hints.contains(View.AUTOFILL_HINT_PHONE)) return 2
        }
        val klass = node.inputType and InputType.TYPE_MASK_CLASS
        val variation = node.inputType and InputType.TYPE_MASK_VARIATION
        if (klass == InputType.TYPE_CLASS_TEXT && variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS) {
            return 2
        }
        val idEntry = node.idEntry?.lowercase() ?: return 0
        return when {
            idEntry.contains("username") || idEntry.contains("userid") ||
                idEntry.contains("user_id") || idEntry.contains("account") ||
                idEntry.contains("login") -> 3
            idEntry.contains("email") -> 2
            idEntry.contains("phone") -> 2
            else -> 0
        }
    }
}
