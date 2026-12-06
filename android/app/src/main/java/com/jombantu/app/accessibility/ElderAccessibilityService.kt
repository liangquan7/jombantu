package com.jombantu.app.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.hardware.HardwareBuffer
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.jombantu.app.model.UiNodeItem
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.coroutines.resume

/** Privacy Shield tri-state: ACTIVE (reading), PAUSED (banking/password detected). */
enum class PrivacyShieldState {
    ACTIVE,
    PAUSED
}

/** Exact reason the Privacy Shield paused reading, for accurate user messaging and logs. */
enum class PrivacyPauseReason {
    NONE,
    BANKING_DISABLED,
    PASSWORD_FIELD,
    SENSITIVE_PROMPT
}

data class ScreenSnapshot(
    val nodes: List<UiNodeItem>,
    val packageName: String,
    val screenSignature: String
)

/**
 * System-wide screen reader for guidance and translation.
 *
 * Anti-Self-Loop: windows from our own package (floating bubble etc.) and the
 * SystemUI status bar are strictly ignored, so the app never analyzes itself.
 *
 * Privacy Shield: all reading is refused while the foreground package belongs
 * to a Malaysian banking/e-wallet app or a password field is focused.
 */
class ElderAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: ElderAccessibilityService? = null
            private set

        private val _isConnected = MutableStateFlow(false)
        val isConnected: StateFlow<Boolean> = _isConnected

        private val _scrollEvents = MutableStateFlow(0L)
        /** Emits System.currentTimeMillis() on every TYPE_VIEW_SCROLLED. */
        val scrollEvents: StateFlow<Long> = _scrollEvents

        private val _interactionEvents = MutableStateFlow(0L)
        /** Emits System.currentTimeMillis() on TYPE_WINDOW_STATE_CHANGED / TYPE_VIEW_CLICKED. */
        val interactionEvents: StateFlow<Long> = _interactionEvents

        private const val MAX_NODES = 80
        private const val MIN_NODE_SIZE = 12

        /** Malaysian banking & e-wallet blocklist for the Privacy Shield. */
        private val BANKING_PACKAGES = setOf(
            "com.maybank2u.life",
            "my.com.tngdigital.ewallet",
            "com.TouchNGo.ewallet",
            "com.cimb.octo",
            "com.cimbclicks.my",
            "com.pbebank.pbeengage",
            "com.hongleongconnect.mobile",
            "com.rhbgroup.rhbmobilebanking",
            "com.ambank.ambankonline",
            "com.bankislam.bimbmobile",
            "my.com.myboost",
            "com.duitnow"
        )

        /** Lowercase substrings catching banking apps not in the exact blocklist. */
        private val BANKING_KEYWORDS = listOf(
            "bank", "ewallet", "maybank", "cimb", "pbebank",
            "rhbgroup", "rhbmobile", "ambank", "hongleong", "hlbconnect",
            "bankislam", "tngdigital", "duitnow", "myboost",
            "uobmighty", "uobtmrw", ".uob.", "ocbc", "mybsn",
            "alliancebank", "bigpay", "grabpay", "affin", "publicbank",
            "gxbank", "aeonbank"
        )

        /** Banking domains spotted in visible text (browser banking pages). */
        private val BANKING_DOMAINS = listOf(
            "maybank2u", "cimbclicks", "pbebank", "hlb.com.my", "hongleongconnect",
            "rhbgroup", "ambank", "bankislam", "affinonline", "allianceonline",
            "uob.com.my", "ocbc.com.my", "mybsn", "touchngo", "tngdigital", "gxbank"
        )

        /** Screens belonging to these are pure noise for reading purposes. */
        private val NOISE_PACKAGES = setOf("com.android.systemui")

        /**
         * Transient OS capture/recording overlays (OnePlus/OPPO com.oplus.screenshot,
         * Samsung smartcapture, Xiaomi miui.screenshot, built-in screen recorders)
         * that briefly steal focus while taking a screenshot or recording a demo
         * without actually leaving the foreground app.
         */
        private val TRANSIENT_SYSTEM_KEYWORDS = listOf(
            "screenshot",
            "screenrecorder",
            "smartcapture",
            "smartshot",
            "longshot"
        )

        /** Common IME/keyboard package markers — never the real foreground app. */
        private val IME_KEYWORDS = listOf(
            "inputmethod", "gboard", "swiftkey", "sogou",
            "baidu.input", "latinime", "keyboard"
        )

        /**
         * Explicit active PIN / password / Secure2u entry or approval prompts.
         * Deliberately avoids bare navigation/menu labels like "Secure2u" (a
         * home tile on Maybank MAE), "6-digit", "Kata Laluan", or "支付密码"
         * (settings items) so opted-in financial-assist navigation never false-
         * pauses on normal e-wallet dashboards.
         */
        private val SENSITIVE_PROMPT_MARKERS = listOf(
            "enter 6-digit pin",
            "enter your 6-digit pin",
            "key in 6-digit pin",
            "key in your 6-digit pin",
            "enter your pin",
            "enter pin",
            "enter payment pin",
            "key in your pin",
            "verify your pin",
            "verify with pin",
            "masukkan pin 6",
            "masukkan 6-digit pin",
            "masukkan pin anda",
            "masukkan nombor pin",
            "masukkan pin bayaran",
            "enter password",
            "enter your password",
            "key in password",
            "masukkan kata laluan",
            "approve secure2u",
            "authorise secure2u",
            "authorize secure2u",
            "secure2u approval",
            "secure2u request",
            "approve via secure2u",
            "sahkan secure2u",
            "luluskan secure2u",
            "输入密码",
            "请输入密码",
            "输入支付密码",
            "请输入支付密码",
            "输入交易密码",
            "请输入交易密码",
            "输入6位",
            "请输入6位",
            "输入pin",
            "请输入pin"
        )

        /**
         * Short PIN/password labels that pause ONLY when accompanied by an
         * active on-screen numeric PIN keypad (digits 0..9).
         */
        private val KEYPAD_PIN_CONTEXT_MARKERS = listOf(
            "6-digit",
            "pin",
            "passcode",
            "password",
            "kata laluan",
            "secure2u",
            "密码"
        )

        private val SINGLE_DIGIT_REGEX = Regex("^[0-9]$")

        private const val SHIELD_TAG = "JomBantuShield"

        private const val PREFS_NAME = "jombantu_prefs"
        private const val KEY_ALLOW_BANKING_ASSIST = "allow_banking_redacted_assist"

        /**
         * User consent flag for the redacted financial-assist mode. Strictly
         * default OFF: banking apps stay fully blocked until explicitly opted in.
         */
        fun isBankingAssistAllowed(context: Context): Boolean =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_ALLOW_BANKING_ASSIST, false)

        fun setBankingAssistAllowed(context: Context, allowed: Boolean) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_ALLOW_BANKING_ASSIST, allowed)
                .apply()
            instance?.refreshShieldStateIfNeeded()
        }

        fun isBankingPackage(packageName: String): Boolean {
            if (packageName in BANKING_PACKAGES) return true
            val lower = packageName.lowercase()
            return BANKING_KEYWORDS.any { lower.contains(it) }
        }

        /** True when the given (browser URL or text) domain is a banking domain. */
        fun isBankingDomain(domain: String?): Boolean =
            !domain.isNullOrBlank() && BANKING_DOMAINS.any { domain.lowercase().contains(it) }

        /** True for SystemUI and transient screenshot/screen-recorder overlays. */
        fun isTransientSystemOverlayPackage(packageName: String): Boolean {
            if (packageName.isBlank()) return false
            if (packageName in NOISE_PACKAGES) return true
            val lower = packageName.lowercase()
            return TRANSIENT_SYSTEM_KEYWORDS.any { lower.contains(it) }
        }

        /** True for IME/keyboard packages — never the real foreground app. */
        fun isImePackage(packageName: String): Boolean {
            if (packageName.isBlank()) return false
            val lower = packageName.lowercase()
            return IME_KEYWORDS.any { lower.contains(it) }
        }

        fun isSensitiveScreenText(text: String): Boolean {
            if (text.isBlank()) return false
            val lower = text.lowercase()
            return SENSITIVE_PROMPT_MARKERS.any { lower.contains(it) }
        }

        /**
         * Evaluates visible node texts per-node (never across concatenated
         * boundaries) and optionally pairs short PIN labels with an active
         * on-screen 0..9 numeric PIN keypad.
         */
        fun isSensitiveScreenNodes(texts: List<String>, hasPinKeypad: Boolean = false): Boolean {
            if (texts.isEmpty()) return false
            for (raw in texts) {
                if (isSensitiveScreenText(raw)) return true
            }
            if (hasPinKeypad) {
                for (raw in texts) {
                    val lower = raw.lowercase()
                    if (KEYPAD_PIN_CONTEXT_MARKERS.any { marker ->
                            if (marker == "pin") Regex("\\bpin\\b").containsMatchIn(lower)
                            else lower.contains(marker)
                        }
                    ) {
                        return true
                    }
                }
            }
            return false
        }

        /** True when clickable visible nodes contain at least 9 distinct digits (0..9). */
        fun hasNumericPinKeypad(nodes: List<UiNodeItem>): Boolean {
            val digits = mutableSetOf<String>()
            for (node in nodes) {
                if (!node.clickable) continue
                val label = node.visibleText.trim()
                if (SINGLE_DIGIT_REGEX.matches(label)) {
                    digits.add(label)
                    if (digits.size >= 9) return true
                }
            }
            return false
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val callbackExecutor: Executor = Executor { runnable -> mainHandler.post(runnable) }

    /** Timestamp of the latest consumable window event (debounce input). */
    @Volatile
    var lastWindowEventAt: Long = 0L
        private set

    @Volatile
    var lastEventPackageName: String? = null
        private set

    /**
     * Timestamp of the last REAL user interaction (window switch, click, or
     * scroll). Noisy TYPE_WINDOW_CONTENT_CHANGED events from animations and
     * video playback never update this, so guidance can distinguish genuine
     * interaction from background churn.
     */
    @Volatile
    var lastInteractionEventAt: Long = 0L
        private set

    /**
     * Timestamp of the last REAL navigation event: a window switch
     * (TYPE_WINDOW_STATE_CHANGED) or a user tap (TYPE_VIEW_CLICKED) ONLY.
     * Never updated by TYPE_WINDOW_CONTENT_CHANGED or TYPE_VIEW_SCROLLED, so
     * auto-scrolling ad carousels, clocks and animations never fire it.
     */
    @Volatile
    var lastNavigationEventAt: Long = 0L
        private set

    /** Screen bounds of the most recently clicked node, if known. */
    @Volatile
    var lastClickedBounds: Rect? = null
        private set

    @Volatile
    var currentShieldState: PrivacyShieldState = PrivacyShieldState.ACTIVE
        private set

    @Volatile
    var lastPauseReason: PrivacyPauseReason = PrivacyPauseReason.NONE
        private set

    private fun pauseShield(reason: PrivacyPauseReason, pkg: String?, detail: String) {
        val changed = currentShieldState != PrivacyShieldState.PAUSED || lastPauseReason != reason
        currentShieldState = PrivacyShieldState.PAUSED
        lastPauseReason = reason
        if (changed) {
            android.util.Log.i(SHIELD_TAG, "PAUSED reason=$reason pkg=${pkg.orEmpty()} detail=$detail")
        }
    }

    private fun activateShield() {
        currentShieldState = PrivacyShieldState.ACTIVE
        lastPauseReason = PrivacyPauseReason.NONE
    }

    /**
     * True for real editable password/PIN input controls — excludes read-only
     * masked balance TextViews (e.g. "RM ••••••" using PasswordTransformationMethod)
     * so focusing a hidden wallet balance never falsely pauses guidance.
     */
    private fun isEditablePasswordField(node: AccessibilityNodeInfo?): Boolean {
        if (node == null || !node.isPassword) return false
        if (node.isEditable) return true
        val cls = node.className?.toString().orEmpty()
        return cls.contains("EditText", ignoreCase = true)
    }

    /**
     * Monotonic generation counter bumped on every REAL window/screen change
     * (window switch, user tap, non-carousel user scroll). Async callers
     * (guidance, translation) capture it before a network call and compare
     * afterwards so results from a STALE screen are never rendered or spoken.
     */
    val windowGeneration = java.util.concurrent.atomic.AtomicLong(0L)

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        _isConnected.value = true

        serviceInfo = serviceInfo?.apply {
            flags = flags or
                AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS or
                AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        }
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        _isConnected.value = false
        super.onDestroy()
    }

    override fun onInterrupt() {
        // No spoken feedback is emitted by this service itself; VoiceHelper handles TTS.
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val event = event ?: return
        val pkg = event.packageName?.toString() ?: return

        // Anti-Self-Loop: never react to our own overlay windows or transient
        // system UI / screenshot / screen-recorder overlays.
        if (pkg == packageName) return
        if (isTransientSystemOverlayPackage(pkg)) return

        lastWindowEventAt = System.currentTimeMillis()
        lastEventPackageName = pkg

        val eventType = event.eventType
        when (eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            AccessibilityEvent.TYPE_VIEW_CLICKED,
            AccessibilityEvent.TYPE_VIEW_SELECTED -> {
                lastInteractionEventAt = System.currentTimeMillis()
                lastNavigationEventAt = lastInteractionEventAt
                windowGeneration.incrementAndGet()
            }
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
                val isPaneChange = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    val ct = event.contentChangeTypes
                    (ct and AccessibilityEvent.CONTENT_CHANGE_TYPE_PANE_APPEARED) != 0 ||
                        (ct and AccessibilityEvent.CONTENT_CHANGE_TYPE_PANE_DISAPPEARED) != 0 ||
                        (ct and AccessibilityEvent.CONTENT_CHANGE_TYPE_PANE_TITLE) != 0
                } else {
                    false
                }
                if (isPaneChange) {
                    lastInteractionEventAt = System.currentTimeMillis()
                    lastNavigationEventAt = lastInteractionEventAt
                    windowGeneration.incrementAndGet()
                }
            }
            AccessibilityEvent.TYPE_VIEW_SCROLLED -> {
                // Horizontal auto-scrolling ad carousels (Touch 'n Go / Shopee /
                // Facebook banner rotators) are background churn, not user
                // interaction: they must never count as interaction, emit
                // scroll events, or disturb guidance.
                if (!isAutoCarouselScroll(event)) {
                    lastInteractionEventAt = System.currentTimeMillis()
                    windowGeneration.incrementAndGet()
                }
            }
            else -> { /* other passive events stay non-interactions */ }
        }
        if (eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            eventType == AccessibilityEvent.TYPE_VIEW_CLICKED ||
            eventType == AccessibilityEvent.TYPE_VIEW_SELECTED
        ) {
            _interactionEvents.value = System.currentTimeMillis()
        }
        if (eventType == AccessibilityEvent.TYPE_VIEW_CLICKED) {
            lastClickedBounds = event.source?.let { node ->
                Rect().also { node.getBoundsInScreen(it) }
            }
        }
        if (eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED && !isAutoCarouselScroll(event)) {
            _scrollEvents.value = System.currentTimeMillis()
        }
        if (eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            refreshShieldState(pkg)
        } else if (eventType == AccessibilityEvent.TYPE_VIEW_FOCUSED) {
            // Fast path: banking packages (when not opted in) and editable
            // password-field focus are checked before any tree walk so a
            // focused PIN/password input pauses reading instantly.
            if (isBankingPackage(pkg) && !isBankingAssistAllowed(this)) {
                pauseShield(PrivacyPauseReason.BANKING_DISABLED, pkg, "focus_banking_pkg")
            } else if (isEditablePasswordField(event.source) || findFocusedPasswordNode() != null) {
                pauseShield(PrivacyPauseReason.PASSWORD_FIELD, pkg, "focus_password_edit")
            } else {
                refreshShieldState(pkg)
            }
        }
    }

    /**
     * True for horizontal auto-scrolling carousel events: ViewPager /
     * HorizontalScrollView class names, or (API 28+) a scroll with a
     * horizontal delta but zero vertical delta — the signature of a
     * banner-ad rotator rather than a user list scroll.
     */
    private fun isAutoCarouselScroll(event: AccessibilityEvent): Boolean {
        val className = event.className?.toString().orEmpty()
        if (className.contains("ViewPager") || className.contains("HorizontalScrollView")) {
            return true
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            if (event.scrollDeltaY == 0 && event.scrollDeltaX != 0) return true
        }
        return false
    }

    /**
     * Resolves the active target app window root: prefers [rootInActiveWindow]
     * when it belongs to a real external app, and falls back to the topmost
     * visible TYPE_APPLICATION window in [windows] when focus transiently sits
     * on our own overlay, SystemUI, or a soft keyboard (IME).
     */
    private fun activeAppRootNode(): AccessibilityNodeInfo? {
        val activeRoot = rootInActiveWindow
        val activePkg = activeRoot?.packageName?.toString().orEmpty()
        if (activeRoot != null &&
            activePkg.isNotBlank() &&
            activePkg != packageName &&
            !isTransientSystemOverlayPackage(activePkg) &&
            !isImePackage(activePkg)
        ) {
            return activeRoot
        }
        val appWindows = runCatching { windows.orEmpty() }.getOrDefault(emptyList())
            .filter { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION }
            .sortedByDescending { it.layer }
        for (window in appWindows) {
            val winRoot = window.root ?: continue
            val winPkg = winRoot.packageName?.toString().orEmpty()
            if (winPkg.isBlank() || winPkg == packageName || isTransientSystemOverlayPackage(winPkg)) continue
            if (isImePackage(winPkg)) continue
            val bounds = Rect().also { window.getBoundsInScreen(it) }
            if (!bounds.isEmpty) return winRoot
        }
        return null
    }

    /**
     * True when a transient OS capture/recording overlay (e.g. ColorOS
     * com.oplus.screenshot/LongshotCapture) currently holds active window focus.
     * Automatic background guidance checks stay silent while it is up so taking
     * a screenshot never triggers a bogus "cannot read screen" message.
     */
    fun isTransientOverlayInFront(): Boolean {
        val activePkg = rootInActiveWindow?.packageName?.toString().orEmpty()
        return activePkg.isNotBlank() && isTransientSystemOverlayPackage(activePkg)
    }

    /**
     * Best-effort foreground app package for overlay actions (e.g., the vault
     * quick-save tile). Prefers the live active application window; falls back
     * to the last event package. Our own package, system noise, and IME
     * keyboards are filtered out so a keyboard never gets saved as "the app".
     */
    fun currentForegroundPackage(): String? {
        val pkg = activeAppRootNode()?.packageName?.toString()
            ?: lastEventPackageName
            ?: return null
        if (pkg.isBlank() || pkg == packageName || isTransientSystemOverlayPackage(pkg)) return null
        if (isImePackage(pkg)) return null
        return pkg
    }

    /**
     * Evaluates the Privacy Shield against the active window: banking package,
     * browser banking page, or focused editable password field pauses reading.
     */
    private fun refreshShieldState(pkg: String, resolvedRoot: AccessibilityNodeInfo? = null) {
        val root = resolvedRoot ?: activeAppRootNode() ?: rootInActiveWindow
        val bankingBlocked = isBankingWindow(root, pkg) && !isBankingAssistAllowed(this)
        val passwordFocused = findFocusedPasswordNode(root) != null
        when {
            bankingBlocked -> pauseShield(PrivacyPauseReason.BANKING_DISABLED, pkg, "refresh_banking")
            passwordFocused -> pauseShield(PrivacyPauseReason.PASSWORD_FIELD, pkg, "refresh_password_focus")
            else -> activateShield()
        }
    }

    /**
     * Unified banking-window detection covering BOTH native banking apps
     * (package blocklist) and browser banking pages (banking domains inside
     * verified browser packages ONLY — so a phishing WhatsApp/SMS mentioning
     * "maybank2u" or "touchngo" is never misclassified as a banking window and
     * still reaches Scam Guard!).
     */
    private fun isBankingWindow(root: AccessibilityNodeInfo?, rootPkg: String): Boolean {
        if (isBankingPackage(rootPkg)) return true
        val isBrowser = com.jombantu.app.vault.ElderAutofillService.isVerifiedBrowser(rootPkg)
        if (isBrowser && root != null && containsBankingDomain(root)) return true
        return false
    }

    /** Shallow visible-node scan for banking-domain strings in the tree. */
    private fun containsBankingDomain(root: AccessibilityNodeInfo): Boolean {
        var scanned = 0
        var matched = false
        walkNodeTree(root) { node ->
            if (scanned >= MAX_NODES || matched) return@walkNodeTree false
            if (!node.isVisibleToUser) return@walkNodeTree true
            scanned++
            val text = node.text?.toString().orEmpty()
            val desc = node.contentDescription?.toString().orEmpty()
            val lower = (text + desc).lowercase()
            if (lower.isNotBlank() && isBankingDomain(lower)) {
                matched = true
                return@walkNodeTree false
            }
            true
        }
        return matched
    }

    private fun findFocusedPasswordNode(targetRoot: AccessibilityNodeInfo? = null): AccessibilityNodeInfo? {
        val root = targetRoot ?: activeAppRootNode() ?: rootInActiveWindow ?: return null
        var found: AccessibilityNodeInfo? = null
        walkNodeTree(root) { node ->
            if (!node.isVisibleToUser) return@walkNodeTree true
            if (found == null && node.isVisibleToUser && node.isFocused && isEditablePasswordField(node)) {
                found = node
            }
            found == null
        }
        return found
    }

    /**
     * Live shield re-evaluation for callers holding a possibly stale PAUSED
     * state (e.g., the user dismissed an in-Activity password dialog without
     * a fresh TYPE_WINDOW_STATE_CHANGED event).
     */
    fun refreshShieldStateLive() {
        refreshShieldStateIfNeeded()
    }

    /**
     * Extracts the visible UI tree of the active window as numbered [UiNodeItem]s
     * (ids 1..N, capped at [MAX_NODES]). Clickable parent bounds are inherited by
     * non-clickable text children sitting inside clickable containers — essential
     * on Compose/Facebook screens where the TextView itself is not clickable.
     *
     * Returns null when the Privacy Shield is active or no window is readable.
     */
    fun captureScreenSnapshot(): ScreenSnapshot? {
        refreshShieldStateIfNeeded()
        if (currentShieldState == PrivacyShieldState.PAUSED) return null

        val root = activeAppRootNode() ?: return null
        val rootPkg = root.packageName?.toString() ?: return null

        // Anti-Self-Loop: never extract our own windows. Soft keyboards (IME)
        // and transient screenshot/system overlays are never the target screen.
        if (rootPkg == packageName || isTransientSystemOverlayPackage(rootPkg)) return null
        if (isImePackage(rootPkg)) return null

        // Banking windows — native apps AND browser banking pages (Chrome
        // showing maybank2u.com etc.) — are fully blocked unless the user
        // explicitly opted in to the redacted financial-assist mode (still
        // never screenshotted).
        val isBanking = isBankingWindow(root, rootPkg)
        if (isBanking && !isBankingAssistAllowed(this)) {
            pauseShield(PrivacyPauseReason.BANKING_DISABLED, rootPkg, "snapshot_banking")
            return null
        }

        val scrubText: (String) -> String = if (isBanking) Redactor::scrubFinancial else Redactor::scrub

        val screenBounds = screenBounds()
        val collected = mutableListOf<UiNodeItem>()
        var nextId = 1
        var passwordFocused = false

        walkNodeTree(root) { node ->
            if (nextId > MAX_NODES) return@walkNodeTree false

            // Invisible nodes never reach the model.
            if (!node.isVisibleToUser) return@walkNodeTree true

            if (node.isPassword) {
                if (node.isFocused && isEditablePasswordField(node)) passwordFocused = true
                // Never extract text from password/masked fields, even unfocused or read-only ones.
                return@walkNodeTree true
            }

            val rawText = node.text?.toString().orEmpty()
            val hintText = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                node.hintText?.toString().orEmpty()
            } else ""

            if (node.isEditable) {
                // Typed user input NEVER leaves the device: only whether the
                // field is filled, so guidance can still say "type here".
                val safeText = ""
                val safeDesc = scrubText(node.contentDescription?.toString().orEmpty())
                val safeHint = scrubText(hintText)
                val label = safeText.ifBlank { safeDesc }.ifBlank { safeHint }
                if (label.isBlank() && !node.isClickable) {
                    return@walkNodeTree true
                }
                val bounds = Rect().also { node.getBoundsInScreen(it) }
                if (bounds.width() <= MIN_NODE_SIZE || bounds.height() <= MIN_NODE_SIZE) {
                    return@walkNodeTree true
                }
                if (!Rect.intersects(bounds, screenBounds)) return@walkNodeTree true
                collected.add(
                    UiNodeItem(
                        id = nextId,
                        text = safeText,
                        contentDesc = safeDesc.ifBlank { safeHint },
                        bounds = bounds,
                        clickable = node.isClickable,
                        editable = true,
                        isPassword = false,
                        packageName = rootPkg,
                        filled = rawText.isNotBlank()
                    )
                )
                nextId++
                return@walkNodeTree nextId <= MAX_NODES
            }

            val text = scrubText(rawText)
            val desc = scrubText(node.contentDescription?.toString().orEmpty())
            val safeHint = scrubText(hintText)

            val label = text.ifBlank { desc }.ifBlank { safeHint }
            if (label.isBlank() && !node.isClickable) {
                return@walkNodeTree true
            }

            val bounds = Rect().also { node.getBoundsInScreen(it) }
            if (bounds.width() <= MIN_NODE_SIZE || bounds.height() <= MIN_NODE_SIZE) {
                return@walkNodeTree true
            }
            if (!Rect.intersects(bounds, screenBounds)) return@walkNodeTree true

            // Inherit clickability + bounds from the nearest clickable ancestor so
            // taps land on the real touch target (Compose/Facebook containers).
            var effectiveClickable = node.isClickable
            var effectiveBounds = bounds
            if (!effectiveClickable && label.isNotBlank()) {
                var parent = node.parent
                var hops = 0
                while (parent != null && hops < 4) {
                    if (parent.isClickable) {
                        val pb = Rect().also { parent.getBoundsInScreen(it) }
                        if (pb.width() > MIN_NODE_SIZE && pb.height() > MIN_NODE_SIZE &&
                            Rect.intersects(pb, bounds)
                        ) {
                            effectiveClickable = true
                            effectiveBounds = pb
                        }
                        break
                    }
                    parent = parent.parent
                    hops++
                }
            }

            collected.add(
                UiNodeItem(
                    id = nextId,
                    text = text,
                    // Hint-only nodes (blank text AND desc) keep the hint as
                    // their label so they never become blank entries.
                    contentDesc = if (text.isBlank() && desc.isBlank() && safeHint.isNotBlank()) safeHint else desc,
                    bounds = effectiveBounds,
                    clickable = effectiveClickable,
                    editable = node.isEditable,
                    isPassword = node.isPassword,
                    packageName = rootPkg
                )
            )
            nextId++
            nextId <= MAX_NODES
        }

        if (passwordFocused) {
            pauseShield(PrivacyPauseReason.PASSWORD_FIELD, rootPkg, "snapshot_password_focus")
            return null
        }

        val visibleTexts = collected.map { it.visibleText }.filter { it.isNotBlank() }
        val hasPinKeypad = hasNumericPinKeypad(collected)
        // Active PIN/password/Secure2u prompts pause the shield — EXCEPT on
        // non-banking messaging/SMS screens (no PIN keypad, no focused password
        // input) where an incoming phishing text already matches local scam
        // patterns, so Scam Guard can immediately show the offline red alert
        // without uploading anything to the cloud.
        if (isSensitiveScreenNodes(visibleTexts, hasPinKeypad = hasPinKeypad)) {
            val isNonBankingScamMessage = !isBanking && !hasPinKeypad &&
                com.jombantu.app.api.IlmuApiClient.detectLocalScamPatterns(visibleTexts) != null
            if (!isNonBankingScamMessage) {
                pauseShield(
                    PrivacyPauseReason.SENSITIVE_PROMPT,
                    rootPkg,
                    if (hasPinKeypad) "snapshot_pin_keypad" else "snapshot_sensitive_prompt"
                )
                return null
            }
        }
        // Bounds-aware signature: quantized bounds (÷16px) + clickable flag per
        // node, so layout changes, keyboard popups, or scrolls that keep the
        // same text still invalidate stale cached red-box coordinates.
        val signature = buildString {
            append(rootPkg).append('|')
            collected.forEach { node ->
                append(node.visibleText)
                    .append('@')
                    .append(node.bounds.left / 16).append(',')
                    .append(node.bounds.top / 16).append(',')
                    .append(node.bounds.right / 16).append(',')
                    .append(node.bounds.bottom / 16)
                    .append(if (node.clickable) 'c' else '-')
                    .append('|')
            }
        }.hashCode().toString()
        return ScreenSnapshot(
            nodes = collected,
            packageName = rootPkg,
            screenSignature = signature
        )
    }

    private fun refreshShieldStateIfNeeded() {
        // Always prefer the LIVE active app window (falling back across
        // interactive windows when focus transiently sits on our own overlay or
        // SystemUI) so a stale PAUSED state never sticks after unlocking a PIN.
        val root = activeAppRootNode()
        val pkg = root?.packageName?.toString() ?: lastEventPackageName
        if (pkg != null && pkg != packageName && !isTransientSystemOverlayPackage(pkg) && !isImePackage(pkg)) {
            refreshShieldState(pkg, root)
        }
    }

    /**
     * Strict live-window safety gate for screenshots: false when the live
     * root is missing/unknown, belongs to us, is pure noise, is a banking
     * window (native app OR browser banking page), or has a focused password
     * field. ALL visible interactive windows are inspected (split-screen /
     * picture-in-picture) so a banking window ANYWHERE on screen blocks the
     * capture. Also pauses the shield when sensitive content is detected so
     * all reading stops immediately.
     */
    private fun isCurrentWindowSafeToCapture(): Boolean {
        val root = rootInActiveWindow ?: return false
        val rootPkg = root.packageName?.toString()
        if (rootPkg.isNullOrBlank()) return false
        if (rootPkg == packageName || rootPkg in NOISE_PACKAGES) return false

        // HARD GUARDRAIL: screenshots are NEVER allowed on banking/e-wallet
        // windows, even when the user opted into redacted assist. When opted
        // in, return false cleanly so the Vision fallback is skipped without
        // falsely pausing the (redacted) UI-tree guidance.
        if (isBankingWindow(root, rootPkg)) {
            if (!isBankingAssistAllowed(this)) {
                pauseShield(PrivacyPauseReason.BANKING_DISABLED, rootPkg, "screenshot_banking")
            }
            return false
        }
        if (findFocusedPasswordNode(root) != null) {
            pauseShield(PrivacyPauseReason.PASSWORD_FIELD, rootPkg, "screenshot_password_focus")
            return false
        }
        // Browser banking pages: Chrome/Samsung Internet/Edge show a bank
        // website inside a non-banking package, with no focused password field.
        // A quick shallow scan of visible text/content descriptions for
        // sensitive screen text (Secure2u, PIN prompts) blocks the screenshot —
        // a bank site open in a browser is NEVER captured.
        if (containsSensitiveScreenText(root)) {
            pauseShield(PrivacyPauseReason.SENSITIVE_PROMPT, rootPkg, "screenshot_sensitive_prompt")
            return false
        }

        // Multi-window hardening (split screen, freeform, PiP): if ANY visible
        // application window is a banking window or has a focused password
        // node, the screenshot would leak it — block the capture.
        val windows = windows
        if (windows != null && windows.isNotEmpty()) {
            for (window in windows) {
                val winRoot = window.root ?: continue
                val winPkg = winRoot.packageName?.toString().orEmpty()
                if (winPkg.isBlank() || winPkg == packageName || winPkg in NOISE_PACKAGES) continue
                val winBounds = Rect().also { window.getBoundsInScreen(it) }
                if (!winBounds.isEmpty) {
                    if (isBankingWindow(winRoot, winPkg)) {
                        if (!isBankingAssistAllowed(this)) {
                            pauseShield(PrivacyPauseReason.BANKING_DISABLED, winPkg, "screenshot_multiwindow_banking")
                        }
                        return false
                    }
                    if (windowHasFocusedPasswordNode(window)) {
                        pauseShield(PrivacyPauseReason.PASSWORD_FIELD, winPkg, "screenshot_multiwindow_password")
                        return false
                    }
                }
            }
        }
        return true
    }

    /** True when [window]'s tree contains a visible focused editable password node. */
    private fun windowHasFocusedPasswordNode(window: android.view.accessibility.AccessibilityWindowInfo): Boolean {
        val root = window.root ?: return false
        var found = false
        walkNodeTree(root) { node ->
            if (found) return@walkNodeTree false
            if (!node.isVisibleToUser) return@walkNodeTree true
            if (node.isFocused && isEditablePasswordField(node)) {
                found = true
                return@walkNodeTree false
            }
            true
        }
        return found
    }

    /**
     * Shallow visible-node scan (capped at 80 nodes) for sensitive screen text
     * (Secure2u, PIN prompts), so banking websites opened inside browsers are
     * treated exactly like native banking apps.
     */
    private fun containsSensitiveScreenText(root: AccessibilityNodeInfo): Boolean {
        var scanned = 0
        var matched = false
        walkNodeTree(root) { node ->
            if (scanned >= MAX_NODES || matched) return@walkNodeTree false
            if (!node.isVisibleToUser) return@walkNodeTree true
            scanned++
            val text = node.text?.toString().orEmpty()
            val desc = node.contentDescription?.toString().orEmpty()
            val lower = (text + desc).lowercase()
            if (lower.isNotBlank() && isSensitiveScreenText(lower)) {
                matched = true
                return@walkNodeTree false
            }
            true
        }
        return matched
    }

    /**
     * API 30+ on-demand screenshot. Hides the overlay (130ms), captures,
     * downscales to max width 720px, JPEG 60%, Base64 (NO_WRAP). The overlay is
     * restored afterwards in all cases. Returns null on API < 30 or failure
     * (e.g. FLAG_SECURE screens) — callers must treat null as a graceful skip.
     */
    suspend fun captureCompressedScreenshotBase64(
        hideOverlayFirst: suspend () -> Unit,
        restoreOverlayAfter: suspend () -> Unit = {}
    ): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        refreshShieldStateIfNeeded()
        if (currentShieldState == PrivacyShieldState.PAUSED) return null

        // Strict gate BEFORE hiding the overlay.
        if (!isCurrentWindowSafeToCapture()) return null

        var base64: String? = null
        var overlayHidden = false
        try {
            // Overlay views may only be touched on the main thread.
            withContext(Dispatchers.Main) { hideOverlayFirst() }
            overlayHidden = true
            delay(130)

            // RE-CHECK immediately before the capture: the user may have
            // switched to a banking/password window during the 130ms gap.
            if (!isCurrentWindowSafeToCapture()) return null

            // Collect privacy mask rects BEFORE the capture: every visible
            // filled editable node (typed user input), every visible password
            // field, and every TYPE_SYSTEM window (heads-up notifications)
            // gets painted over in the bitmap so its content NEVER leaks into
            // the fallback vision screenshot.
            val sourceBounds = screenBounds()
            val maskRects = collectPrivacyMaskRects(sourceBounds)

            val hardwareBuffer = takeScreenshotOnCallbackExecutor()
            if (hardwareBuffer != null) {
                try {
                    // Heavy bitmap copy/scaling/JPEG compression runs off the
                    // main thread so the overlay restore is never janked.
                    withContext(Dispatchers.Default) {
                        val bitmap = Bitmap.wrapHardwareBuffer(hardwareBuffer, null)
                        if (bitmap != null) {
                            val softwareBitmap = bitmap.copy(Bitmap.Config.ARGB_8888, true)
                            try {
                                base64 = encodeJpegBase64(
                                    softwareBitmap,
                                    maskRects,
                                    sourceBounds
                                )
                            } finally {
                                runCatching { softwareBitmap.recycle() }
                            }
                            runCatching { bitmap.recycle() }
                        }
                    }
                } finally {
                    hardwareBuffer.close()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            base64 = null
        } finally {
            // Cancellation during delay(130)/takeScreenshot must never leave
            // the floating overlay permanently invisible.
            if (overlayHidden) {
                withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main) {
                    restoreOverlayAfter()
                }
            }
        }
        return base64
    }

    /**
     * Screen-coordinate rects that must be painted over in the screenshot:
     * visible filled editable nodes (typed input) and visible password nodes
     * across ALL visible application windows (including split-screen / PiP),
     * plus compact TYPE_SYSTEM windows (e.g. heads-up notifications).
     */
    private fun collectPrivacyMaskRects(sourceBounds: Rect): List<Rect> {
        val masks = mutableListOf<Rect>()
        val rootsToScan = mutableListOf<AccessibilityNodeInfo>()
        runCatching {
            for (window in windows.orEmpty()) {
                if (window.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION) {
                    val winRoot = window.root ?: continue
                    val winPkg = winRoot.packageName?.toString().orEmpty()
                    if (winPkg.isBlank() || winPkg == packageName || isTransientSystemOverlayPackage(winPkg)) {
                        continue
                    }
                    val winBounds = Rect().also { window.getBoundsInScreen(it) }
                    if (!winBounds.isEmpty && Rect.intersects(winBounds, sourceBounds)) {
                        rootsToScan.add(winRoot)
                    }
                }
            }
        }
        if (rootsToScan.isEmpty()) {
            rootInActiveWindow?.let { rootsToScan.add(it) }
        }
        for (root in rootsToScan) {
            walkNodeTree(root) { node ->
                if (!node.isVisibleToUser) return@walkNodeTree true
                val needsMask = (node.isEditable && !node.text.isNullOrBlank()) || node.isPassword
                if (needsMask) {
                    val bounds = Rect().also { node.getBoundsInScreen(it) }
                    if (bounds.width() > MIN_NODE_SIZE && bounds.height() > MIN_NODE_SIZE &&
                        Rect.intersects(bounds, sourceBounds)
                    ) {
                        masks.add(bounds)
                    }
                }
                true
            }
        }
        runCatching {
            for (window in windows.orEmpty()) {
                if (window.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_SYSTEM) {
                    val bounds = Rect()
                    window.getBoundsInScreen(bounds)
                    // Mask compact system windows (heads-up notifications, toasts)
                    // without accidentally blanking the whole screen on a full-screen scrim.
                    if (!bounds.isEmpty &&
                        bounds.height() < (sourceBounds.height() * 0.45f) &&
                        Rect.intersects(bounds, sourceBounds)
                    ) {
                        masks.add(bounds)
                    }
                }
            }
        }
        return masks
    }

    /** Runs AccessibilityService.takeScreenshot (API 30+) and awaits its callback. */
    @androidx.annotation.RequiresApi(Build.VERSION_CODES.R)
    private suspend fun takeScreenshotOnCallbackExecutor(): HardwareBuffer? =
        suspendCancellableCoroutine { cont ->
            takeScreenshot(
                android.view.Display.DEFAULT_DISPLAY,
                callbackExecutor,
                object : android.accessibilityservice.AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(screenshot: android.accessibilityservice.AccessibilityService.ScreenshotResult) {
                        val buf = screenshot.hardwareBuffer
                        if (cont.isActive) {
                            cont.resume(buf) { buf.close() }
                        } else {
                            buf.close()
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        if (cont.isActive) cont.resume(null)
                    }
                }
            )
        }

    private fun encodeJpegBase64(
        source: Bitmap?,
        maskRects: List<Rect> = emptyList(),
        sourceScreenBounds: Rect? = null
    ): String? {
        if (source == null) return null
        val maxWidth = 720
        val bitmap = if (source.width > maxWidth) {
            val scaledHeight = (source.height * (maxWidth.toFloat() / source.width)).toInt()
            Bitmap.createScaledBitmap(source, maxWidth, scaledHeight, true)
        } else {
            source
        }
        // Redact ONLY the real status bar height (scaled proportionally into
        // the resized bitmap, plus a small 8px safety margin, capped at 7% so
        // app toolbars right below the status bar stay visible to Vision).
        // Painting (not cropping) keeps the bitmap dimensions unchanged, so
        // normalized Vision bounding-box y coordinates stay perfectly aligned
        // with real screen coordinates, while incoming bank TAC heads-up
        // notifications and status bar contents are fully hidden.
        val statusBarPx = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val insets = (getSystemService(Context.WINDOW_SERVICE) as WindowManager)
                .currentWindowMetrics.windowInsets
                .getInsetsIgnoringVisibility(android.view.WindowInsets.Type.statusBars()).top
            if (insets > 0) insets else (32 * resources.displayMetrics.density).toInt()
        } else {
            (32 * resources.displayMetrics.density).toInt()
        }
        val scaleFactor = bitmap.width.toFloat() / source.width.toFloat()
        val bandHeight = ((statusBarPx * scaleFactor).toInt() + 8)
            .coerceAtMost((bitmap.height * 0.07f).toInt())
        val maskPaint = Paint().apply { color = Color.rgb(16, 16, 16) }
        if (bandHeight > 0 && bitmap.height > bandHeight) {
            val canvas = Canvas(bitmap)
            canvas.drawRect(
                0f, 0f, bitmap.width.toFloat(), bandHeight.toFloat(),
                maskPaint
            )
        }
        // Paint solid dark rectangles over filled inputs, password fields and
        // system windows (heads-up notifications) so they never leak into the
        // vision fallback. Rects are screen coordinates, scaled to the bitmap.
        if (maskRects.isNotEmpty() && sourceScreenBounds != null) {
            val canvas = Canvas(bitmap)
            val sx = bitmap.width.toFloat() / sourceScreenBounds.width().coerceAtLeast(1)
            val sy = bitmap.height.toFloat() / sourceScreenBounds.height().coerceAtLeast(1)
            maskRects.forEach { rect ->
                val left = (rect.left * sx).toInt().coerceIn(0, bitmap.width)
                val top = (rect.top * sy).toInt().coerceIn(0, bitmap.height)
                val right = (rect.right * sx).toInt().coerceIn(0, bitmap.width)
                val bottom = (rect.bottom * sy).toInt().coerceIn(0, bitmap.height)
                if (right > left && bottom > top) {
                    canvas.drawRect(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat(), maskPaint)
                }
            }
        }
        val bytes = ByteArrayOutputStream().use { stream ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 60, stream)
            stream.toByteArray()
        }
        return try {
            if (bytes.isEmpty()) null else Base64.encodeToString(bytes, Base64.NO_WRAP)
        } finally {
            if (bitmap !== source) runCatching { bitmap.recycle() }
            runCatching { source.recycle() }
        }
    }

    private fun screenBounds(): Rect {
        // Real full-screen bounds (including the navigation bar) so UI-tree
        // clipping matches the Vision overlay coordinate space exactly.
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            wm.maximumWindowMetrics.bounds
        } else {
            @Suppress("DEPRECATION")
            val metrics = android.util.DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(metrics)
            Rect(0, 0, metrics.widthPixels, metrics.heightPixels)
        }
    }

    /**
     * Depth-first walk of the active window tree. Nodes whose package equals our
     * own package (floating overlays) are pruned entirely. The lambda returns true
     * to continue into children, false to prune the branch.
     */
    private inline fun walkNodeTree(
        root: AccessibilityNodeInfo,
        visit: (AccessibilityNodeInfo) -> Boolean
    ) {
        val selfPkg = packageName
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(root)
        var guard = 0
        while (stack.isNotEmpty() && guard < 1200) {
            guard++
            val node = stack.removeLast()
            val nodePkg = node.packageName?.toString()
            if (nodePkg != null && nodePkg == selfPkg) {
                continue
            }
            if (visit(node)) {
                for (i in node.childCount - 1 downTo 0) {
                    val child = runCatching { node.getChild(i) }.getOrNull()
                    if (child != null) stack.addLast(child)
                }
            }
        }
    }
}
