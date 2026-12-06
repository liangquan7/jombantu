package com.jombantu.app.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextPaint
import android.util.TypedValue
import android.view.View
import android.view.animation.LinearInterpolator
import com.jombantu.app.model.TranslatedItem
import kotlin.math.max
import kotlin.math.min

enum class BannerKind {
    NONE,
    INSTRUCTION,
    PRIVACY,
    SCAM
}

/**
 * Pure-View full-screen canvas (Window 1) that draws the pulsing red guidance box,
 * the directional arrow, the short tap label pill and semi-transparent translation
 * capsules. It is attached with FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE, so every
 * tap passes straight through to the underlying app — the senior can tap the
 * flashing box itself. Interactive banners live in the service's separate
 * touchable top-card window, NOT here.
 */
class PassthroughHighlightView(context: Context) : View(context) {

    data class Highlight(
        val targetRect: Rect,
        val shortLabel: String
    )

    private val density = resources.displayMetrics.density

    // Dynamic so rotation never misplaces boxes/badges: prefer the view's own
    // laid-out size, falling back to display metrics before first layout.
    private val screenW: Int
        get() = if (width > 0) width else resources.displayMetrics.widthPixels
    private val screenH: Int
        get() = if (height > 0) height else resources.displayMetrics.heightPixels

    // --- Guidance highlight -------------------------------------------------
    private var highlight: Highlight? = null

    // --- Translation badges -------------------------------------------------
    private val translationBadges = mutableListOf<TranslatedItem>()

    // --- Pulse animation ----------------------------------------------------
    private val pulseAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 900
        repeatCount = ValueAnimator.INFINITE
        repeatMode = ValueAnimator.REVERSE
        interpolator = LinearInterpolator()
        addUpdateListener { animator ->
            pulsePhase = animator.animatedValue as Float
            if (windowVisibility != GONE) invalidate()
        }
    }
    private var pulsePhase = 0f
    @Volatile private var pulseRunning = false

    // --- Paints ----------------------------------------------------------------
    private val boxStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4f * density
        color = Color.parseColor("#FFFF1744")
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 10f * density
        color = Color.parseColor("#55FF1744")
    }
    private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#FFFF1744")
    }
    private val labelBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#EEB71C1C")
    }
    private val translationBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        // Slightly darker translucent teal fill so white text stays crisp.
        color = Color.parseColor("#EB0B4F4A")
    }
    private val translationBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.2f * density
        color = 0x66FFFFFF
    }
    private val labelPaint = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        // TextPaint has its own public `density` field which shadows the view's
        // density inside this apply block, making `16f * density` ~4x too small
        // on QHD+ screens. Convert via sp so text scales correctly, then pin
        // TextPaint.density explicitly for measureText consistency.
        textSize = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP, 15f, resources.displayMetrics
        )
        density = this@PassthroughHighlightView.density
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val translationPaint = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        // Same density-shadowing fix as labelPaint above.
        textSize = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP, 13.5f, resources.displayMetrics
        )
        density = this@PassthroughHighlightView.density
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    private val tempRectF = RectF()
    // Reused across frames so the 60fps pulse animation never allocates Paths.
    private val arrowPath = android.graphics.Path()

    // Window origin on screen: the overlay window may not start at (0,0) on
    // notched/cutout or split-screen displays, so every screen-coordinate rect
    // must be offset by this before drawing.
    private val windowLoc = IntArray(2)

    init {
        // Keep the full-screen overlay GONE whenever nothing is being drawn so
        // WindowManager drops its surface and security-sensitive screens with
        // filterTouchesWhenObscured (Google Account, System Settings, Permission
        // & Autofill dialogs) NEVER receive obscured-touch drops while idle.
        visibility = GONE
    }

    // --------------------------------------------------------------------------
    // Public API (called from the service on the main thread)
    // --------------------------------------------------------------------------

    fun showHighlight(targetRect: Rect, shortLabel: String) {
        highlight = Highlight(targetRect, shortLabel)
        visibility = VISIBLE
        startPulseIfNeeded()
        invalidate()
    }

    fun showTranslations(items: List<TranslatedItem>) {
        translationBadges.clear()
        translationBadges.addAll(items)
        visibility = if (hasAnyContent) VISIBLE else GONE
        invalidate()
    }

    fun clearHighlight() {
        highlight = null
        stopPulseIfNeeded()
        visibility = if (hasAnyContent) VISIBLE else GONE
        invalidate()
    }

    fun clearTranslations() {
        translationBadges.clear()
        visibility = if (hasAnyContent) VISIBLE else GONE
        invalidate()
    }

    val hasAnyContent: Boolean
        get() = highlight != null || translationBadges.isNotEmpty()

    // --------------------------------------------------------------------------
    // Drawing
    // --------------------------------------------------------------------------

    override fun onDetachedFromWindow() {
        pulseAnimator.cancel()
        super.onDetachedFromWindow()
    }

    private fun startPulseIfNeeded() {
        if (!pulseRunning) {
            pulseRunning = true
            pulseAnimator.start()
        }
    }

    private fun stopPulseIfNeeded() {
        if (pulseRunning) {
            pulseRunning = false
            pulseAnimator.cancel()
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        // Screen-coordinate rects (from the accessibility tree) must be shifted
        // by the overlay window's own origin so boxes stay pixel-aligned on
        // notched/cutout and split-screen displays.
        getLocationOnScreen(windowLoc)
        val offX = -windowLoc[0]
        val offY = -windowLoc[1]

        // Translation capsules (with vertical collision avoidance so adjacent
        // capsules never stack on top of each other).
        val placedRects = mutableListOf<RectF>()
        translationBadges.forEach { item ->
            drawTranslationBadge(canvas, item, placedRects, offX, offY)
        }

        // Pulsing guidance box + label + arrow.
        highlight?.let { h ->
            drawPulsingBox(canvas, h, offX, offY)
        }
    }

    private fun drawPulsingBox(canvas: Canvas, h: Highlight, offX: Int, offY: Int) {
        val box = Rect(h.targetRect)
        box.offset(offX, offY)
        // Slight outward padding so the stroke rings the button nicely.
        box.inset(-(4f * density).toInt(), -(4f * density).toInt())
        clampToScreen(box)

        val phase = pulsePhase
        glowPaint.alpha = (40 + 70 * (1 - phase)).toInt()
        boxStrokePaint.strokeWidth = (3f + 3f * phase) * density

        tempRectF.set(box)
        canvas.drawRoundRect(tempRectF, 12f * density, 12f * density, glowPaint)
        canvas.drawRoundRect(tempRectF, 12f * density, 12f * density, boxStrokePaint)

        // Directional arrow pointing into the box from the label side.
        drawArrowInto(canvas, box)

        // Label pill placed above the box (or below if there is no room).
        // An empty label draws no pill at all instead of a blank capsule.
        val label = h.shortLabel.trim()
        if (label.isNotEmpty()) {
            val textW = measureTextWidth(label, labelPaint)
            val pillW = textW + 2 * 14f * density
            val pillH = labelPaint.textSize + 2 * 8f * density
            val pillLeft = clamp(
                box.centerX() - pillW / 2f,
                8f * density,
                screenW - pillW - 8f * density
            )
            var pillTop = box.top - pillH - 14f * density
            var arrowDown = true
            if (pillTop < statusBarHeight() + 8f * density) {
                pillTop = min(box.bottom + 14f * density, screenH - pillH - 8f * density)
                arrowDown = false
            }
            tempRectF.set(pillLeft, pillTop, pillLeft + pillW, pillTop + pillH)
            canvas.drawRoundRect(tempRectF, pillH / 2f, pillH / 2f, labelBgPaint)
            canvas.drawText(
                label,
                pillLeft + 14f * density,
                pillTop + 8f * density + labelPaint.textSize * 0.85f,
                labelPaint
            )
            drawArrow(canvas, box, pillLeft + pillW / 2f, arrowDown)
        }
    }

    private fun drawArrowInto(canvas: Canvas, box: Rect) {
        // Small triangle at the left edge pointing right into the box.
        val cy = box.exactCenterY()
        val x0 = box.left - 6f * density
        val size = 7f * density
        arrowPath.reset()
        arrowPath.moveTo(x0 - size, cy - size)
        arrowPath.lineTo(x0 - size, cy + size)
        arrowPath.lineTo(x0 + size * 0.4f, cy)
        arrowPath.close()
        canvas.drawPath(arrowPath, arrowPaint)
    }

    private fun drawArrow(canvas: Canvas, box: Rect, pillCenterX: Float, arrowDown: Boolean) {
        val size = 6f * density
        val y = if (arrowDown) box.top - 6f * density else box.bottom + 6f * density
        arrowPath.reset()
        if (arrowDown) {
            arrowPath.moveTo(pillCenterX - size, y - size)
            arrowPath.lineTo(pillCenterX + size, y - size)
            arrowPath.lineTo(pillCenterX, y + size * 0.6f)
        } else {
            arrowPath.moveTo(pillCenterX - size, y + size)
            arrowPath.lineTo(pillCenterX + size, y + size)
            arrowPath.lineTo(pillCenterX, y - size * 0.6f)
        }
        arrowPath.close()
        canvas.drawPath(arrowPath, arrowPaint)
    }

    private fun drawTranslationBadge(
        canvas: Canvas,
        item: TranslatedItem,
        placedRects: MutableList<RectF>,
        offX: Int,
        offY: Int
    ) {
        if (item.translatedText.isBlank()) return
        if (item.translatedText == item.originalText) return

        val nodeLeft = item.bounds.left + offX
        val nodeBottom = item.bounds.bottom + offY
        val nodeTop = item.bounds.top + offY

        val singleLineMax = screenW * 0.78f
        var lines = wrapText(item.translatedText, translationPaint, singleLineMax)
        // Cap on-screen badges to 2 wrapped lines; the full text always lives
        // in the scrollable Top/Bottom Card, so a crowded badge can elide.
        if (lines.size > 2) {
            lines = lines.take(2).toMutableList()
            var second = lines[1]
            while (second.isNotEmpty() &&
                measureTextWidth(second + "…", translationPaint) > singleLineMax
            ) {
                second = second.dropLast(1).trimEnd()
            }
            lines[1] = second + "…"
        }
        val lineHeight = translationPaint.textSize * 1.25f
        val textW = lines.maxOf { measureTextWidth(it, translationPaint) }
        val badgeW = textW + 2 * 12f * density
        val badgeH = lines.size * lineHeight + 2 * 7f * density

        // Prefer placing the badge just below the node; clamp on-screen and
        // collision-shift downwards if it overlaps the node itself.
        val left = clamp(
            nodeLeft.toFloat(),
            6f * density,
            screenW - badgeW - 6f * density
        )
        var top = nodeBottom + 4f * density
        if (top + badgeH > screenH - 8f * density) {
            top = max(statusBarHeight() + 4f * density, nodeTop - badgeH - 4f * density)
        }
        if (top < 0) top = 4f * density

        // Simple vertical collision avoidance against badges already drawn:
        // shift downward; if that would run off the bottom edge, shift upward
        // above the colliding badge instead. Bounded so a dense screen can
        // never spin the loop forever.
        val candidate = RectF()
        var attempts = 0
        while (attempts < placedRects.size + 1) {
            attempts++
            candidate.set(left, top, left + badgeW, top + badgeH)
            val colliding = placedRects.filter { RectF.intersects(it, candidate) }
            if (colliding.isEmpty()) break
            val nearBottom = top + badgeH > screenH - 8f * density
            if (!nearBottom) {
                top = colliding.maxOf { it.bottom } + 4f * density
            } else {
                top = colliding.minOf { it.top } - badgeH - 4f * density
                if (top < statusBarHeight() + 4f * density) {
                    top = placedRects.maxOf { it.bottom } + 4f * density
                }
            }
            if (top + badgeH > screenH - 4f * density) break
        }

        candidate.set(left, top, left + badgeW, top + badgeH)
        val overlapsAnother = placedRects.any { RectF.intersects(it, candidate) }
        val offScreen = top < statusBarHeight() + 4f * density ||
            top + badgeH > screenH - 8f * density
        // A crowded badge is skipped entirely rather than stacked on top of
        // another badge — the full translation remains in the scrollable card.
        if (overlapsAnother || offScreen) return

        // Fixed 10dp corner radius keeps multi-line badges rectangular instead
        // of the awkward ovals a badgeH/2 capsule produced.
        val cornerRadius = 10f * density
        tempRectF.set(left, top, left + badgeW, top + badgeH)
        canvas.drawRoundRect(tempRectF, cornerRadius, cornerRadius, translationBgPaint)
        canvas.drawRoundRect(tempRectF, cornerRadius, cornerRadius, translationBorderPaint)
        var textY = top + 7f * density + translationPaint.textSize
        val textX = left + 12f * density
        lines.forEach { line ->
            canvas.drawText(line, textX, textY, translationPaint)
            textY += lineHeight
        }
        placedRects.add(RectF(tempRectF))
    }

    // --------------------------------------------------------------------------
    // Text helpers
    // --------------------------------------------------------------------------

    private fun measureTextWidth(text: String, paint: TextPaint): Float {
        var width = 0f
        var start = 0
        // Manual newline handling so multi-line originals are measured correctly.
        while (start <= text.length) {
            val end = text.indexOf('\n', start).let { if (it < 0) text.length else it }
            width = max(width, paint.measureText(text, start, end))
            start = end + 1
        }
        return width
    }

    private fun wrapText(text: String, paint: TextPaint, maxWidth: Float): List<String> {
        val naturalLines = text.split('\n').filter { it.isNotBlank() }
        val result = mutableListOf<String>()
        naturalLines.forEach { natural ->
            if (measureTextWidth(natural, paint) <= maxWidth) {
                result.add(natural)
                return@forEach
            }
            val sb = StringBuilder()
            for (ch in natural) {
                val candidate = sb.toString() + ch
                if (measureTextWidth(candidate, paint) > maxWidth && sb.isNotEmpty()) {
                    result.add(sb.toString().trim())
                    sb.clear()
                    if (ch != ' ') sb.append(ch)
                } else {
                    sb.append(ch)
                }
            }
            if (sb.isNotEmpty()) result.add(sb.toString().trim())
        }
        return if (result.isEmpty()) listOf(text) else result
    }

    private fun clampToScreen(rect: Rect) {
        if (rect.left < 0) rect.left = 0
        if (rect.top < 0) rect.top = 0
        if (rect.right > screenW) rect.right = screenW
        if (rect.bottom > screenH) rect.bottom = screenH
    }

    private fun clamp(value: Float, min: Float, max: Float): Float =
        max(min(value, max), min)

    private fun statusBarHeight(): Float {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            val wm = context.getSystemService(android.content.Context.WINDOW_SERVICE)
                as? android.view.WindowManager
            if (wm != null) {
                val insets = wm.currentWindowMetrics.windowInsets
                    .getInsetsIgnoringVisibility(android.view.WindowInsets.Type.statusBars())
                if (insets.top > 0) return insets.top.toFloat()
            }
            return 24f * density
        }
        @android.annotation.SuppressLint("InternalInsetResource", "DiscouragedApi")
        val resId = resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (resId > 0) resources.getDimensionPixelSize(resId).toFloat() else 24f * density
    }
}
