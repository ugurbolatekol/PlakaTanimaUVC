package com.plakatanima.uvc

import android.content.Context
import android.graphics.*
import android.util.AttributeSet
import android.view.View

class PlateOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    data class TrackedOverlayBox(
        val rect: RectF,
        val label: String,
        val color: Int,
        val isCritical: Boolean = false
    )

    private var activeBoxes: List<TrackedOverlayBox> = emptyList()
    private var showPedestrianZone = false
    private var pedestrianWarning = false

    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 5f
    }

    private val labelBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 26f
        typeface = Typeface.DEFAULT_BOLD
    }

    private val zonePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4f
        pathEffect = DashPathEffect(floatArrayOf(18f, 12f), 0f)
    }

    fun updateBoxes(boxes: List<TrackedOverlayBox>) {
        activeBoxes = boxes
        invalidate()
    }

    fun updateDetection(
        rect: RectF?,
        label: String?,
        isWatchlisted: Boolean,
        color: Int = if (isWatchlisted) Color.parseColor("#FF1744") else Color.parseColor("#00E676")
    ) {
        activeBoxes = if (rect != null && !label.isNullOrBlank()) {
            listOf(TrackedOverlayBox(rect, label, color, isWatchlisted))
        } else {
            emptyList()
        }
        invalidate()
    }

    fun updatePedestrianZone(visible: Boolean, warning: Boolean) {
        showPedestrianZone = visible
        pedestrianWarning = warning
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        if (showPedestrianZone) {
            val left = width * 0.12f
            val right = width * 0.88f
            val top = height * 0.25f
            val bottom = height * 0.90f
            zonePaint.color = if (pedestrianWarning) {
                Color.parseColor("#FFD600")
            } else {
                Color.parseColor("#40FFFFFF")
            }
            canvas.drawRect(left, top, right, bottom, zonePaint)
        }

        for (item in activeBoxes) {
            boxPaint.color = item.color
            boxPaint.strokeWidth = if (item.isCritical) 7f else 5f
            canvas.drawRoundRect(item.rect, 10f, 10f, boxPaint)

            val textWidth = textPaint.measureText(item.label)
            val padH = 14f
            val tagHeight = 38f
            val tagLeft = item.rect.left.coerceIn(8f, (width - textWidth - padH * 2 - 8f).coerceAtLeast(8f))
            val tagTop = if (item.rect.top - tagHeight - 6f > 8f) {
                item.rect.top - tagHeight - 6f
            } else {
                item.rect.bottom + 6f
            }
            val tagRect = RectF(
                tagLeft,
                tagTop,
                (tagLeft + textWidth + padH * 2).coerceAtMost(width - 8f),
                tagTop + tagHeight
            )

            labelBgPaint.color = Color.argb(220, 15, 23, 30)
            canvas.drawRoundRect(tagRect, 8f, 8f, labelBgPaint)

            val borderTagPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 2.5f
                color = item.color
            }
            canvas.drawRoundRect(tagRect, 8f, 8f, borderTagPaint)

            canvas.drawText(
                item.label,
                tagRect.left + padH,
                tagRect.bottom - 11f,
                textPaint
            )
        }
    }
}
