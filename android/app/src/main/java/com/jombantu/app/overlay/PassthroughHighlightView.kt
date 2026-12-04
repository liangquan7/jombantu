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
 * the short tap label, translation badges and the top banner. It is attached with
 * FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE, so every tap passes straight through to
 * the underlying app — the senior can tap the flashing box itself.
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

    // --- Top banner -----------------------------------------------------------
    private var bannerKind = BannerKind.NONE
    private var bannerText: String = ""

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
        color = Color.parseColor("#EE064E3B")
    }
    private val labelPaint = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 16f * density
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val bannerBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#44000000")
    }

    private val tempRectF = RectF()

    // --------------------------------------------------------------------------
    // Public API (called from the service on the main thread)
    // --------------------------------------------------------------------------

    fun showHighlight(targetRect: Rect, shortLabel: String) {
        highlight = Highlight(targetRect, shortLabel)
        startPulseIfNeeded()
        invalidate()
    }

    fun showTranslations(items: List<TranslatedItem>) {
        translationBadges.clear()
        translationBadges.addAll(items)
        invalidate()
    }

    fun showBanner(kind: BannerKind, text: String) {
        bannerKind = kind
        bannerText = text
        if (kind != BannerKind.NONE) invalidate()
    }

    fun clearHighlight() {
        highlight = null
        stopPulseIfNeeded()
        invalidate()
    }

    fun clearTranslations() {
        translationBadges.clear()
        invalidate()
    }

    fun clearBanner() {
        bannerKind = BannerKind.NONE
        bannerText = ""
        invalidate()
    }

    fun clearAll() {
        clearHighlight()
        clearTranslations()
        clearBanner()
    }

    val hasAnyContent: Boolean
        get() = highlight != null || translationBadges.isNotEmpty() || bannerKind != BannerKind.NONE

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
        if (pulseRunning && translationBadges.isEmpty()) {
            pulseRunning = false
            pulseAnimator.cancel()
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        // Top banner (below status bar area so it is not clipped).
        if (bannerKind != BannerKind.NONE && bannerText.isNotBlank()) {
            drawBanner(canvas)
        }

        // Translation badges (with vertical collision avoidance so adjacent
        // badges never stack on top of each other).
        val placedRects = mutableListOf<RectF>()
        translationBadges.forEach { item ->
            drawTranslationBadge(canvas, item, placedRects)
        }

        // Pulsing guidance box + label + arrow.
        highlight?.let { h ->
            drawPulsingBox(canvas, h)
        }
    }

    private fun drawBanner(canvas: Canvas) {
        val top = statusBarHeight() + 4f * density
        val horizontalMargin = 16f * density
        val verticalPad = 12f * density
        val horizontalPad = 18f * density

        val singleLineMax = screenW - 2 * horizontalMargin - 2 * horizontalPad
        val lines = wrapText(bannerText, labelPaint, singleLineMax)
        val lineHeight = labelPaint.textSize * 1.3f
        val bannerHeight = lines.size * lineHeight + 2 * verticalPad
        val bannerWidth = min(
            (screenW - 2 * horizontalMargin).toFloat(),
            (lines.maxOf { measureTextWidth(it, labelPaint) } + 2 * horizontalPad).toFloat()
        )

        bannerBgPaint.color = when (bannerKind) {
            BannerKind.SCAM -> Color.parseColor("#EED50000")
            BannerKind.PRIVACY -> Color.parseColor("#EE1A237E")
            else -> Color.parseColor("#EE064E3B")
        }

        val left = (screenW - bannerWidth) / 2f
        tempRectF.set(left, top, left + bannerWidth, top + bannerHeight)
        canvas.drawRoundRect(tempRectF, 14f * density, 14f * density, bannerBgPaint)

        var textY = top + verticalPad + labelPaint.textSize
        val textX = left + horizontalPad
        lines.forEach { line ->
            canvas.drawText(line, textX, textY, labelPaint)
            textY += lineHeight
        }
    }

    private fun drawPulsingBox(canvas: Canvas, h: Highlight) {
        val box = Rect(h.targetRect)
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
        val label = h.shortLabel.ifBlank { " " }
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

    private fun drawArrowInto(canvas: Canvas, box: Rect) {
        // Small triangle at the left edge pointing right into the box.
        val cy = box.exactCenterY()
        val x0 = box.left - 6f * density
        val size = 7f * density
        val path = android.graphics.Path().apply {
            moveTo(x0 - size, cy - size)
            lineTo(x0 - size, cy + size)
            lineTo(x0 + size * 0.4f, cy)
            close()
        }
        canvas.drawPath(path, arrowPaint)
    }

    private fun drawArrow(canvas: Canvas, box: Rect, pillCenterX: Float, arrowDown: Boolean) {
        val size = 6f * density
        val y = if (arrowDown) box.top - 6f * density else box.bottom + 6f * density
        val path = android.graphics.Path().apply {
            if (arrowDown) {
                moveTo(pillCenterX - size, y - size)
                lineTo(pillCenterX + size, y - size)
                lineTo(pillCenterX, y + size * 0.6f)
            } else {
                moveTo(pillCenterX - size, y + size)
                lineTo(pillCenterX + size, y + size)
                lineTo(pillCenterX, y - size * 0.6f)
            }
            close()
        }
        canvas.drawPath(path, arrowPaint)
    }

    private fun drawTranslationBadge(
        canvas: Canvas,
        item: TranslatedItem,
        placedRects: MutableList<RectF>
    ) {
        if (item.translatedText.isBlank()) return
        if (item.translatedText == item.originalText) return

        val singleLineMax = screenW * 0.7f
        val lines = wrapText(item.translatedText, labelPaint, singleLineMax)
        val lineHeight = labelPaint.textSize * 1.25f
        val textW = lines.maxOf { measureTextWidth(it, labelPaint) }
        val badgeW = textW + 2 * 10f * density
        val badgeH = lines.size * lineHeight + 2 * 6f * density

        // Prefer placing the badge just below the node; clamp on-screen and
        // collision-shift downwards if it overlaps the node itself.
        val left = clamp(
            item.bounds.left.toFloat(),
            6f * density,
            screenW - badgeW - 6f * density
        )
        var top = item.bounds.bottom + 4f * density
        if (top + badgeH > screenH - 8f * density) {
            top = max(statusBarHeight() + 4f * density, item.bounds.top - badgeH - 4f * density)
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

        // Dim scrim behind the original text so the translation reads clearly.
        val scrim = Rect(item.bounds)
        if (scrim.width() > 0 && scrim.height() > 0) {
            tempRectF.set(scrim)
            canvas.drawRoundRect(tempRectF, 6f * density, 6f * density, scrimPaint)
        }

        tempRectF.set(left, top, left + badgeW, top + badgeH)
        canvas.drawRoundRect(tempRectF, 10f * density, 10f * density, translationBgPaint)
        var textY = top + 6f * density + labelPaint.textSize
        val textX = left + 10f * density
        lines.forEach { line ->
            canvas.drawText(line, textX, textY, labelPaint)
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
        val resId = resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (resId > 0) resources.getDimensionPixelSize(resId).toFloat() else 24f * density
    }
}
