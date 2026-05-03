package com.smartnav.detection

import android.graphics.RectF

/**
 * Holds one detected object's data.
 *
 * @param label       Human-readable class name (e.g. "person")
 * @param confidence  Model confidence 0.0 .. 1.0
 * @param box         Bounding box in *preview-view* pixel coordinates (already scaled)
 * @param riskLevel   Computed risk based on box size relative to frame
 */
data class DetectionResult(
    val label: String,
    val confidence: Float,
    val box: RectF,
    val riskLevel: RiskLevel
) {
    enum class RiskLevel { CLOSE, MEDIUM, FAR }

    /** Position of box center on screen — used by VoiceManager for "left/ahead/right" speech. */
    fun horizontalPosition(viewWidth: Int): Position {
        val cx = box.centerX()
        val third = viewWidth / 3f
        return when {
            cx < third       -> Position.LEFT
            cx < third * 2f  -> Position.CENTER
            else             -> Position.RIGHT
        }
    }

    enum class Position { LEFT, CENTER, RIGHT }
}
