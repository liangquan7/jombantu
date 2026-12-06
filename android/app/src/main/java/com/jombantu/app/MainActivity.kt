package com.jombantu.app

import android.content.Context
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.School
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jombantu.app.api.IlmuApiClient
import com.jombantu.app.BuildConfig
import com.jombantu.app.ui.i18n.AppLanguage
import com.jombantu.app.ui.i18n.LanguageManager
import com.jombantu.app.ui.i18n.stringsFor
import com.jombantu.app.ui.screens.ChatMessage
import com.jombantu.app.ui.screens.HomeScreen
import com.jombantu.app.ui.screens.PermissionsScreen
import com.jombantu.app.ui.screens.SandboxScreen
import com.jombantu.app.ui.screens.VaultScreen
import com.jombantu.app.ui.theme.JomBantuTheme
import com.jombantu.app.vault.KeystoreVaultRepository

/**
 * AppCompatActivity (a FragmentActivity) so Phase 3's BiometricPrompt works seamlessly
 * alongside the Compose UI.
 */
class MainActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        LanguageManager.init(this)
        val initialPackage = intent?.getStringExtra(EXTRA_VAULT_PACKAGE)
        val initialQuickGenerate = intent?.getBooleanExtra(EXTRA_VAULT_QUICK_GENERATE, false) == true &&
            intent?.action == ACTION_OPEN_VAULT
        // Consume the deep-link extras now so a configuration change (rotation)
        // recreating the Activity does not re-open the Quick Generate card.
        intent?.removeExtra(EXTRA_VAULT_PACKAGE)
        intent?.removeExtra(EXTRA_VAULT_QUICK_GENERATE)
        setContent {
            JomBantuTheme {
                JomBantuApp(
                    initialVaultPackage = initialPackage,
                    vaultQuickGenerate = initialQuickGenerate
                )
                FirstLaunchPrivacyConsentDialog()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        KeystoreVaultRepository.get(applicationContext).setForegroundActive(true)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            // Android 10+ requires window focus before ClipboardManager.primaryClip
            // becomes readable; sweep any expired vault password once focused.
            com.jombantu.app.vault.ClipboardSafetyHelper.clearIfExpiredAndStillOurs(applicationContext)
        }
    }

    override fun onStop() {
        super.onStop()
        // Repository owns the 60s background auto-lock timer across both
        // MainActivity and AutofillAuthActivity unlock paths.
        KeystoreVaultRepository.get(applicationContext).setForegroundActive(false)
    }

    override fun onDestroy() {
        // Lock immediately on Back exit OR OS background Activity reclamation
        // (skipping only rotation/config changes), so a lingering overlay
        // process never leaves the vault unlocked indefinitely.
        if (!isChangingConfigurations) {
            KeystoreVaultRepository.get(applicationContext).lock()
        }
        super.onDestroy()
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        vaultDeepLinkPackage = intent.getStringExtra(EXTRA_VAULT_PACKAGE)
        vaultDeepLinkQuickGenerate =
            intent.action == ACTION_OPEN_VAULT &&
                intent.getBooleanExtra(EXTRA_VAULT_QUICK_GENERATE, false)
    }

    companion object {
        const val ACTION_OPEN_VAULT = "com.jombantu.app.action.OPEN_VAULT"
        const val EXTRA_VAULT_PACKAGE = "vault_package"
        const val EXTRA_VAULT_QUICK_GENERATE = "vault_quick_generate"

        /** Latest deep-link payload delivered via onNewIntent (snapshot state). */
        var vaultDeepLinkPackage by mutableStateOf<String?>(null)
            private set

        var vaultDeepLinkQuickGenerate by mutableStateOf(false)
            private set

        fun clearVaultDeepLink() {
            vaultDeepLinkPackage = null
            vaultDeepLinkQuickGenerate = false
        }
    }
}

private enum class AppTab(val labelKey: String) {
    HOME("home"),
    SANDBOX("sandbox"),
    SETUP("setup"),
    VAULT("vault")
}

@Composable
fun JomBantuApp(
    initialVaultPackage: String? = null,
    vaultQuickGenerate: Boolean = false
) {
    val context = LocalContext.current
    val language by LanguageManager.language.collectAsState()
    val strings = stringsFor(language)

    var currentTabName by rememberSaveable {
        mutableStateOf(
            (if (initialVaultPackage != null || vaultQuickGenerate) AppTab.VAULT else AppTab.HOME).name
        )
    }
    val currentTab = runCatching { AppTab.valueOf(currentTabName) }.getOrDefault(AppTab.HOME)
    var showSettingsDialog by remember { mutableStateOf(false) }

    // Hoisted so switching to Setup/Vault and back never wipes the conversation.
    val homeChatLog = remember { mutableStateListOf<ChatMessage>() }

    // Deep-link state: foreground package + quick-generate flag from the bubble.
    var vaultPackageFilter by remember { mutableStateOf(initialVaultPackage) }
    var vaultQuickSignal by remember { mutableStateOf(if (vaultQuickGenerate) 1 else 0) }
    fun selectTab(tab: AppTab) {
        if (currentTab == AppTab.VAULT && tab != AppTab.VAULT) {
            // Clear bubble deep-link filter when leaving Vault so future visits
            // always show the full password list instead of hiding entries.
            vaultPackageFilter = null
            vaultQuickSignal = 0
        }
        currentTabName = tab.name
    }
    val deepLinkPackage = MainActivity.vaultDeepLinkPackage
    val deepLinkQuick = MainActivity.vaultDeepLinkQuickGenerate
    LaunchedEffect(deepLinkPackage, deepLinkQuick) {
        if (deepLinkPackage != null || deepLinkQuick) {
            vaultPackageFilter = deepLinkPackage
            if (deepLinkQuick) {
                vaultQuickSignal += 1
            }
            // Any vault deep link (autofill unlock or quick generate) switches to Vault tab.
            selectTab(AppTab.VAULT)
            MainActivity.clearVaultDeepLink()
        }
    }

    Scaffold(
        topBar = {
            // Fixed deep emerald with white content in BOTH light and dark so
            // the white status bar icons always pop cleanly.
            Surface(
                color = Color(0xFF0D6E66),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .statusBarsPadding()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "JomBantu",
                            color = Color.White,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = strings.appTitle,
                            color = Color.White.copy(alpha = 0.85f),
                            fontSize = 13.sp,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(Modifier.width(6.dp))
                    LanguagePillSelector(
                        current = language,
                        onSelected = {
                            LanguageManager.setLanguage(it)
                        }
                    )
                    // Debug builds only: seniors on Release builds must not be
                    // tricked by scammers into repointing the API proxy URL.
                    if (BuildConfig.DEBUG) {
                        IconButton(onClick = { showSettingsDialog = true }) {
                            Icon(
                                Icons.Filled.Tune,
                                contentDescription = strings.settings,
                                tint = Color.White
                            )
                        }
                    }
                }
            }
        },
        bottomBar = {
            val navLabelStyle = MaterialTheme.typography.labelSmall.copy(
                fontSize = 12.sp,
                lineHeight = 14.sp
            )
            NavigationBar {
                NavigationBarItem(
                    selected = currentTab == AppTab.HOME,
                    onClick = { selectTab(AppTab.HOME) },
                    icon = { Icon(Icons.Filled.Home, contentDescription = strings.tabHome) },
                    label = {
                        Text(
                            strings.tabHome,
                            style = navLabelStyle,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                )
                NavigationBarItem(
                    selected = currentTab == AppTab.SANDBOX,
                    onClick = { selectTab(AppTab.SANDBOX) },
                    icon = { Icon(Icons.Filled.School, contentDescription = strings.tabSandbox) },
                    label = {
                        Text(
                            strings.tabSandbox,
                            style = navLabelStyle,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                )
                NavigationBarItem(
                    selected = currentTab == AppTab.SETUP,
                    onClick = { selectTab(AppTab.SETUP) },
                    icon = { Icon(Icons.Filled.Settings, contentDescription = strings.tabSetup) },
                    label = {
                        Text(
                            strings.tabSetup,
                            style = navLabelStyle,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                )
                NavigationBarItem(
                    selected = AppTab.VAULT == currentTab,
                    onClick = { selectTab(AppTab.VAULT) },
                    icon = { Icon(Icons.Filled.Lock, contentDescription = strings.tabVault) },
                    label = {
                        Text(
                            strings.tabVault,
                            style = navLabelStyle,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                )
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            when (currentTab) {
                AppTab.HOME -> HomeScreen(strings = strings, chatLog = homeChatLog)
                AppTab.SANDBOX -> SandboxScreen(strings)
                AppTab.SETUP -> PermissionsScreen(strings)
                AppTab.VAULT -> VaultScreen(
                    strings = strings,
                    initialPackageFilter = vaultPackageFilter,
                    quickGenerateSignal = vaultQuickSignal,
                    onClearDeepLink = {
                        vaultPackageFilter = null
                        vaultQuickSignal = 0
                    }
                )
            }
        }
    }

    if (showSettingsDialog) {
        ApiSettingsDialog(
            strings = strings,
            onDismiss = { showSettingsDialog = false }
        )
    }
}

@Composable
private fun LanguagePillSelector(
    current: AppLanguage,
    onSelected: (AppLanguage) -> Unit
) {
    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        AppLanguage.entries.forEach { lang ->
            val selected = lang == current
            Surface(
                onClick = { onSelected(lang) },
                shape = RoundedCornerShape(10.dp),
                color = if (selected) MaterialTheme.colorScheme.secondary
                else Color.White.copy(alpha = 0.14f),
                border = if (selected) null
                else BorderStroke(1.dp, Color.White.copy(alpha = 0.4f))
            ) {
                Text(
                    text = lang.displayName,
                    color = if (selected) MaterialTheme.colorScheme.onSecondary
                    else Color.White,
                    fontSize = 13.sp,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                )
            }
        }
    }
}

// ------------------------------------------------------------------
// First-launch privacy consent (persisted, one-time, trilingual)
// ------------------------------------------------------------------

private const val CONSENT_PREFS = "jombantu_prefs"
private const val KEY_PRIVACY_CONSENT = "privacy_consent_accepted"
private const val KEY_PRIVACY_DECIDED = "privacy_consent_decided"

private data class ConsentDialogCopy(
    val title: String,
    val body: String,
    val accept: String,
    val offlineOnly: String
)

@Composable
private fun FirstLaunchPrivacyConsentDialog() {
    val context = LocalContext.current
    val language by LanguageManager.language.collectAsState()
    var show by remember { mutableStateOf(!hasMadePrivacyDecision(context)) }

    if (!show) return

    val (title, body, accept, offlineOnly) = when (language) {
        AppLanguage.ZH -> ConsentDialogCopy(
            "隐私保护说明",
            "欢迎使用贴心助手 JomBantu！\n\n" +
                "1️⃣ 屏幕文字：当您主动点击「帮助 / 翻译 / 讲解」时，经过脱敏的屏幕文字才会发送到 YTL ILMU 云端进行 AI 分析。绝不包含密码、您正在输入的文字框，以及预设拦截的银行 / 电子钱包应用；非银行应用的聊天文字也只会在您主动点击时才发送。\n" +
                "2️⃣ 首页聊天：当您在首页聊天（打字或语音）时，聊天内容会发送到 YTL ILMU 云端进行 AI 回复。聊天文字同样会先脱敏（身份证号、TAC 验证码、电子邮件与账号数字会被遮盖），但请切勿在聊天中输入密码或 TAC 验证码！\n" +
                "3️⃣ 语音：当您点击语音按钮时，您的语音会暂时发送到 YTL ILMU 语音识别（ASR）进行转文字。\n" +
                "4️⃣ 截图备用：仅当屏幕文字树无法读取时才会使用截图；银行 / 电子钱包应用一律不截图，且状态栏区域会被遮盖。\n" +
                "5️⃣ 密码箱 100% 只保存在这台手机上，绝不上传任何服务器（朗读密码也仅用离线语音）。\n\n" +
                "您可以随时在「设置」页查看或撤回此同意。",
            "我明白了，开始使用",
            "暂不启用云端（仅用离线密码箱）"
        )
        AppLanguage.BM -> ConsentDialogCopy(
            "Penjelasan Privasi",
            "Selamat datang ke JomBantu!\n\n" +
                "1️⃣ Teks skrin: Hanya apabila anda sendiri menekan butang Bantu / Terjemah / Terangkan, teks skrin yang telah disunting akan dihantar ke awan YTL ILMU untuk analisis AI. Tidak sekali-kali termasuk kata laluan, medan yang anda taip, atau aplikasi perbankan / e-dompet yang disekat secara lalai; teks sembang aplikasi bukan perbankan juga hanya dihantar apabila anda menekan butang tersebut.\n" +
                "2️⃣ Sembang Utama: Apabila anda bersembang di halaman utama (menaip atau suara), mesej sembang dihantar ke awan YTL ILMU untuk balasan AI. Mesej juga disunting dahulu (nombor IC, kod TAC, e-mel dan nombor akaun disamarkan) — tetapi jangan sesekali taip kata laluan atau kod TAC dalam sembang!\n" +
                "3️⃣ Suara: Apabila anda menekan butang suara, audio suara anda dihantar sementara ke ASR YTL ILMU untuk ditukar kepada teks.\n" +
                "4️⃣ Tangkapan skrin (sandaran): Hanya digunakan jika pokok teks skrin tidak dapat dibaca; aplikasi perbankan / e-dompet tidak akan ditangkap, dan kawasan bar status akan disamarkan.\n" +
                "5️⃣ Peti Kunci kata laluan 100% disimpan dalam telefon ini sahaja dan tidak dihantar ke mana-mana pelayan (baca laluan juga melalui suara luar talian sahaja).\n\n" +
                "Anda boleh menyemak atau menarik balik persetujuan ini pada bila-bila masa di tab Tetapan.",
            "Saya faham, mula guna",
            "Mod Luar Talian Sahaja (Peti Kunci)"
        )
        AppLanguage.EN -> ConsentDialogCopy(
            "Privacy Notice",
            "Welcome to JomBantu!\n\n" +
                "1️⃣ Screen text: Only when you actively tap Help / Translate / Explain, redacted screen text is sent to YTL ILMU Cloud for AI analysis. It never includes passwords, fields you are typing into, or banking / e-wallet apps blocked by default; visible non-banking chat text is also only sent when you actively tap those buttons.\n" +
                "2️⃣ Home chat: When you chat on the Home screen (typing or voice), your chat messages are sent to YTL ILMU Cloud for AI replies. Chat text is likewise redacted first (IC numbers, TAC codes, emails and account numbers are masked) — but please never type passwords or TAC codes into chat!\n" +
                "3️⃣ Voice: When you tap the Voice button, your audio is temporarily sent to YTL ILMU ASR to be converted into text.\n" +
                "4️⃣ Fallback screenshots: Used only when the screen text tree is unavailable; banking / e-wallet apps are never captured, and the status bar band is masked out.\n" +
                "5️⃣ The Password Vault is 100% offline on this phone and never sent to any server (password read-aloud also uses offline voice only).\n\n" +
                "You can review or revoke this consent anytime in the Setup tab.",
            "I understand, let's start",
            "Offline Vault Only (Skip Cloud)"
        )
    }

    AlertDialog(
        onDismissRequest = { /* consent must be accepted once */ },
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(title, fontWeight = FontWeight.Bold)
                // Let seniors switch ZH / BM / EN right inside the consent dialog
                // even when the phone's OS language is set to English.
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    AppLanguage.entries.forEach { lang ->
                        val selected = lang == language
                        Surface(
                            onClick = { LanguageManager.setLanguage(lang) },
                            shape = RoundedCornerShape(10.dp),
                            color = if (selected) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.surfaceVariant,
                            border = if (selected) null
                            else BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                        ) {
                            Text(
                                text = lang.displayName,
                                color = if (selected) MaterialTheme.colorScheme.onPrimary
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 13.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                            )
                        }
                    }
                }
            }
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState())
            ) {
                Text(body, style = MaterialTheme.typography.bodyMedium)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                context.getSharedPreferences(CONSENT_PREFS, Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean(KEY_PRIVACY_CONSENT, true)
                    .putBoolean(KEY_PRIVACY_DECIDED, true)
                    .apply()
                show = false
            }) {
                Text(accept, style = MaterialTheme.typography.labelLarge)
            }
        },
        dismissButton = {
            // Persist the offline-only decision so rotation or relaunch does not
            // re-prompt, while keeping KEY_PRIVACY_CONSENT=false (cloud blocked).
            TextButton(onClick = {
                context.getSharedPreferences(CONSENT_PREFS, Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean(KEY_PRIVACY_CONSENT, false)
                    .putBoolean(KEY_PRIVACY_DECIDED, true)
                    .apply()
                show = false
            }) {
                Text(offlineOnly, style = MaterialTheme.typography.labelLarge)
            }
        }
    )
}

private fun hasMadePrivacyDecision(context: android.content.Context): Boolean {
    val prefs = context.getSharedPreferences(CONSENT_PREFS, Context.MODE_PRIVATE)
    return prefs.getBoolean(KEY_PRIVACY_DECIDED, false) ||
        prefs.getBoolean(KEY_PRIVACY_CONSENT, false)
}

@Composable
private fun ApiSettingsDialog(    strings: com.jombantu.app.ui.i18n.AppStrings,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val client = remember { IlmuApiClient.get(context) }

    var urlInput by remember { mutableStateOf(client.currentBaseUrl()) }
    var keyInput by remember { mutableStateOf(client.currentApiKey()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(strings.settings, style = MaterialTheme.typography.titleLarge) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = urlInput,
                    onValueChange = { urlInput = it },
                    label = { Text(strings.settingsApiUrl, style = MaterialTheme.typography.bodySmall) },
                    textStyle = MaterialTheme.typography.bodyMedium,
                    singleLine = true
                )
                OutlinedTextField(
                    value = keyInput,
                    onValueChange = { keyInput = it },
                    label = { Text(strings.settingsApiKey, style = MaterialTheme.typography.bodySmall) },
                    textStyle = MaterialTheme.typography.bodyMedium,
                    singleLine = true
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                client.overrideApiConfig(urlInput, keyInput)
                onDismiss()
            }) {
                Text(strings.settingsSave, style = MaterialTheme.typography.labelLarge)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(strings.settingsCancel, style = MaterialTheme.typography.labelLarge)
            }
        }
    )
}
