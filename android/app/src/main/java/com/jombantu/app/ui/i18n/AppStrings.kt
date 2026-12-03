package com.jombantu.app.ui.i18n

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class AppLanguage(val code: String, val displayName: String) {
    ZH("zh", "中文"),
    BM("ms", "BM"),
    EN("en", "EN");

    val ttsLocaleTag: String
        get() = when (this) {
            ZH -> "zh-CN"
            BM -> "ms-MY"
            EN -> "en-US"
        }

    val aiLanguageName: String
        get() = when (this) {
            ZH -> "Simplified Chinese (Mandarin)"
            BM -> "Bahasa Melayu (Malaysian)"
            EN -> "English"
        }

    companion object {
        fun fromCode(code: String): AppLanguage =
            entries.firstOrNull { it.code == code } ?: ZH
    }
}

object LanguageManager {
    private const val PREFS_NAME = "jombantu_prefs"
    private const val KEY_LANGUAGE = "app_language"

    private val _language = MutableStateFlow(AppLanguage.ZH)
    val language: StateFlow<AppLanguage> = _language

    private var prefs: SharedPreferences? = null

    fun init(context: Context) {
        prefs = context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val stored = prefs?.getString(KEY_LANGUAGE, null)
        _language.value = stored?.let { AppLanguage.fromCode(it) } ?: AppLanguage.ZH
    }

    fun setLanguage(language: AppLanguage) {
        _language.value = language
        prefs?.edit()?.putString(KEY_LANGUAGE, language.code)?.apply()
    }
}

data class AppStrings(
    val appTitle: String,
    val tabHome: String,
    val tabSandbox: String,
    val tabSetup: String,
    val tabVault: String,
    val tapToSpeak: String,
    val stopAndSend: String,
    val listening: String,
    val typeYourQuestion: String,
    val send: String,
    val listen: String,
    val assistantReady: String,
    val assistantListening: String,
    val assistantThinking: String,
    val quickTasksTitle: String,
    val quickTaskFacebook: String,
    val quickTaskTnbBill: String,
    val quickTaskScamCheck: String,
    val quickTaskWhatsapp: String,
    val sandboxTitle: String,
    val sandboxSubtitle: String,
    val scenarioFacebook: String,
    val scenarioNotice: String,
    val scenarioSignup: String,
    val translateScreen: String,
    val guideMe: String,
    val resetScenario: String,
    val guidanceDone: String,
    val scamWarningTitle: String,
    val setupTitle: String,
    val setupSubtitle: String,
    val stepMic: String,
    val stepMicDesc: String,
    val stepOverlay: String,
    val stepOverlayDesc: String,
    val stepRestricted: String,
    val stepRestrictedDesc: String,
    val stepAccessibility: String,
    val stepAccessibilityDesc: String,
    val granted: String,
    val notGranted: String,
    val openSettings: String,
    val grantPermission: String,
    val vaultTitle: String,
    val vaultSubtitle: String,
    val vaultComingSoon: String,
    val settings: String,
    val settingsApiUrl: String,
    val settingsApiKey: String,
    val settingsSave: String,
    val settingsCancel: String,
    val errorGeneric: String,
    val placeholderHint: String,
    val privacyPaused: String
)

fun stringsFor(language: AppLanguage): AppStrings = when (language) {
    AppLanguage.ZH -> AppStrings(
        appTitle = "贴心助手",
        tabHome = "主页",
        tabSandbox = "练习场",
        tabSetup = "设置",
        tabVault = "密码箱",
        tapToSpeak = "按住说话",
        stopAndSend = "停止并发送",
        listening = "正在聆听…",
        typeYourQuestion = "输入您想问的问题…",
        send = "发送",
        listen = "朗读",
        assistantReady = "语音助手已就绪",
        assistantListening = "正在聆听您说话…",
        assistantThinking = "正在思考…",
        quickTasksTitle = "常用任务",
        quickTaskFacebook = "教我发 Facebook",
        quickTaskTnbBill = "看懂马来文电费单",
        quickTaskScamCheck = "防诈骗检查",
        quickTaskWhatsapp = "怎么发 WhatsApp",
        sandboxTitle = "练习场",
        sandboxSubtitle = "在这里安全练习，不用怕点错",
        scenarioFacebook = "Facebook 发帖流程",
        scenarioNotice = "电费单与医院通知",
        scenarioSignup = "注册新账号",
        translateScreen = "一键翻译画面",
        guideMe = "语音手把手教我",
        resetScenario = "重新开始",
        guidanceDone = "完成啦！您学会了吗？",
        scamWarningTitle = "诈骗警告！",
        setupTitle = "设置权限",
        setupSubtitle = "按步骤开启，一步一步来",
        stepMic = "第 1 步：麦克风权限",
        stepMicDesc = "让助手听到您说话",
        stepOverlay = "第 2 步：悬浮窗权限",
        stepOverlayDesc = "在其他应用上显示红色引导框",
        stepRestricted = "第 3 步：解除受限设置",
        stepRestrictedDesc = "Android 13+ 安装的应用需要先允许受限设置",
        stepAccessibility = "第 4 步：无障碍服务",
        stepAccessibilityDesc = "让助手读懂屏幕内容",
        granted = "已开启",
        notGranted = "未开启",
        openSettings = "打开设置",
        grantPermission = "授权",
        vaultTitle = "密码保险箱",
        vaultSubtitle = "密码加密保存在手机里，绝不联网",
        vaultComingSoon = "密码助手即将上线，敬请期待",
        settings = "设置",
        settingsApiUrl = "API 地址",
        settingsApiKey = "API 密钥（可留空）",
        settingsSave = "保存",
        settingsCancel = "取消",
        errorGeneric = "出了点问题，请再试一次",
        placeholderHint = "正在准备中…",
        privacyPaused = "隐私保护已启动，屏幕阅读已暂停"
    )

    AppLanguage.BM -> AppStrings(
        appTitle = "JomBantu",
        tabHome = "Utama",
        tabSandbox = "Latihan",
        tabSetup = "Tetapan",
        tabVault = "Peti Kunci",
        tapToSpeak = "Tekan untuk Cakap",
        stopAndSend = "Berhenti & Hantar",
        listening = "Sedang mendengar…",
        typeYourQuestion = "Taip soalan anda…",
        send = "Hantar",
        listen = "Baca Kuat",
        assistantReady = "Pembantu suara sedia",
        assistantListening = "Sedang mendengar anda…",
        assistantThinking = "Sedang berfikir…",
        quickTasksTitle = "Tugas Biasa",
        quickTaskFacebook = "Ajar saya hantar Facebook",
        quickTaskTnbBill = "Faham bil elektrik BM",
        quickTaskScamCheck = "Semakan penipuan",
        quickTaskWhatsapp = "Cara hantar WhatsApp",
        sandboxTitle = "Tempat Latihan",
        sandboxSubtitle = "Berlatih di sini dengan selamat",
        scenarioFacebook = "Aliran Hantar Facebook",
        scenarioNotice = "Bill TNB & Notis Hospital",
        scenarioSignup = "Daftar Akaun Baharu",
        translateScreen = "Terjemah Skrin",
        guideMe = "Pandu Saya Satu demi Satu",
        resetScenario = "Mula Semula",
        guidanceDone = "Siap! Anda dah belajar!",
        scamWarningTitle = "Amaran Penipuan!",
        setupTitle = "Tetapan Kebenaran",
        setupSubtitle = "Ikut langkah satu demi satu",
        stepMic = "Langkah 1: Kebenaran Mikrofon",
        stepMicDesc = "Benarkan pembantu mendengar anda",
        stepOverlay = "Langkah 2: Kebenaran Tetingkap Terapung",
        stepOverlayDesc = "Paparkan kotak panduan merah atas aplikasi lain",
        stepRestricted = "Langkah 3: Benarkan Tetapan Terhad",
        stepRestrictedDesc = "Aplikasi dipasang di Android 13+ perlu benarkan tetapan terhad dahulu",
        stepAccessibility = "Langkah 4: Perkhidmatan Kebolehcapaian",
        stepAccessibilityDesc = "Benarkan pembantu membaca skrin",
        granted = "Dibuka",
        notGranted = "Belum dibuka",
        openSettings = "Buka Tetapan",
        grantPermission = "Benarkan",
        vaultTitle = "Peti Kunci Rahsia",
        vaultSubtitle = "Kata laluan disulit dalam telefon, tiada internet",
        vaultComingSoon = "Pembantu kata laluan akan datang tidak lama lagi",
        settings = "Tetapan",
        settingsApiUrl = "URL API",
        settingsApiKey = "Kunci API (boleh kosong)",
        settingsSave = "Simpan",
        settingsCancel = "Batal",
        errorGeneric = "Ada masalah, sila cuba lagi",
        placeholderHint = "Sedang menyediakan…",
        privacyPaused = "Perisai privasi aktif, pembacaan skrin dijeda"
    )

    AppLanguage.EN -> AppStrings(
        appTitle = "JomBantu",
        tabHome = "Home",
        tabSandbox = "Practice",
        tabSetup = "Setup",
        tabVault = "Vault",
        tapToSpeak = "Tap to Speak",
        stopAndSend = "Stop & Send",
        listening = "Listening…",
        typeYourQuestion = "Type your question…",
        send = "Send",
        listen = "Listen",
        assistantReady = "Voice assistant is ready",
        assistantListening = "Listening to you…",
        assistantThinking = "Thinking…",
        quickTasksTitle = "Quick Tasks",
        quickTaskFacebook = "Teach me to post on Facebook",
        quickTaskTnbBill = "Understand my TNB electricity bill",
        quickTaskScamCheck = "Scam check",
        quickTaskWhatsapp = "How to send WhatsApp",
        sandboxTitle = "Practice Sandbox",
        sandboxSubtitle = "Practice safely here, no fear of tapping wrong",
        scenarioFacebook = "Facebook Post Flow",
        scenarioNotice = "TNB Bill & Hospital Notice",
        scenarioSignup = "Sign Up for an Account",
        translateScreen = "Translate Screen",
        guideMe = "Guide Me Step by Step",
        resetScenario = "Start Over",
        guidanceDone = "Done! You did it!",
        scamWarningTitle = "Scam Warning!",
        setupTitle = "Permissions Setup",
        setupSubtitle = "Follow the steps one by one",
        stepMic = "Step 1: Microphone Permission",
        stepMicDesc = "Let the assistant hear you",
        stepOverlay = "Step 2: Overlay Permission",
        stepOverlayDesc = "Show the red guide box on top of other apps",
        stepRestricted = "Step 3: Allow Restricted Settings",
        stepRestrictedDesc = "Apps installed on Android 13+ must first allow restricted settings",
        stepAccessibility = "Step 4: Accessibility Service",
        stepAccessibilityDesc = "Let the assistant read the screen",
        granted = "Enabled",
        notGranted = "Not enabled",
        openSettings = "Open Settings",
        grantPermission = "Grant",
        vaultTitle = "Password Vault",
        vaultSubtitle = "Passwords encrypted on this phone, never online",
        vaultComingSoon = "Password assistant is coming soon",
        settings = "Settings",
        settingsApiUrl = "API URL",
        settingsApiKey = "API Key (optional)",
        settingsSave = "Save",
        settingsCancel = "Cancel",
        errorGeneric = "Something went wrong, please try again",
        placeholderHint = "Preparing…",
        privacyPaused = "Privacy Shield active, screen reading paused"
    )
}
