package com.plakatanima.uvc

import android.content.Context
import android.graphics.*
import android.util.AttributeSet
import android.view.View

class PlateOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var plateRect: RectF? = null
    private var plateLabel: String? = null
    private var isWatchlistAlert = false
    private var isPedestrianAlert = false
    private var isLowSpeedMode = false

    private val roiPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#6600E5FF")
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }

    private val pedZonePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#55FFD54F")
        style = Paint.Style.STROKE
        strokeWidth = 3f
        pathEffect = DashPathEffect(floatArrayOf(16f, 10f), 0f)
    }

    private val pedAlertPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#CCFF3D00")
        style = Paint.Style.STROKE
        strokeWidth = 6f
    }

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#6600E5FF")
        style = Paint.Style.STROKE
        strokeWidth = 14f
        maskFilter = BlurMaskFilter(12f, BlurMaskFilter.Blur.NORMAL)
    }

    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#00E5FF")
        style = Paint.Style.STROKE
        strokeWidth = 5f
    }

    private val textBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#CC061626")
        style = Paint.Style.FILL
    }

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 32f
        typeface = Typeface.DEFAULT_BOLD
    }

    fun updateDetection(rect: RectF?, label: String?, watchlist: Boolean = false) {
        plateRect = rect
        plateLabel = label
        isWatchlistAlert = watchlist
        postInvalidate()
    }

    fun updatePedestrianZone(lowSpeed: Boolean, alert: Boolean) {
        isLowSpeedMode = lowSpeed
        isPedestrianAlert = alert
        postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        // 1. AkÄ±llÄ± Plaka Tarama AlanÄ± KÃ¶ÅŸe Ã‡izgileri (Merkez ÅŸerit %18-%82, %25-%82)
        val l = w * 0.18f
        val t = h * 0.25f
        val r = w * 0.82f
        val b = h * 0.82f
        val corner = 34f
        // Sol Ã¼st
        canvas.drawLine(l, t, l + corner, t, roiPaint)
        canvas.drawLine(l, t, l, t + corner, roiPaint)
        // SaÄŸ Ã¼st
        canvas.drawLine(r, t, r - corner, t, roiPaint)
        canvas.drawLine(r, t, r, t + corner, roiPaint)
        // Sol alt
        canvas.drawLine(l, b, l + corner, b, roiPaint)
        canvas.drawLine(l, b, l, b - corner, roiPaint)
        // SaÄŸ alt
        canvas.drawLine(r, b, r - corner, b, roiPaint)
        canvas.drawLine(r, b, r, b - corner, roiPaint)

        // 2. DÃ¼ÅŸÃ¼k HÄ±zda Yaya / Hareket AlgÄ±lama BÃ¶lgesi
        if (isLowSpeedMode) {
            val pedRect = RectF(w * 0.22f, h * 0.56f, w * 0.78f, h * 0.90f)
            canvas.drawRoundRect(pedRect, 14f, 14f, if (isPedestrianAlert) pedAlertPaint else pedZonePaint)
        }

        // 3. Tespit Edilen Plaka Ã‡erÃ§evesi
        val rect = plateRect ?: return
        val accentColor = if (isWatchlistAlert) Color.parseColor("#FF1744") else Color.parseColor("#00E5FF")
        boxPaint.color = accentColor
        glowPaint.color = if (isWatchlistAlert) Color.parseColor("#88FF1744") else Color.parseColor("#6600E5FF")

        canvas.drawRoundRect(rect, 10f, 10f, glowPaint)
        canvas.drawRoundRect(rect, 10f, 10f, boxPaint)

        val label = plateLabel ?: return
        val textWidth = textPaint.measureText(label)
        val bgRect = RectF(
            rect.left,
            (rect.top - 48f).coerceAtLeast(10f),
            rect.left + textWidth + 24f,
            (rect.top - 6f).coerceAtLeast(52f)
        )
        canvas.drawRoundRect(bgRect, 8f, 8f, textBgPaint)
        canvas.drawText(label, bgRect.left + 12f, bgRect.bottom - 10f, textPaint)
    }
}