package com.jombantu.app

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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jombantu.app.api.IlmuApiClient
import com.jombantu.app.ui.i18n.AppLanguage
import com.jombantu.app.ui.i18n.LanguageManager
import com.jombantu.app.ui.i18n.stringsFor
import com.jombantu.app.ui.screens.HomeScreen
import com.jombantu.app.ui.screens.PermissionsScreen
import com.jombantu.app.ui.screens.SandboxScreen
import com.jombantu.app.ui.screens.VaultScreen
import com.jombantu.app.ui.theme.JomBantuTheme

/**
 * AppCompatActivity (a FragmentActivity) so Phase 3's BiometricPrompt works seamlessly
 * alongside the Compose UI.
 */
class MainActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        LanguageManager.init(this)
        setContent {
            JomBantuTheme {
                JomBantuApp(
                    initialVaultPackage = intent?.getStringExtra(EXTRA_VAULT_PACKAGE),
                    vaultQuickGenerate = intent?.getBooleanExtra(EXTRA_VAULT_QUICK_GENERATE, false) == true &&
                        intent?.action == ACTION_OPEN_VAULT
                )
            }
        }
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

    var currentTab by remember {
        mutableStateOf(if (initialVaultPackage != null || vaultQuickGenerate) AppTab.VAULT else AppTab.HOME)
    }
    var showSettingsDialog by remember { mutableStateOf(false) }

    // Deep-link state: foreground package + quick-generate flag from the bubble.
    var vaultPackageFilter by remember { mutableStateOf(initialVaultPackage) }
    var vaultQuickSignal by remember { mutableStateOf(if (vaultQuickGenerate) 1 else 0) }
    val deepLinkPackage = MainActivity.vaultDeepLinkPackage
    val deepLinkQuick = MainActivity.vaultDeepLinkQuickGenerate
    LaunchedEffect(deepLinkPackage, deepLinkQuick) {
        if (deepLinkPackage != null || deepLinkQuick) {
            vaultPackageFilter = deepLinkPackage
            if (deepLinkQuick) {
                vaultQuickSignal += 1
                currentTab = AppTab.VAULT
            }
            MainActivity.clearVaultDeepLink()
        }
    }

    Scaffold(
        topBar = {
            Surface(
                color = MaterialTheme.colorScheme.primary,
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
                            color = MaterialTheme.colorScheme.onPrimary,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = strings.appTitle,
                            color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.85f),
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
                    IconButton(onClick = { showSettingsDialog = true }) {
                        Icon(
                            Icons.Filled.Tune,
                            contentDescription = strings.settings,
                            tint = MaterialTheme.colorScheme.onPrimary
                        )
                    }
                }
            }
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = currentTab == AppTab.HOME,
                    onClick = { currentTab = AppTab.HOME },
                    icon = { Icon(Icons.Filled.Home, contentDescription = null) },
                    label = { Text(strings.tabHome, style = MaterialTheme.typography.labelMedium) }
                )
                NavigationBarItem(
                    selected = currentTab == AppTab.SANDBOX,
                    onClick = { currentTab = AppTab.SANDBOX },
                    icon = { Icon(Icons.Filled.School, contentDescription = null) },
                    label = { Text(strings.tabSandbox, style = MaterialTheme.typography.labelMedium) }
                )
                NavigationBarItem(
                    selected = currentTab == AppTab.SETUP,
                    onClick = { currentTab = AppTab.SETUP },
                    icon = { Icon(Icons.Filled.Settings, contentDescription = null) },
                    label = { Text(strings.tabSetup, style = MaterialTheme.typography.labelMedium) }
                )
                NavigationBarItem(
                    selected = AppTab.VAULT == currentTab,
                    onClick = { currentTab = AppTab.VAULT },
                    icon = { Icon(Icons.Filled.Lock, contentDescription = null) },
                    label = { Text(strings.tabVault, style = MaterialTheme.typography.labelMedium) }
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
                AppTab.HOME -> HomeScreen(strings)
                AppTab.SANDBOX -> SandboxScreen(strings)
                AppTab.SETUP -> PermissionsScreen(strings)
                AppTab.VAULT -> VaultScreen(
                    strings = strings,
                    initialPackageFilter = vaultPackageFilter,
                    quickGenerateSignal = vaultQuickSignal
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
                else MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.14f),
                border = if (selected) null
                else BorderStroke(1.dp, MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.4f))
            ) {
                Text(
                    text = lang.displayName,
                    color = if (selected) MaterialTheme.colorScheme.onSecondary
                    else MaterialTheme.colorScheme.onPrimary,
                    fontSize = 13.sp,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                )
            }
        }
    }
}

@Composable
private fun ApiSettingsDialog(
    strings: com.jombantu.app.ui.i18n.AppStrings,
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
