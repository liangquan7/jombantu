package com.jombantu.app.overlay

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.jombantu.app.MainActivity
import com.jombantu.app.R
import com.jombantu.app.model.TranslatedItem
import com.jombantu.app.accessibility.ElderAccessibilityService
import com.jombantu.app.guidance.GuidanceController
import com.jombantu.app.translation.ScreenTranslator
import com.jombantu.app.ui.i18n.AppLanguage
import com.jombantu.app.ui.i18n.LanguageManager
import com.jombantu.app.voice.VoiceHelper
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Foreground service hosting the DUAL-WINDOW overlay:
 *
 *  Window 1 — [PassthroughHighlightView]: full-screen, FLAG_NOT_TOUCHABLE |
 *  FLAG_NOT_FOCUSABLE canvas. Taps inside the flashing red box go straight to
 *  the app underneath.
 *
 *  Window 2 — [FloatingControlBubble]: compact draggable edge-snapping pill
 *  (FLAG_NOT_FOCUSABLE) that expands into the senior action panel on tap.
 */
class FloatingOverlayService : Service() {

    companion object {
        private const val CHANNEL_ID = "jombantu_overlay"
        private const val NOTIFICATION_ID = 42

        private const val ACTION_START = "com.jombantu.app.action.START_OVERLAY"
        private const val ACTION_STOP = "com.jombantu.app.action.STOP_OVERLAY"

        @Volatile
        private var _isRunning = false
        val isRunning: Boolean get() = _isRunning

        @Volatile
        private var serviceInstance: FloatingOverlayService? = null

        private val _runningState = MutableStateFlow(false)
        val runningState: StateFlow<Boolean> = _runningState

        fun start(context: Context) {
            val intent = Intent(context, FloatingOverlayService::class.java)
            intent.action = ACTION_START
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, FloatingOverlayService::class.java)
            intent.action = ACTION_STOP
            serviceInstance?.let { inst ->
                runCatching { inst.startService(intent) }
            } ?: runCatching { context.startService(intent) }
        }
    }

    private lateinit var windowManager: WindowManager
    private var highlightView: PassthroughHighlightView? = null
    private var bubbleView: View? = null
    private var expandedPanel: ViewGroup? = null

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val voiceHelper: VoiceHelper by lazy { VoiceHelper.get(this) }
    private val guidanceController: GuidanceController by lazy {
        GuidanceController(this, overlayBridge)
    }
    private val screenTranslator: ScreenTranslator by lazy {
        ScreenTranslator(this, overlayBridge)
    }

    /** Single bridge object serving both the guidance and translation controllers. */
    private val overlayBridge = object : GuidanceController.OverlayBridge,
        ScreenTranslator.OverlayBridge {
        override fun showHighlight(rect: Rect, label: String) {
            highlightView?.showHighlight(rect, label)
        }
        override fun clearHighlight() {
            highlightView?.clearHighlight()
        }
        override fun showBanner(kind: BannerKind, text: String) {
            highlightView?.showBanner(kind, text)
        }
        override fun clearBanner() {
            highlightView?.clearBanner()
        }
        override suspend fun hideOverlayForScreenshot() {
            highlightView?.visibility = View.GONE
            bubbleView?.visibility = View.GONE
            expandedPanel?.visibility = View.GONE
        }
        override fun restoreOverlayAfterScreenshot() {
            highlightView?.visibility = View.VISIBLE
            bubbleView?.visibility = View.VISIBLE
            expandedPanel?.visibility = View.VISIBLE
        }
        override fun showTranslations(items: List<TranslatedItem>) {
            highlightView?.showTranslations(items)
        }
        override fun clearTranslations() {
            highlightView?.clearTranslations()
        }
        override fun speak(text: String) {
            serviceScope.launch {
                voiceHelper.speak(text, LanguageManager.language.value)
            }
        }
    }

    // ------------------------------------------------------------------------
    // Lifecycle
    // ------------------------------------------------------------------------

    override fun onCreate() {
        super.onCreate()
        serviceInstance = this
        _isRunning = true
        _runningState.value = true
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        createNotificationChannel()
        startInForeground()
        addHighlightWindow()
        addBubbleWindow()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        serviceScope.cancel()
        guidanceController.shutdown()
        screenTranslator.shutdown()
        removeAllWindows()
        if (serviceInstance === this) {
            serviceInstance = null
            _isRunning = false
            _runningState.value = false
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Re-layout the bubble to stay on-screen after rotation.
        bubbleView?.let { snapBubbleToNearestEdge(it) }
    }

    private fun startInForeground() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val hasMic = checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
            val fgsType = if (hasMic) {
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or
                    android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            } else {
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            }
            try {
                startForeground(NOTIFICATION_ID, notification, fgsType)
            } catch (e: Exception) {
                android.util.Log.w("JomBantuOverlay", "Microphone FGS fallback to specialUse", e)
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            }
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(): Notification {
        val launchIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setSmallIcon(android.R.drawable.ic_menu_help)
            .setContentTitle(getString(R.string.overlay_notification_title))
            .setContentText(getString(R.string.overlay_notification_text))
            .setContentIntent(launchIntent)
            .setOngoing(true)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.overlay_notification_channel),
                NotificationManager.IMPORTANCE_LOW
            )
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }
    }

    // ------------------------------------------------------------------------
    // Window 1 — passthrough highlight canvas
    // ------------------------------------------------------------------------

    private fun addHighlightWindow() {
        val view = PassthroughHighlightView(this)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        // Android 12+ blocks touches passing through overlays that obscure
        // more than the system's maximumObscuringOpacityForTouch — stay just
        // under that limit so taps still reach the app underneath.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val maxOpacity = (
                getSystemService(Context.INPUT_SERVICE) as? android.hardware.input.InputManager
                )?.maximumObscuringOpacityForTouch ?: 0.8f
            params.alpha = (maxOpacity - 0.02f).coerceIn(0.5f, 0.78f)
        } else {
            params.alpha = 0.95f
        }
        windowManager.addView(view, params)
        highlightView = view
    }

    // ------------------------------------------------------------------------
    // Window 2 — draggable control bubble
    // ------------------------------------------------------------------------

    @SuppressLint("ClickableViewAccessibility")
    private fun addBubbleWindow() {
        val density = resources.displayMetrics.density
        val bubbleSize = (56 * density).toInt()

        val bubble = TextView(this).apply {
            text = currentBubbleLabel()
            setTextColor(Color.WHITE)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#EE064E3B"))
                setStroke((3 * density).toInt(), Color.WHITE)
            }
            maxLines = 1
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.MIDDLE
        }

        val params = WindowManager.LayoutParams(
            bubbleSize,
            bubbleSize,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = resources.displayMetrics.widthPixels - bubbleSize - (8 * density).toInt()
            y = (140 * density).toInt()
        }

        attachBubbleDragAndTap(bubble, params, bubbleSize)

        windowManager.addView(bubble, params)
        bubbleView = bubble
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachBubbleDragAndTap(
        bubble: TextView,
        params: WindowManager.LayoutParams,
        bubbleSize: Int
    ) {
        val touchSlop = 12 * resources.displayMetrics.density
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false

        bubble.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startX = params.x
                    startY = params.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (moved || Math.abs(dx) > touchSlop || Math.abs(dy) > touchSlop) {
                        moved = true
                        params.x = (startX + dx).toInt()
                        params.y = (startY + dy).toInt()
                        runCatching { windowManager.updateViewLayout(bubble, params) }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (!moved && event.actionMasked == MotionEvent.ACTION_UP) {
                        onBubbleTapped(params)
                    } else {
                        snapBubbleToNearestEdge(bubble)
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun snapBubbleToNearestEdge(bubble: View) {
        val params = bubble.layoutParams as? WindowManager.LayoutParams ?: return
        val screenW = resources.displayMetrics.widthPixels
        val bubbleWidth = bubble.width.takeIf { it > 0 } ?: params.width
        val midpoint = params.x + bubbleWidth / 2
        params.x = if (midpoint < screenW / 2) 0 else screenW - bubbleWidth
        runCatching { windowManager.updateViewLayout(bubble, params) }
    }

    private fun onBubbleTapped(bubbleParams: WindowManager.LayoutParams) {
        if (guidanceController.isRecordingVoiceGoal) {
            guidanceController.finishVoiceGoalEarly()
            return
        }
        if (expandedPanel != null) {
            collapsePanel()
        } else {
            expandPanel(bubbleParams)
        }
    }

    // ------------------------------------------------------------------------
    // Expanded action panel (still inside Window 2's overlay stack)
    // ------------------------------------------------------------------------

    @SuppressLint("ClickableViewAccessibility")
    private fun expandPanel(bubbleParams: WindowManager.LayoutParams) {
        val strings = stringsForCurrentLanguage()
        val density = resources.displayMetrics.density
        val context = this

        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = 18 * density
                setColor(Color.parseColor("#F5FFFFFF"))
                setStroke((2 * density).toInt(), Color.parseColor("#FF064E3B"))
            }
            setPadding(
                (14 * density).toInt(), (12 * density).toInt(),
                (14 * density).toInt(), (14 * density).toInt()
            )
            // Tap anywhere outside the menu to dismiss/collapse it cleanly.
            setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                    collapsePanel()
                    true
                } else {
                    false
                }
            }
        }

        // Top header row with title + clear "Hide / 收起 ✕" button so the panel can
        // always be closed without stopping the floating bubble.
        val dismissLabel = when (LanguageManager.language.value) {
            AppLanguage.ZH -> "收起 ✕"
            AppLanguage.BM -> "Tutup ✕"
            AppLanguage.EN -> "Hide ✕"
        }
        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        val titleView = TextView(context).apply {
            text = strings.appTitle
            setTextColor(Color.parseColor("#FF064E3B"))
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val dismissBtn = TextView(context).apply {
            text = dismissLabel
            setTextColor(Color.parseColor("#FF1F2937"))
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                cornerRadius = 10 * density
                setColor(Color.parseColor("#FFE5E7EB"))
            }
            setPadding(
                (12 * density).toInt(), (6 * density).toInt(),
                (12 * density).toInt(), (6 * density).toInt()
            )
            setOnClickListener { collapsePanel() }
        }
        headerRow.addView(titleView)
        headerRow.addView(dismissBtn)
        panel.addView(headerRow)
        panel.addView(spacing(10f, density))

        fun actionButton(label: String, bg: Int, onClick: () -> Unit): TextView =
            TextView(context).apply {
                text = label
                setTextColor(Color.WHITE)
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    cornerRadius = 12 * density
                    setColor(bg)
                }
                setPadding(0, (12 * density).toInt(), 0, (12 * density).toInt())
                setOnClickListener { onClick() }
            }

        // 1. Guide me (voice) & Explain current screen
        panel.addView(actionButton(strings.bubbleGuideMe, Color.parseColor("#FF064E3B")) {
            collapsePanel()
            highlightView?.clearTranslations()
            serviceScope.launch { startVoiceGuidance() }
        })
        panel.addView(spacing(6f, density))
        panel.addView(actionButton(strings.bubblePresetExplain, Color.parseColor("#FF0B6E4F")) {
            collapsePanel()
            highlightView?.clearTranslations()
            guidanceController.explainCurrentScreen()
        })

        // 2. Translate screen
        panel.addView(spacing(6f, density))
        panel.addView(actionButton(strings.bubbleTranslate, Color.parseColor("#FF0288D1")) {
            collapsePanel()
            guidanceController.cancelActiveGuidanceOnly()
            serviceScope.launch { screenTranslator.translateCurrentScreen() }
        })

        // 3. Vault quick action (Phase 3 hook)
        panel.addView(spacing(6f, density))
        panel.addView(actionButton(strings.bubbleVault, Color.parseColor("#FF5E35B1")) {
            collapsePanel()
            onQuickPasswordAction(ElderAccessibilityService.instance?.lastEventPackageName)
        })

        // 4. Stop guidance + close bubble
        panel.addView(spacing(6f, density))
        panel.addView(actionButton(strings.bubbleClear, Color.parseColor("#FF616161")) {
            collapsePanel()
            clearOverlayAndStopGuidance()
        })
        panel.addView(spacing(6f, density))
        panel.addView(actionButton(strings.bubbleClose, Color.parseColor("#FFB71C1C")) {
            collapsePanel()
            FloatingOverlayService.stop(this)
        })

        val panelWidth = min(
            (resources.displayMetrics.widthPixels * 0.62f).toInt(),
            (240 * density).toInt()
        )
        val panelParams = WindowManager.LayoutParams(
            panelWidth,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
                or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = clampHorizontal(bubbleParams.x, panelWidth)
            y = clampVertical(bubbleParams.y)
        }

        windowManager.addView(panel, panelParams)
        expandedPanel = panel
    }

    private fun spacing(heightDp: Float, density: Float): View =
        View(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (heightDp * density).toInt()
            )
        }

    private fun clampHorizontal(x: Int, panelWidth: Int): Int {
        val screenW = resources.displayMetrics.widthPixels
        return if (x + panelWidth > screenW - 8) max(8, screenW - panelWidth - 8) else x
    }

    private fun clampVertical(y: Int): Int = max(y, (60 * resources.displayMetrics.density).toInt())

    private fun collapsePanel() {
        expandedPanel?.let { panel ->
            runCatching { windowManager.removeView(panel) }
        }
        expandedPanel = null
    }

    // ------------------------------------------------------------------------
    // Bubble actions
    // ------------------------------------------------------------------------

    private fun startVoiceGuidance() {
        guidanceController.startVoiceGoalCapture()
    }

    /**
     * Phase 3 vault quick action: launches MainActivity straight into the Vault
     * tab, pre-filtered for the foreground app, with the quick-generate card
     * open so the senior can generate & save (or view) a password for the app
     * they are currently using — 1 tap from anywhere.
     */
    fun onQuickPasswordAction(foregroundPackage: String?) {
        val strings = stringsForCurrentLanguage()
        val pkg = foregroundPackage?.takeIf { it.isNotBlank() && it != packageName }
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            action = MainActivity.ACTION_OPEN_VAULT
            putExtra(MainActivity.EXTRA_VAULT_PACKAGE, pkg)
            putExtra(MainActivity.EXTRA_VAULT_QUICK_GENERATE, true)
        }
        runCatching { startActivity(intent) }
            .onFailure {
                Toast.makeText(this, strings.vaultQuickToast + (pkg ?: ""), Toast.LENGTH_LONG).show()
            }
    }

    private fun clearOverlayAndStopGuidance() {
        guidanceController.stopGuidance(showNotice = false)
        screenTranslator.clearTranslation()
        voiceHelper.stopSpeaking()
    }

    private fun stringsForCurrentLanguage(): com.jombantu.app.ui.i18n.AppStrings =
        com.jombantu.app.ui.i18n.stringsFor(LanguageManager.language.value)

    private fun currentBubbleLabel(): String {
        val lang = LanguageManager.language.value
        return when (lang) {
            AppLanguage.ZH -> "帮我"
            AppLanguage.BM -> "Bantu"
            AppLanguage.EN -> "Help"
        }
    }

    private fun removeAllWindows() {
        highlightView?.let { runCatching { windowManager.removeView(it) } }
        expandedPanel?.let { runCatching { windowManager.removeView(it) } }
        bubbleView?.let { runCatching { windowManager.removeView(it) } }
        highlightView = null
        expandedPanel = null
        bubbleView = null
    }

    // ------------------------------------------------------------------
    // Public helpers for tests/controllers
    // ------------------------------------------------------------------

    fun showTranslationOverlay(items: List<TranslatedItem>) {
        highlightView?.showTranslations(items)
    }

    fun clearTranslationOverlay() {
        highlightView?.clearTranslations()
    }

    fun notifyLanguageChanged() {
        bubbleView?.let { view ->
            (view as? TextView)?.text = currentBubbleLabel()
        }
    }
}
