package com.jombantu.app.vault

import android.app.assist.AssistStructure
import android.app.PendingIntent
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

/**
 * Mode A of the dual-mode offline password assistant: the official Android
 * AutofillService. Detects login/registration fields by inputType / hint
 * heuristics, offers a one-tap "generate strong new password & save locally"
 * prompt whenever the user is creating an account, offers saved vault entries
 * when unlocked, and stores newly submitted credentials into the hardware-encrypted
 * [KeystoreVaultRepository] via onSaveRequest — 100% on-device, zero cloud.
 */
@RequiresApi(Build.VERSION_CODES.O)
class ElderAutofillService : AutofillService() {

    companion object {
        private const val HINT_NEW_PASSWORD = "newPassword"
        private const val HINT_NEW_USERNAME = "newUsername"

        // Packages where fill targets are websites, not apps — credentials are
        // keyed per web domain instead of per browser package.
        private val BROWSER_PACKAGE_MARKERS = listOf(
            "chrome", "firefox", "mozilla", "edge", "emmx", "brave",
            "opera", "sbrowser", "browser", "duckduckgo"
        )
        private const val UNLOCK_DATASET_LABEL =
            "🔓 解锁 JomBantu 密码箱 / Buka Peti Kunci / Unlock Vault"

        // Mirrors ElderAccessibilityService.BANKING_DOMAINS: banking logins
        // opened inside a mobile browser must never be auto-saved.
        private val BANKING_DOMAIN_MARKERS = listOf(
            "maybank2u", "cimbclicks", "pbebank", "hlb.com.my", "hongleongconnect",
            "rhbgroup", "ambank", "bankislam", "affinonline", "allianceonline",
            "uob.com.my", "ocbc.com.my", "mybsn", "touchngo", "tngdigital", "gxbank"
        )
    }

    private data class DetectedFields(
        val usernameFields: List<AssistStructure.ViewNode>,
        val passwordFields: List<AssistStructure.ViewNode>,
        val allTexts: List<String>,
        val webDomain: String?
    ) {
        val hasUsername: Boolean get() = usernameFields.isNotEmpty()
        val hasPassword: Boolean get() = passwordFields.isNotEmpty()
    }

    private fun detectFields(context: FillContext): DetectedFields {
        val username = mutableListOf<AssistStructure.ViewNode>()
        val password = mutableListOf<AssistStructure.ViewNode>()
        val texts = mutableListOf<String>()
        var webDomain: String? = null
        val structure = context.structure

        for (i in 0 until structure.windowNodeCount) {
            webDomain = walk(
                structure.getWindowNodeAt(i).rootViewNode,
                username,
                password,
                texts
            ) ?: webDomain
        }
        return DetectedFields(username, password, texts, webDomain?.takeIf { it.isNotBlank() })
    }

    /** Returns a web domain found on this node (browsers attach it to web-content nodes). */
    private fun walk(
        node: AssistStructure.ViewNode?,
        username: MutableList<AssistStructure.ViewNode>,
        password: MutableList<AssistStructure.ViewNode>,
        texts: MutableList<String>
    ): String? {
        node ?: return null

        // Never return early: a web-content node with webDomain may wrap the
        // username/password fields as its children, so we must keep walking.
        var foundDomain: String? = node.webDomain?.takeIf { it.isNotBlank() }
        node.text?.toString()?.takeIf { it.isNotBlank() }?.let { texts.add(it) }
        node.contentDescription?.toString()?.takeIf { it.isNotBlank() }?.let { texts.add(it) }
        node.hint?.takeIf { it.isNotBlank() }?.let { texts.add(it) }

        // Only real text fields can hold credentials — buttons and links
        // (e.g. "forgot_password") must never be misclassified as inputs,
        // though we still recurse into their children.
        val inputType = node.inputType
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        val klass = inputType and InputType.TYPE_MASK_CLASS

        val isPasswordHtml = node.htmlInfo?.attributes?.any { pair ->
            pair.first.equals("type", ignoreCase = true) &&
                pair.second.equals("password", ignoreCase = true)
        } ?: false

        val hints = node.autofillHints
        if (node.autofillType == View.AUTOFILL_TYPE_TEXT &&
            (hints?.contains(View.AUTOFILL_HINT_PASSWORD) == true ||
            hints?.contains(HINT_NEW_PASSWORD) == true ||
            (klass == InputType.TYPE_CLASS_TEXT &&
                (variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)) ||
            isPasswordHtml ||
            looksLikePasswordById(node.idEntry))
        ) {
            password.add(node)
        } else if (node.autofillType == View.AUTOFILL_TYPE_TEXT &&
            (hints?.any {
                it == View.AUTOFILL_HINT_USERNAME ||
                    it == HINT_NEW_USERNAME ||
                    it == View.AUTOFILL_HINT_EMAIL_ADDRESS ||
                    it == View.AUTOFILL_HINT_PHONE
            } == true || (klass == InputType.TYPE_CLASS_TEXT && (
                variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS ||
                    variation == InputType.TYPE_TEXT_VARIATION_URI
                )) ||
            looksLikeUsernameById(node.idEntry))
        ) {
            username.add(node)
        }

        for (i in 0 until node.childCount) {
            foundDomain = foundDomain ?: walk(node.getChildAt(i), username, password, texts)
        }
        return foundDomain
    }

    /**
     * True when the screen looks like a Sign-Up / Registration form (not a
     * plain login): a newPassword hint, password + confirm-password fields,
     * or registration keywords in labels/buttons (EN / BM / ZH).
     */
    private fun isLikelyRegistrationForm(
        fields: DetectedFields,
        allTexts: List<String>
    ): Boolean {
        if (fields.passwordFields.any { node ->
                node.autofillHints?.contains(HINT_NEW_PASSWORD) == true
            }
        ) return true
        if (fields.passwordFields.size >= 2) return true

        val registrationKeywords = listOf(
            "sign up", "signup", "create account", "register", "registration",
            "daftar", "pendaftaran", "注册", "创建账号", "註冊", "創建賬號"
        )
        return allTexts.any { text ->
            val lower = text.lowercase()
            registrationKeywords.any { keyword -> lower.contains(keyword) }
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

    private fun isBankingDomain(domain: String): Boolean {
        val lower = domain.lowercase()
        return BANKING_DOMAIN_MARKERS.any { lower.contains(it) }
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
        val fields = detectFields(context)
        if (!fields.hasPassword && !fields.hasUsername) {
            callback.onSuccess(null)
            return
        }

        val targetPackage = context.structure.activityComponent?.packageName
            ?: applicationContext.packageName
        if (targetPackage == applicationContext.packageName ||
            com.jombantu.app.accessibility.ElderAccessibilityService.isBankingPackage(targetPackage)
        ) {
            callback.onSuccess(null)
            return
        }

        val vault = KeystoreVaultRepository.get(applicationContext)
        // Browser web-domain keying: inside a browser, credentials belong to
        // the website (web:<domain>), not the browser package — so Chrome and
        // Firefox share the same site login, and sites never collide.
        val isBrowser = BROWSER_PACKAGE_MARKERS.any { targetPackage.contains(it, ignoreCase = true) }
        val webDomain = fields.webDomain?.takeIf { it.isNotBlank() }
        val lookupKey = if (isBrowser && webDomain != null) {
            "web:${webDomain.lowercase()}"
        } else {
            targetPackage
        }
        val appLabel = if (isBrowser && webDomain != null) webDomain else appLabelFor(targetPackage)
        val builder = FillResponse.Builder()
        var offered = false

        // Locked-vault unlock dataset: seniors can unlock the vault right from
        // any login screen instead of digging through the app.
        if (!vault.isUnlocked) {
            if (fields.usernameFields.isNotEmpty() || fields.passwordFields.isNotEmpty()) {
                buildUnlockDataset(fields, lookupKey)?.let {
                    builder.addDataset(it)
                    offered = true
                }
            }
        } else {
            // Offer existing saved credentials once the senior has unlocked the Vault in-app.
            findEntriesForApp(vault, lookupKey, appLabel).forEach { entry ->
                buildDataset(
                    fields = fields,
                    presentationText = getString(R.string.autofill_fill_saved) + " ${entry.username}",
                    usernameValue = entry.username,
                    passwordValue = entry.password
                )?.let {
                    builder.addDataset(it)
                    offered = true
                }
            }
        }

        // One-tap strong password generation & local encrypted save — ONLY on
        // registration/sign-up forms; never spam login screens while locked.
        // RANDOM mode because the system types it.
        if (isLikelyRegistrationForm(fields, fields.allTexts) && fields.passwordFields.isNotEmpty()) {
            val generatedPwd = PasswordGenerator.generate(PasswordGenerator.Mode.RANDOM)
            buildDataset(
                fields = fields,
                presentationText = getString(R.string.autofill_generate_new),
                usernameValue = null,
                passwordValue = generatedPwd
            )?.let {
                builder.addDataset(it)
                offered = true
            }
        }

        // Offer to save whatever credentials the user submits on password forms.
        if (fields.hasPassword) {
            val ids = fieldIds(fields)
            if (ids.isNotEmpty()) {
                val saveTypes = if (fields.hasUsername) {
                    SaveInfo.SAVE_DATA_TYPE_USERNAME or SaveInfo.SAVE_DATA_TYPE_PASSWORD
                } else {
                    SaveInfo.SAVE_DATA_TYPE_PASSWORD
                }
                builder.setSaveInfo(SaveInfo.Builder(saveTypes, ids).build())
            }
        }

        if (offered) {
            callback.onSuccess(builder.build())
        } else {
            callback.onSuccess(null)
        }
    }

    private fun fieldIds(fields: DetectedFields): Array<AutofillId> =
        (fields.usernameFields + fields.passwordFields)
            .mapNotNull { it.autofillId }
            .distinct()
            .toTypedArray()

    private fun findEntriesForApp(
        vault: KeystoreVaultRepository,
        packageName: String,
        appLabel: String
    ): List<VaultEntry> {
        val byPackage = vault.findEntriesForPackage(packageName)
        if (byPackage.isNotEmpty()) return byPackage
        return vault.entries.value.filter { it.appLabel.equals(appLabel, ignoreCase = true) }
    }

    /**
     * Dataset shown when the vault is locked: tapping it opens MainActivity
     * with ACTION_OPEN_VAULT so the senior can unlock (fingerprint/PIN) right
     * from the login screen, then re-focus the field to autofill. Anchored to
     * the first fillable field with a null value (the standard
     * authentication-dataset pattern — Android resolves the field after unlock).
     */
    private fun buildUnlockDataset(fields: DetectedFields, lookupKey: String): Dataset? {
        val anchorId = fields.usernameFields.firstOrNull()?.autofillId
            ?: fields.passwordFields.firstOrNull()?.autofillId
            ?: return null
        val intent = Intent(
            applicationContext,
            com.jombantu.app.MainActivity::class.java
        ).apply {
            action = com.jombantu.app.MainActivity.ACTION_OPEN_VAULT
            putExtra(com.jombantu.app.MainActivity.EXTRA_VAULT_PACKAGE, lookupKey)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val pendingIntent = PendingIntent.getActivity(
            applicationContext,
            0,
            intent,
            PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return try {
            Dataset.Builder()
                .setAuthentication(pendingIntent.intentSender)
                .setValue(anchorId, null, datasetPresentation(UNLOCK_DATASET_LABEL))
                .build()
        } catch (e: Exception) {
            null
        }
    }

    private fun buildDataset(
        fields: DetectedFields,
        presentationText: String,
        usernameValue: String?,
        passwordValue: String?
    ): Dataset? {
        val builder = Dataset.Builder()
        var added = false

        // Blank strings must never fill a field — a dataset value of "" would
        // clear whatever the user already typed.
        if (!usernameValue.isNullOrBlank()) {
            fields.usernameFields.forEach { node ->
                node.autofillId?.let {
                    builder.setValue(
                        it,
                        AutofillValue.forText(usernameValue),
                        datasetPresentation(presentationText)
                    )
                    added = true
                }
            }
        }
        passwordValue?.takeIf { it.isNotBlank() }?.let { pwd ->
            fields.passwordFields.forEach { node ->
                node.autofillId?.let {
                    builder.setValue(
                        it,
                        AutofillValue.forText(pwd),
                        datasetPresentation(presentationText)
                    )
                    added = true
                }
            }
        }
        // Dataset.Builder.build() throws IllegalStateException when no values
        // were added — only offer a dataset that actually fills something.
        return if (added) builder.build() else null
    }

    private fun datasetPresentation(label: String): RemoteViews =
        RemoteViews(packageName, R.layout.autofill_dataset_item).apply {
            setTextViewText(R.id.autofill_dataset_label, label)
        }

    private fun appLabelFor(packageName: String): String = runCatching {
        packageManager.getApplicationLabel(
            packageManager.getApplicationInfo(packageName, 0)
        ).toString()
    }.getOrDefault(packageName.substringAfterLast('.').replaceFirstChar { it.uppercase() })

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

        var username: String? = null
        var usernameScore = -1
        var password: String? = null
        val targetPackage = structure.activityComponent?.packageName
            ?: applicationContext.packageName

        // Banking passwords must never be auto-saved silently.
        if (com.jombantu.app.accessibility.ElderAccessibilityService.isBankingPackage(targetPackage)) {
            callback.onSuccess()
            return
        }

        val appLabel = appLabelFor(targetPackage)
        // Mirror the fill-side keying so browser credentials are saved under
        // web:<domain> and later found by the same lookup key.
        val isBrowser = BROWSER_PACKAGE_MARKERS.any { targetPackage.contains(it, ignoreCase = true) }
        var webDomain: String? = null
        for (i in 0 until structure.windowNodeCount) {
            collectSavedValues(structure.getWindowNodeAt(i).rootViewNode) { node ->
                if (webDomain == null) {
                    node.webDomain?.takeIf { it.isNotBlank() }?.let { webDomain = it }
                }
            }
            if (webDomain != null) break
        }
        val resolvedDomain = webDomain
        // Banking passwords entered on a bank's website inside Chrome/Edge
        // must never be auto-saved, exactly like native banking apps.
        if (resolvedDomain != null && isBankingDomain(resolvedDomain)) {
            callback.onSuccess()
            return
        }
        val saveKey = if (isBrowser && resolvedDomain != null) {
            "web:${resolvedDomain.lowercase()}"
        } else {
            targetPackage
        }
        val saveLabel = if (isBrowser && resolvedDomain != null) resolvedDomain else appLabel

        for (i in 0 until structure.windowNodeCount) {
            collectSavedValues(structure.getWindowNodeAt(i).rootViewNode) { node ->
                // Only real TEXT fields can hold credentials — skipping other
                // types avoids reading toggles, sliders, dates, etc.
                if (node.autofillType != View.AUTOFILL_TYPE_TEXT) return@collectSavedValues
                val value = node.autofillValue?.textValue?.toString()
                if (!value.isNullOrBlank()) {
                    if (isPasswordNode(node)) password = value
                    else {
                        // Prefer nodes that actually look like the username
                        // (hint/id) so "Full Name" doesn't win over an email
                        // field; first-seen order breaks score ties.
                        val score = usernameLikelihood(node)
                        if (score > usernameScore) {
                            usernameScore = score
                            username = value
                        }
                    }
                }
            }
        }

        val finalPassword = password
        if (finalPassword.isNullOrBlank()) {
            callback.onSuccess()
            return
        }

        return try {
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
        visit: (AssistStructure.ViewNode) -> Unit
    ) {
        node ?: return
        visit(node)
        for (i in 0 until node.childCount) {
            collectSavedValues(node.getChildAt(i), visit)
        }
    }

    private fun isPasswordNode(node: AssistStructure.ViewNode): Boolean {
        val hints = node.autofillHints
        if (hints?.contains(View.AUTOFILL_HINT_PASSWORD) == true ||
            hints?.contains(HINT_NEW_PASSWORD) == true
        ) return true
        val isPasswordHtml = node.htmlInfo?.attributes?.any { pair ->
            pair.first.equals("type", ignoreCase = true) &&
                pair.second.equals("password", ignoreCase = true)
        } ?: false
        if (isPasswordHtml) return true
        val variation = node.inputType and InputType.TYPE_MASK_VARIATION
        val klass = node.inputType and InputType.TYPE_MASK_CLASS
        return (klass == InputType.TYPE_CLASS_TEXT && (
            variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            )) || looksLikePasswordById(node.idEntry)
    }

    /**
     * Heuristic username score: nodes whose autofill hints or id look like
     * username/email/phone rank higher than a generic text field such as a
     * "Full Name" input, so registration forms save the right username.
     */
    private fun usernameLikelihood(node: AssistStructure.ViewNode): Int {
        val hints = node.autofillHints
        if (hints != null) {
            if (hints.contains(View.AUTOFILL_HINT_USERNAME) || hints.contains(HINT_NEW_USERNAME)) return 3
            if (hints.contains(View.AUTOFILL_HINT_EMAIL_ADDRESS)) return 2
            if (hints.contains(View.AUTOFILL_HINT_PHONE)) return 2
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
