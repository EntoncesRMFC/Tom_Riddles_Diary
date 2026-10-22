package com.notebook.parchmentai.model

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

data class TimedPoint(
    val x: Float,
    val y: Float,
    val timestamp: Long = System.currentTimeMillis(),
    val pressure: Float = 0.5f
)

data class CalligraphySegment(
    val path: Path,
    val strokeWidth: Float
)

/**
 * 支持花体斜尖钢笔 (Chisel Nib Fountain Pen) 动态笔锋与距离降采样的高性能笔迹模型
 */
class Stroke(
    val color: Color = Color(0xFF1F1610),
    val baseWidth: Float = 7.5f
) {
    val points = mutableListOf<TimedPoint>()
    val corePath = Path()
    val segments = mutableListOf<CalligraphySegment>()

    private val nibAngleRad = 0.61f
    private var lastWidth = baseWidth * 0.7f

    fun addPoint(x: Float, y: Float, pressure: Float = 0.5f): Boolean {
        val now = System.currentTimeMillis()
        if (points.isNotEmpty()) {
            val prev = points.last()
            val dist = hypot(x - prev.x, y - prev.y)
            if (dist < 2.2f) return false
        }

        val pt = TimedPoint(x, y, now, pressure)
        points.add(pt)

        when (points.size) {
            1 -> {
                corePath.moveTo(x, y)
                lastWidth = baseWidth * 0.65f
            }
            2 -> {
                val p0 = points[0]
                val midX = (p0.x + x) / 2f
                val midY = (p0.y + y) / 2f
                corePath.quadraticBezierTo(p0.x, p0.y, midX, midY)

                val segPath = Path().apply {
                    moveTo(p0.x, p0.y)
                    lineTo(midX, midY)
                }
                segments.add(CalligraphySegment(segPath, lastWidth))
            }
            else -> {
                val pPrev = points[points.size - 2]
                val pPrePrev = points[points.size - 3]
                val prevMidX = (pPrePrev.x + pPrev.x) / 2f
                val prevMidY = (pPrePrev.y + pPrev.y) / 2f
                val midX = (pPrev.x + x) / 2f
                val midY = (pPrev.y + y) / 2f

                corePath.quadraticBezierTo(pPrev.x, pPrev.y, midX, midY)

                val dx = x - pPrev.x
                val dy = y - pPrev.y
                val dist = hypot(dx, dy)
                val dt = max(1L, pt.timestamp - pPrev.timestamp).toFloat()
                val velocity = dist / dt

                val strokeAngle = atan2(dy, dx)
                val angleFactor = 0.38f + 0.62f * abs(sin(strokeAngle - nibAngleRad))
                val speedFactor = (1.18f - min(velocity * 0.22f, 0.58f)).coerceIn(0.55f, 1.2f)

                val targetWidth = baseWidth * angleFactor * speedFactor
                val smoothWidth = lastWidth * 0.55f + targetWidth * 0.45f
                lastWidth = smoothWidth

                val segPath = Path().apply {
                    moveTo(prevMidX, prevMidY)
                    quadraticBezierTo(pPrev.x, pPrev.y, midX, midY)
                }
                segments.add(CalligraphySegment(segPath, smoothWidth))
            }
        }
        return true
    }
}

fun List<Stroke>.calculateBoundingBox(): Rect? {
    if (isEmpty()) return null
    var minX = Float.MAX_VALUE
    var minY = Float.MAX_VALUE
    var maxX = Float.MIN_VALUE
    var maxY = Float.MIN_VALUE

    var hasPoints = false
    for (stroke in this) {
        for ((px, py) in stroke.points) {
            hasPoints = true
            if (px < minX) minX = px
            if (py < minY) minY = py
            if (px > maxX) maxX = px
            if (py > maxY) maxY = py
        }
    }
    if (!hasPoints) return null
    return Rect(minX, minY, maxX, maxY)
}
