package com.jombantu.app.overlay

import android.animation.ValueAnimator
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
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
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
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop

/** Visual states driving the floating bubble's color and label. */
enum class BubbleVisualState { IDLE, LISTENING, THINKING, GUIDING }

/**
 * Foreground service hosting the overlay windows:
 *
 *  Window 1 — [PassthroughHighlightView]: full-screen, FLAG_NOT_TOUCHABLE |
 *  FLAG_NOT_FOCUSABLE canvas. Taps inside the flashing red box go straight to
 *  the app underneath.
 *
 *  Window 2 — [FloatingControlBubble]: compact draggable edge-snapping pill
 *  (FLAG_NOT_FOCUSABLE) that expands into the senior action panel on tap.
 *
 *  Window 3 — Interactive Top Card: a touchable TYPE_APPLICATION_OVERLAY card
 *  below the status bar showing the live status / explanation / translation
 *  summary, with Replay / Next / Close action buttons. Banners must be
 *  interactive, so they can NOT live in the non-touchable Window 1.
 */
class FloatingOverlayService : Service() {

    companion object {
        private const val CHANNEL_ID = "jombantu_overlay"
        private const val NOTIFICATION_ID = 42

        private const val ACTION_START = "com.jombantu.app.action.START_OVERLAY"
        private const val ACTION_STOP = "com.jombantu.app.action.STOP_OVERLAY"

        private const val COLOR_EMERALD = 0xFF0D6E66.toInt()
        private const val COLOR_EMERALD_SOFT = 0xFF34D399.toInt()
        private const val COLOR_LISTENING_RED = 0xFFDC2626.toInt()
        private const val COLOR_THINKING_AMBER = 0xFFD97706.toInt()

        @Volatile
        private var _isRunning = false
        val isRunning: Boolean get() = _isRunning

        @Volatile
        private var serviceInstance: FloatingOverlayService? = null

        private val _runningState = MutableStateFlow(false)
        val runningState: StateFlow<Boolean> = _runningState

        fun start(context: Context) {
            // Android 12+ throws ForegroundServiceDidNotStartInTimeException /
            // crashes when a foreground service is started without the overlay
            // permission: never enqueue the start at all when it is missing.
            if (!Settings.canDrawOverlays(context)) return
            val intent = Intent(context, FloatingOverlayService::class.java)
            intent.action = ACTION_START
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            // Never start the service just to stop it: if nothing is running
            // there is no service to receive the STOP intent.
            if (!_isRunning && serviceInstance == null) return
            serviceInstance?.let { inst ->
                runCatching { inst.stopSelf() }
            } ?: runCatching { context.stopService(Intent(context, FloatingOverlayService::class.java)) }
        }
    }

    private lateinit var windowManager: WindowManager
    private var highlightView: PassthroughHighlightView? = null
    private var bubbleView: View? = null
    private var expandedPanel: ViewGroup? = null

    // Window 3 — interactive top result / guidance card.
    private var topCardView: ViewGroup? = null
    private var topCardContentView: ViewGroup? = null
    private var topCardDragHintView: TextView? = null
    private var topCardHeaderCloseBtn: TextView? = null
    private var topCardTextView: TextView? = null
    private var topCardActionBar: LinearLayout? = null
    private var topCardReplayBtn: TextView? = null
    private var topCardNextBtn: TextView? = null
    private var topCardDoneBtn: TextView? = null
    private var topCardCloseBtn: TextView? = null
    private var topCardKind: BannerKind = BannerKind.INSTRUCTION
    private var topCardIsLoading = false
    private var topCardHasContent = false
    private var topCardText: String = ""
    private var topCardAtBottom = false
    private var topCardUserPinned = false
    private var topCardDragging = false
    private var topCardAnimator: ValueAnimator? = null

    @Volatile
    private var bubbleState = BubbleVisualState.IDLE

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
            repositionTopCard(rect)
            highlightView?.showHighlight(rect, label)
        }
        override fun clearHighlight() {
            repositionTopCard(null)
            highlightView?.clearHighlight()
        }
        override fun showBanner(kind: BannerKind, text: String, isLoading: Boolean) {
            showTopCard(kind, text, isLoading)
        }
        override fun clearBanner() {
            hideTopCard()
        }
        override fun updateBubbleState(state: BubbleVisualState) {
            updateBubbleStatus(state)
        }
        override suspend fun hideOverlayForScreenshot() {
            highlightView?.visibility = View.GONE
            bubbleView?.visibility = View.GONE
            expandedPanel?.visibility = View.GONE
            topCardView?.visibility = View.GONE
        }
        override fun restoreOverlayAfterScreenshot() {
            if (highlightView?.hasAnyContent == true) {
                highlightView?.visibility = View.VISIBLE
            }
            bubbleView?.visibility = View.VISIBLE
            expandedPanel?.visibility = View.VISIBLE
            if (topCardHasContent) topCardView?.visibility = View.VISIBLE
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
        // Overlay permission can be revoked while the service is being started:
        // adding overlay windows without it throws BadTokenException and crashes.
        // Bail out cleanly WITHOUT ever marking the service as running — but
        // still satisfy the foreground-service contract (startForeground within
        // the ANR window) when the race happens after startForegroundService().
        if (!Settings.canDrawOverlays(this)) {
            _isRunning = false
            _runningState.value = false
            serviceInstance = null
            createNotificationChannel()
            startInForeground()
            stopSelf()
            return
        }
        serviceInstance = this
        _isRunning = true
        _runningState.value = true
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        createNotificationChannel()
        startInForeground()
        addHighlightWindow()
        addBubbleWindow()
        addTopCardWindow()

        // Language switches from the main app refresh every live overlay label.
        serviceScope.launch {
            LanguageManager.language.drop(1).collect {
                notifyLanguageChanged()
            }
        }
        // Any scroll by the user makes on-screen translation badges stale AND
        // clears a stale guidance red box so it never floats over scrolled-away
        // content.
        serviceScope.launch {
            ElderAccessibilityService.scrollEvents.drop(1).collect {
                clearTranslationOverlay()
                highlightView?.clearHighlight()
                guidanceController.onUserScrolled()
            }
        }
        // Navigating to a new page (tap/window switch) also invalidates old
        // translation badges, so they never linger onto the next screen.
        serviceScope.launch {
            ElderAccessibilityService.interactionEvents.drop(1).collect {
                clearTranslationOverlay()
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        // START_NOT_STICKY: a background FGS restart with no user intent would
        // re-show overlays on Android 12+ without a explicit user request.
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        topCardAnimator?.cancel()
        voiceHelper.stopSpeaking()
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

    /**
     * Fires ONLY when the user swipes JomBantu itself away from Recents —
     * never on Home press or app switches, so the bubble keeps working across
     * Facebook / Touch 'n Go. Shuts down cleanly without auto-reappearing.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        clearOverlayAndStopGuidance()
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Re-layout the bubble to stay on-screen after rotation.
        bubbleView?.let { snapBubbleToNearestEdge(it) }
        // Rotation invalidates the user's pinned y position; restart the card
        // from the top with auto-dodge re-enabled.
        topCardUserPinned = false
        topCardAtBottom = false
        topCardAnimator?.cancel()
        snapTopCardTo(false, animate = false)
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
                    NOTIFICATION_ID, notification,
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
        val bubbleSize = (60 * density).toInt()

        val bubble = TextView(this).apply {
            text = currentBubbleLabel()
            setTextColor(Color.WHITE)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            gravity = Gravity.CENTER
            maxLines = 1
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.MIDDLE
        }
        renderBubble(bubble, BubbleVisualState.IDLE)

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

    private fun renderBubble(bubble: TextView, state: BubbleVisualState) {
        val density = resources.displayMetrics.density
        val bgColor: Int
        val ringColor: Int
        val label: String
        when (state) {
            BubbleVisualState.IDLE -> {
                bgColor = COLOR_EMERALD
                ringColor = Color.WHITE
                label = currentBubbleLabel()
            }
            BubbleVisualState.LISTENING -> {
                bgColor = COLOR_LISTENING_RED
                ringColor = Color.WHITE
                label = when (LanguageManager.language.value) {
                    AppLanguage.ZH -> "⏹ 说完"
                    AppLanguage.BM -> "⏹ Siap"
                    AppLanguage.EN -> "⏹ Done"
                }
            }
            BubbleVisualState.THINKING -> {
                bgColor = COLOR_THINKING_AMBER
                ringColor = Color.WHITE
                label = "⏳"
            }
            BubbleVisualState.GUIDING -> {
                bgColor = COLOR_EMERALD
                ringColor = COLOR_EMERALD_SOFT
                label = currentBubbleLabel()
            }
        }
        bubble.text = label
        bubble.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(bgColor)
            setStroke((2.5 * density).toInt(), ringColor)
        }
    }

    fun updateBubbleStatus(state: BubbleVisualState) {
        bubbleState = state
        (bubbleView as? TextView)?.let { renderBubble(it, state) }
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
        // Clamp y as well so rotation (shorter new height) never leaves the
        // bubble pinned off-screen below the visible area.
        val maxY = (realScreenHeightPx() - bubbleHeightPx(bubble, params)).coerceAtLeast(0)
        params.y = params.y.coerceIn(0, maxY)
        runCatching { windowManager.updateViewLayout(bubble, params) }
    }

    private fun bubbleHeightPx(bubble: View, params: WindowManager.LayoutParams): Int =
        bubble.height.takeIf { it > 0 } ?: params.height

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
    // Window 3 — interactive top result / guidance card
    // ------------------------------------------------------------------------

    @SuppressLint("ClickableViewAccessibility")
    private fun addTopCardWindow() {
        val density = resources.displayMetrics.density
        val context = this

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = 18 * density
                setColor(0xF50D5C56.toInt())
                setStroke((2 * density).toInt(), 0x66FFFFFF)
            }
            elevation = 6 * density
        }

        // Sleek drag handle strip at the very top of the card: grab and drag
        // anywhere on it, or single-tap it to flip between top and bottom.
        val dragHint = TextView(context).apply {
            setTextColor(0xB3FFFFFF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            gravity = Gravity.CENTER
            maxLines = 1
            isSingleLine = true
        }
        val dragHandle = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            addView(
                View(context).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        (36 * density).toInt(),
                        (4 * density).toInt()
                    ).apply { marginEnd = (8 * density).toInt() }
                    background = GradientDrawable().apply {
                        cornerRadius = 2 * density
                        setColor(0x99FFFFFF.toInt())
                    }
                }
            )
            addView(
                dragHint,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
        // Compact close icon at the top-right of the drag header when the
        // bottom bar is showing the 3 active-guidance buttons (Replay / Next /
        // Done) or while loading, so the user can always dismiss immediately.
        val headerCloseBtn = TextView(context).apply {
            text = "✕"
            setTextColor(Color.WHITE)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                cornerRadius = 12 * density
                setColor(0x40FFFFFF)
            }
            setOnClickListener { dismissTopCardAndStopEverything() }
            visibility = View.GONE
        }
        val headerBar = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (34 * density).toInt()
            )
            addView(dragHandle)
            addView(
                headerCloseBtn,
                FrameLayout.LayoutParams(
                    (30 * density).toInt(),
                    (24 * density).toInt(),
                    Gravity.END or Gravity.CENTER_VERTICAL
                ).apply { marginEnd = (10 * density).toInt() }
            )
        }

        val scrollView = MaxHeightScrollView(context, (240 * density).toInt()).apply {
            // Persistent scrollbar so it is obvious when a longer translation
            // or explanation can be scrolled.
            isVerticalScrollBarEnabled = true
            isScrollbarFadingEnabled = false
        }
        val textView = TextView(context).apply {
            setTextColor(Color.WHITE)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setLineSpacing(2f * density, 1f)
            setPadding(
                (16 * density).toInt(), (4 * density).toInt(),
                (16 * density).toInt(), (8 * density).toInt()
            )
        }
        scrollView.addView(
            textView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        card.addView(headerBar)
        card.addView(
            scrollView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        val actionReplay = TextView(context)
        val actionNext = TextView(context)
        val actionDone = TextView(context)
        val actionClose = TextView(context)
        val actionBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(
                (12 * density).toInt(), (4 * density).toInt(),
                (12 * density).toInt(), (10 * density).toInt()
            )
        }
        listOf(actionReplay, actionNext, actionDone, actionClose).forEach { btn ->
            actionBar.addView(
                btn,
                LinearLayout.LayoutParams(0, (40 * density).toInt(), 1f).apply {
                    marginStart = (3 * density).toInt()
                    marginEnd = (3 * density).toInt()
                }
            )
        }
        styleTopCardButton(actionReplay)
        styleTopCardButton(actionNext)
        styleTopCardButton(actionDone, highlightEmerald = true)
        styleTopCardButton(actionClose)
        actionReplay.setOnClickListener {
            if (topCardText.isNotBlank()) {
                serviceScope.launch {
                    voiceHelper.speak(topCardText, LanguageManager.language.value)
                }
            }
        }
        actionNext.setOnClickListener {
            guidanceController.triggerNextStepManually()
        }
        actionDone.setOnClickListener {
            guidanceController.markCompletedByUser()
        }
        actionClose.setOnClickListener { dismissTopCardAndStopEverything() }
        card.addView(
            actionBar,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        val root = FrameLayout(context).apply {
            setPadding((12 * density).toInt(), 0, (12 * density).toInt(), 0)
            addView(
                card,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
            visibility = View.GONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            // Gravity is ALWAYS TOP: vertical placement is driven purely by
            // params.y so dragging tracks the finger 1:1 with no gravity flip.
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = topCardTopSnapY()
        }

        attachTopCardDrag(dragHandle, root, params, scrollView)

        // A bottom-pinned card that grows/shrinks after a layout pass must
        // re-derive its y so it never clips behind the nav bar nor floats too
        // high above it.
        root.addOnLayoutChangeListener { view, _, _, _, bottom, _, _, _, oldBottom ->
            if (view.visibility != View.VISIBLE) return@addOnLayoutChangeListener
            if (!topCardAtBottom || topCardDragging || topCardAnimator?.isRunning == true) {
                return@addOnLayoutChangeListener
            }
            val lp = view.layoutParams as? WindowManager.LayoutParams ?: return@addOnLayoutChangeListener
            if (bottom != oldBottom && lp.y != topCardBottomSnapY()) {
                lp.y = topCardBottomSnapY()
                runCatching { windowManager.updateViewLayout(view, lp) }
            }
        }

        windowManager.addView(root, params)
        topCardView = root
        topCardContentView = card
        topCardDragHintView = dragHint
        topCardHeaderCloseBtn = headerCloseBtn
        topCardTextView = textView
        topCardActionBar = actionBar
        topCardReplayBtn = actionReplay
        topCardNextBtn = actionNext
        topCardDoneBtn = actionDone
        topCardCloseBtn = actionClose
    }

    /**
     * Drag + tap handling for the card's drag handle strip. ACTION_DOWN
     * captures the anchor, ACTION_MOVE tracks the finger 1:1 (clamped between
     * snap positions), ACTION_UP either treats a still finger as a toggle tap
     * or commits a decisive flick/drag toward the closer edge.
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun attachTopCardDrag(
        handle: View,
        root: View,
        params: WindowManager.LayoutParams,
        scrollView: ScrollView
    ) {
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        var downRawY = 0f
        var startY = 0
        var moved = false

        handle.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    topCardAnimator?.cancel()
                    downRawY = event.rawY
                    startY = params.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = event.rawY - downRawY
                    if (moved || abs(dy) > touchSlop) {
                        moved = true
                        topCardDragging = true
                        params.y = (startY + dy).toInt()
                            .coerceIn(topCardTopSnapY(), topCardBottomSnapY())
                        runCatching { windowManager.updateViewLayout(root, params) }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    topCardDragging = false
                    topCardUserPinned = true
                    if (!moved && event.actionMasked == MotionEvent.ACTION_UP) {
                        // Single tap on the handle flips top <-> bottom.
                        snapTopCardTo(!topCardAtBottom, animate = true)
                    } else {
                        val dy = event.rawY - downRawY
                        val snapToBottom = if (abs(dy) >= 48 * resources.displayMetrics.density) {
                            dy > 0
                        } else {
                            (params.y - topCardTopSnapY()) >
                                (topCardBottomSnapY() - params.y)
                        }
                        snapTopCardTo(snapToBottom, animate = true)
                    }
                    true
                }
                else -> false
            }
        }

        // Allow dragging from the text area itself when the text does not need
        // to scroll — otherwise return false so scrolling and button taps work
        // 100% normally.
        var contentDownRawY = 0f
        var contentStartY = 0
        var contentMoved = false
        scrollView.setOnTouchListener { _, event ->
            val scrollable =
                scrollView.canScrollVertically(1) || scrollView.canScrollVertically(-1)
            if (scrollable) return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    topCardAnimator?.cancel()
                    contentDownRawY = event.rawY
                    contentStartY = params.y
                    contentMoved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = event.rawY - contentDownRawY
                    if (contentMoved || abs(dy) > touchSlop) {
                        contentMoved = true
                        topCardDragging = true
                        params.y = (contentStartY + dy).toInt()
                            .coerceIn(topCardTopSnapY(), topCardBottomSnapY())
                        runCatching { windowManager.updateViewLayout(root, params) }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (!contentMoved) return@setOnTouchListener false
                    topCardDragging = false
                    topCardUserPinned = true
                    val dy = event.rawY - contentDownRawY
                    val snapToBottom = if (abs(dy) >= 48 * resources.displayMetrics.density) {
                        dy > 0
                    } else {
                        (params.y - topCardTopSnapY()) >
                            (topCardBottomSnapY() - params.y)
                    }
                    snapTopCardTo(snapToBottom, animate = true)
                    true
                }
                else -> false
            }
        }
    }

    private fun topCardTopSnapY(): Int =
        statusBarHeightPx() + (8 * resources.displayMetrics.density).toInt()

    private fun topCardBottomSnapY(): Int {
        val density = resources.displayMetrics.density
        val measuredCardHeight =
            topCardView?.height?.takeIf { it > 0 } ?: (200 * density).toInt()
        return (realScreenHeightPx() - measuredCardHeight -
            navigationBarHeightPx() - (16 * density).toInt())
            .coerceAtLeast(topCardTopSnapY())
    }

    /** Smoothly (or instantly) moves the card to the top or bottom snap position. */
    private fun snapTopCardTo(bottom: Boolean, animate: Boolean = true) {
        topCardAnimator?.cancel()
        topCardAtBottom = bottom
        val view = topCardView ?: return
        val params = view.layoutParams as? WindowManager.LayoutParams ?: return
        val targetY = if (bottom) topCardBottomSnapY() else topCardTopSnapY()
        if (!animate) {
            params.y = targetY
            runCatching { windowManager.updateViewLayout(view, params) }
            return
        }
        topCardAnimator = ValueAnimator.ofInt(params.y, targetY).apply {
            duration = 180L
            interpolator = DecelerateInterpolator()
            addUpdateListener { animator ->
                params.y = animator.animatedValue as Int
                runCatching { windowManager.updateViewLayout(view, params) }
            }
            start()
        }
    }

    private fun styleTopCardButton(btn: TextView, highlightEmerald: Boolean = false) {
        val density = resources.displayMetrics.density
        btn.apply {
            setTextColor(Color.WHITE)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            gravity = Gravity.CENTER
            maxLines = 1
            isSingleLine = true
            background = GradientDrawable().apply {
                cornerRadius = 20 * density
                if (highlightEmerald) {
                    setColor(0xFF10B981.toInt())
                    setStroke((1.5f * density).toInt(), 0xAAFFFFFF.toInt())
                } else {
                    setColor(0x59FFFFFF)
                }
            }
        }
    }

    private fun showTopCard(kind: BannerKind, text: String, isLoading: Boolean) {
        val card = topCardContentView ?: return
        val density = resources.displayMetrics.density
        topCardText = text
        topCardHasContent = true
        topCardKind = kind
        topCardIsLoading = isLoading

        (card.background as? GradientDrawable)?.apply {
            // ~80% opacity: white text stays crisp while screen content faintly
            // shows through; the 1.5dp translucent edge keeps the card readable.
            setColor(
                when (kind) {
                    BannerKind.PRIVACY -> 0xCC1E3A8A.toInt()
                    BannerKind.SCAM -> 0xCCB91C1C.toInt()
                    else -> 0xCC0D5C56.toInt()
                }
            )
            setStroke((1.5f * density).toInt(), 0x55FFFFFF)
        }
        topCardTextView?.text = text
        updateTopCardButtonVisibility()
        refreshTopCardLabels()

        topCardView?.let { root ->
            if (root.visibility != View.VISIBLE) {
                root.alpha = 0f
                root.visibility = View.VISIBLE
                root.animate().alpha(1f).setDuration(150).start()
            }
            // Bottom-pinned cards re-derive their y after the new text is
            // measured, so a taller card never overlaps the navigation bar.
            root.post {
                if (topCardAtBottom && !topCardDragging) {
                    snapTopCardTo(true, animate = false)
                }
            }
        }
    }

    private fun hideTopCard() {
        topCardHasContent = false
        topCardText = ""
        topCardView?.visibility = View.GONE
        topCardUserPinned = false
        // Next card starts fresh from the top with no stale user pin.
        snapTopCardTo(false, animate = false)
    }

    private fun updateTopCardButtonVisibility() {
        val showGuidanceControls =
            !topCardIsLoading && guidanceController.isGuidanceActive && topCardKind == BannerKind.INSTRUCTION
        topCardActionBar?.visibility = if (topCardIsLoading) View.GONE else View.VISIBLE
        topCardNextBtn?.visibility = if (showGuidanceControls) View.VISIBLE else View.GONE
        topCardDoneBtn?.visibility = if (showGuidanceControls) View.VISIBLE else View.GONE
        topCardCloseBtn?.visibility = if (!topCardIsLoading && !showGuidanceControls) View.VISIBLE else View.GONE
        // Compact header close button appears whenever the bottom Close button
        // is not shown (active guidance 3-button bar or loading state).
        topCardHeaderCloseBtn?.visibility = if (topCardIsLoading || showGuidanceControls) View.VISIBLE else View.GONE
    }

    private fun refreshTopCardLabels() {
        val lang = LanguageManager.language.value
        topCardDragHintView?.text = when (lang) {
            AppLanguage.ZH -> "↕ 上下拖动"
            AppLanguage.BM -> "↕ Seret atas/bawah"
            AppLanguage.EN -> "↕ Drag top/bottom"
        }
        topCardReplayBtn?.text = when (lang) {
            AppLanguage.ZH -> "🔊 重听"
            AppLanguage.BM -> "🔊 Ulang"
            AppLanguage.EN -> "🔊 Replay"
        }
        topCardNextBtn?.text = when (lang) {
            AppLanguage.ZH -> "⏭ 下一步"
            AppLanguage.BM -> "⏭ Seterusnya"
            AppLanguage.EN -> "⏭ Next"
        }
        topCardDoneBtn?.text = when (lang) {
            AppLanguage.ZH -> "✓ 完成"
            AppLanguage.BM -> "✓ Siap"
            AppLanguage.EN -> "✓ Done"
        }
        topCardCloseBtn?.text = when (lang) {
            AppLanguage.ZH -> "✕ 关闭"
            AppLanguage.BM -> "✕ Tutup"
            AppLanguage.EN -> "✕ Close"
        }
        topCardHeaderCloseBtn?.contentDescription = when (lang) {
            AppLanguage.ZH -> "关闭"
            AppLanguage.BM -> "Tutup"
            AppLanguage.EN -> "Close"
        }
    }

    private fun dismissTopCardAndStopEverything() {
        voiceHelper.stopSpeaking()
        guidanceController.stopGuidance(showNotice = false)
        highlightView?.clearHighlight()
        highlightView?.clearTranslations()
        screenTranslator.clearTranslation()
        hideTopCard()
    }

    private fun statusBarHeightPx(): Int {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val insets = windowManager.currentWindowMetrics.windowInsets
                .getInsetsIgnoringVisibility(android.view.WindowInsets.Type.statusBars())
            if (insets.top > 0) return insets.top
            return (24 * resources.displayMetrics.density).toInt()
        }
        @SuppressLint("InternalInsetResource", "DiscouragedApi")
        val resId = resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (resId > 0) resources.getDimensionPixelSize(resId)
        else (24 * resources.displayMetrics.density).toInt()
    }

    private fun navigationBarHeightPx(): Int {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val insets = windowManager.currentWindowMetrics.windowInsets
                .getInsetsIgnoringVisibility(android.view.WindowInsets.Type.navigationBars())
            if (insets.bottom > 0) return insets.bottom
            return 0
        }
        @SuppressLint("InternalInsetResource", "DiscouragedApi")
        val resId = resources.getIdentifier("navigation_bar_height", "dimen", "android")
        return if (resId > 0) resources.getDimensionPixelSize(resId)
        else 0
    }

    private fun realScreenHeightPx(): Int = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        windowManager.maximumWindowMetrics.bounds.height()
    } else {
        @Suppress("DEPRECATION")
        android.util.DisplayMetrics().let { metrics ->
            windowManager.defaultDisplay.getRealMetrics(metrics)
            metrics.heightPixels
        }
    }

    /**
     * Moves the top card to the screen bottom when the guidance target sits in
     * the top ~220dp (Facebook's "What's on your mind?" etc.), so the card
     * never covers the highlighted control. Restores the top position once
     * the target is null or lower on screen.
     */
    private fun repositionTopCard(target: Rect?) {
        // Once the user pins the card, auto-dodge must never fight their choice.
        if (topCardUserPinned) return
        val density = resources.displayMetrics.density
        val threshold = statusBarHeightPx() + (220 * density).toInt()
        val moveToBottom = target != null && target.top < threshold
        if (moveToBottom == topCardAtBottom) return
        snapTopCardTo(moveToBottom, animate = topCardView?.visibility == View.VISIBLE)
    }

    /** ScrollView that never grows past [maxHeightPx]; content scrolls instead. */
    private class MaxHeightScrollView(context: Context, private val maxHeightPx: Int) :
        ScrollView(context) {
        override fun onMeasure(widthSpec: Int, heightSpec: Int) {
            super.onMeasure(widthSpec, heightSpec)
            if (measuredHeight > maxHeightPx) {
                setMeasuredDimension(measuredWidth, maxHeightPx)
            }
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
        val lang = LanguageManager.language.value

        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = 18 * density
                setColor(0xF5FFFFFF.toInt())
                setStroke((2 * density).toInt(), 0xFF064E3B.toInt())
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
        val dismissLabel = when (lang) {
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
            setTextColor(0xFF064E3B.toInt())
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val dismissBtn = TextView(context).apply {
            text = dismissLabel
            setTextColor(0xFF1F2937.toInt())
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                cornerRadius = 10 * density
                setColor(0xFFE5E7EB.toInt())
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

        // --- 2x2 grid of action tiles ---------------------------------------
        val tiles = listOf(
            TileAction("🎤", tileLabelVoiceGuide(lang), COLOR_EMERALD) {
                collapsePanel()
                highlightView?.clearTranslations()
                serviceScope.launch { startVoiceGuidance() }
            },
            TileAction("👀", tileLabelExplain(lang), 0xFF0F766E.toInt()) {
                collapsePanel()
                highlightView?.clearTranslations()
                guidanceController.explainCurrentScreen()
            },
            TileAction("🌐", tileLabelTranslate(lang), 0xFF0369A1.toInt()) {
                collapsePanel()
                guidanceController.cancelActiveGuidanceOnly()
                serviceScope.launch { screenTranslator.translateCurrentScreen() }
            },
            TileAction("🔐", tileLabelVault(lang), 0xFF4F46E5.toInt()) {
                collapsePanel()
                onQuickPasswordAction(ElderAccessibilityService.instance?.currentForegroundPackage())
            }
        )

        fun addTileRow(first: TileAction, second: TileAction) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
            row.addView(actionTile(first, density))
            row.addView(actionTile(second, density))
            panel.addView(row)
        }

        addTileRow(tiles[0], tiles[1])
        panel.addView(spacing(8f, density))
        addTileRow(tiles[2], tiles[3])
        panel.addView(spacing(10f, density))

        // --- Compact bottom utility row --------------------------------------
        val clearLabel = when (lang) {
            AppLanguage.ZH -> "清除画面"
            AppLanguage.BM -> "Kosongkan"
            AppLanguage.EN -> "Clear Screen"
        }
        val closeLabel = when (lang) {
            AppLanguage.ZH -> "彻底关闭"
            AppLanguage.BM -> "Tutup Sepenuhnya"
            AppLanguage.EN -> "Close Bubble"
        }
        val utilityRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        utilityRow.addView(
            utilityPill(clearLabel, 0xFF4B5563.toInt(), density) {
                collapsePanel()
                clearOverlayAndStopGuidance()
            }
        )
        utilityRow.addView(
            utilityPill(closeLabel, 0xFFB91C1C.toInt(), density) {
                collapsePanel()
                FloatingOverlayService.stop(this@FloatingOverlayService)
            }
        )
        panel.addView(utilityRow)

        val panelWidth = min(
            (resources.displayMetrics.widthPixels * 0.62f).toInt(),
            (236 * density).toInt()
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

    private fun actionTile(spec: TileAction, density: Float): View {
        val context = this
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            elevation = 2 * density
            background = GradientDrawable().apply {
                cornerRadius = 14 * density
                setColor(spec.color)
            }
            layoutParams = LinearLayout.LayoutParams(0, (78 * density).toInt(), 1f).apply {
                marginStart = (3 * density).toInt()
                marginEnd = (3 * density).toInt()
            }
            val iconView = TextView(context).apply {
                text = spec.icon
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
                gravity = Gravity.CENTER
            }
            val labelView = TextView(context).apply {
                text = spec.label
                setTextColor(Color.WHITE)
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                gravity = Gravity.CENTER
                maxLines = 1
                isSingleLine = true
            }
            addView(
                iconView,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
            addView(
                labelView,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (2 * density).toInt() }
            )
            setOnClickListener { spec.action() }
        }
    }

    private fun utilityPill(label: String, bgColor: Int, density: Float, onClick: () -> Unit): View {
        val context = this
        return TextView(context).apply {
            text = label
            setTextColor(Color.WHITE)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            gravity = Gravity.CENTER
            maxLines = 1
            isSingleLine = true
            background = GradientDrawable().apply {
                cornerRadius = 18 * density
                setColor(bgColor)
            }
            layoutParams = LinearLayout.LayoutParams(0, (40 * density).toInt(), 1f).apply {
                marginStart = (3 * density).toInt()
                marginEnd = (3 * density).toInt()
            }
            setPadding((4 * density).toInt(), 0, (4 * density).toInt(), 0)
            setOnClickListener { onClick() }
        }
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

    private fun clampVertical(y: Int): Int {
        val density = resources.displayMetrics.density
        val minY = (60 * density).toInt()
        // Keep room for the expanded menu (bubble + 2x2 grid + utility row)
        // plus the nav bar, so tapping the bubble at the bottom edge never
        // clips the panel off-screen.
        val panelHeightPx = (330 * density).toInt()
        val navMargin = navigationBarHeightPx()
        val maxY = max(minY, realScreenHeightPx() - panelHeightPx - navMargin)
        return y.coerceIn(minY, maxY)
    }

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
        hideTopCard()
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

    private fun tileLabelVoiceGuide(lang: AppLanguage) = when (lang) {
        AppLanguage.ZH -> "语音教我"
        AppLanguage.BM -> "Pandu Suara"
        AppLanguage.EN -> "Voice Guide"
    }

    private fun tileLabelExplain(lang: AppLanguage) = when (lang) {
        AppLanguage.ZH -> "解释页面"
        AppLanguage.BM -> "Terangkan"
        AppLanguage.EN -> "Explain"
    }

    private fun tileLabelTranslate(lang: AppLanguage) = when (lang) {
        AppLanguage.ZH -> "翻译屏幕"
        AppLanguage.BM -> "Terjemah"
        AppLanguage.EN -> "Translate"
    }

    private fun tileLabelVault(lang: AppLanguage) = when (lang) {
        AppLanguage.ZH -> "存/查密码"
        AppLanguage.BM -> "Kata Laluan"
        AppLanguage.EN -> "Password"
    }

    private fun removeAllWindows() {
        topCardAnimator?.cancel()
        highlightView?.let { runCatching { windowManager.removeView(it) } }
        expandedPanel?.let { runCatching { windowManager.removeView(it) } }
        bubbleView?.let { runCatching { windowManager.removeView(it) } }
        topCardView?.let { runCatching { windowManager.removeView(it) } }
        highlightView = null
        expandedPanel = null
        bubbleView = null
        topCardView = null
        topCardContentView = null
        topCardDragHintView = null
        topCardHeaderCloseBtn = null
        topCardTextView = null
        topCardActionBar = null
        topCardReplayBtn = null
        topCardNextBtn = null
        topCardDoneBtn = null
        topCardCloseBtn = null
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
        (bubbleView as? TextView)?.let { renderBubble(it, bubbleState) }
        refreshTopCardLabels()
        if (topCardHasContent) updateTopCardButtonVisibility()
    }

    private data class TileAction(
        val icon: String,
        val label: String,
        val color: Int,
        val action: () -> Unit
    )
}
