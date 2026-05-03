package com.smartnav.detection

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View

/**
 * Custom transparent View that sits on top of the CameraX PreviewView and
 * draws bounding boxes + labels on every camera frame.
 *
 * Critical:
 *   - We REPLACE the list every frame and call invalidate() — never accumulate
 *   - Drawing is fast (no allocation in onDraw)
 */
class BoundingBoxOverlay @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var results: List<DetectionResult> = emptyList()

    // Reusable Paints (allocating in onDraw causes jank)
    private val boxPaint = Paint().apply {
        style = Paint.Style.STROKE
        strokeWidth = 6f
        isAntiAlias = true
    }
    private val labelBgPaint = Paint().apply {
        style = Paint.Style.FILL
        isAntiAlias = true
    }
    private val labelTextPaint = Paint().apply {
        color = Color.WHITE
        textSize = 42f
        isFakeBoldText = true
        isAntiAlias = true
    }
    private val textBounds = android.graphics.Rect()
    private val labelBgRect = RectF()

    /** Called from CameraFragment after each detection batch. */
    fun setResults(detections: List<DetectionResult>) {
        results = detections
        invalidate()  // request a redraw — runs on UI thread automatically
    }

    /** Clears all boxes (e.g. when leaving the screen). */
    fun clear() {
        results = emptyList()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (results.isEmpty()) return

        for (det in results) {
            val color = when (det.riskLevel) {
                DetectionResult.RiskLevel.CLOSE  -> Color.rgb(255, 60, 60)   // red
                DetectionResult.RiskLevel.MEDIUM -> Color.rgb(255, 200, 0)   // yellow
                DetectionResult.RiskLevel.FAR    -> Color.rgb(60, 220, 90)   // green
            }
            boxPaint.color = color
            canvas.drawRect(det.box, boxPaint)

            // Label text: "Person 87%"
            val pct = (det.confidence * 100).toInt()
            val text = "${det.label.replaceFirstChar { it.uppercase() }} $pct%"
            labelTextPaint.getTextBounds(text, 0, text.length, textBounds)

            val padding = 12f
            val labelHeight = textBounds.height() + padding * 2
            val labelWidth  = textBounds.width()  + padding * 2

            // Position label just above the box (or below if too close to top)
            val labelTop = if (det.box.top - labelHeight > 0) det.box.top - labelHeight
                           else det.box.top
            labelBgRect.set(
                det.box.left,
                labelTop,
                det.box.left + labelWidth,
                labelTop + labelHeight
            )
            labelBgPaint.color = color
            canvas.drawRect(labelBgRect, labelBgPaint)

            canvas.drawText(
                text,
                labelBgRect.left + padding,
                labelBgRect.bottom - padding,
                labelTextPaint
            )
        }
    }
}
