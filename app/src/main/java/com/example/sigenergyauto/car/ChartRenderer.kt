package com.example.sigenergyauto.car

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import com.example.sigenergyauto.data.ChartPoint
import com.example.sigenergyauto.data.DailyMetricChart
import com.example.sigenergyauto.data.MetricType
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max

/**
 * Renders a high-contrast dark-mode line/area chart bitmap sized for Android Auto PaneTemplate.
 */
object ChartRenderer {

    // PaneTemplate recommends images within a 480 × 480 dp box. A square image uses
    // the available height better than the old landscape bitmap in the car's right column.
    private const val WIDTH = 480
    private const val HEIGHT = 480

    fun render(chart: DailyMetricChart): Bitmap {
        val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        // Background card
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#111622")
            style = Paint.Style.FILL
        }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#2A354D")
            style = Paint.Style.STROKE
            strokeWidth = 2f
        }
        val cardRect = RectF(2f, 2f, WIDTH - 2f, HEIGHT - 2f)
        canvas.drawRoundRect(cardRect, 18f, 18f, bgPaint)
        canvas.drawRoundRect(cardRect, 18f, 18f, borderPaint)

        val leftPad = 68f
        val rightPad = 12f
        // Single-series titles are already in the PaneTemplate header, so use that
        // space for the plot. The grid chart keeps a small top legend.
        val topPad = if (chart.isBidirectionalGrid) 48f else 24f
        val bottomPad = 42f
        val plotLeft = leftPad
        val plotRight = WIDTH - rightPad
        val plotTop = topPad
        val plotBottom = HEIGHT - bottomPad
        val plotWidth = plotRight - plotLeft
        val plotHeight = plotBottom - plotTop

        val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#263044")
            strokeWidth = 2f
            pathEffect = DashPathEffect(floatArrayOf(7f, 6f), 0f)
        }
        val zeroLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#4B5B7A")
            strokeWidth = 2.8f
        }
        val axisLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#D0D9E5")
            textSize = 24f
        }

        if (chart.isBidirectionalGrid) {
            drawBidirectionalGrid(
                canvas, chart,
                plotLeft, plotTop, plotRight, plotBottom, plotWidth, plotHeight,
                gridPaint, zeroLinePaint, axisLabelPaint
            )
        } else {
            drawSingleSeries(
                canvas, chart,
                plotLeft, plotTop, plotRight, plotBottom, plotWidth, plotHeight,
                gridPaint, zeroLinePaint, axisLabelPaint
            )
        }

        val timeSource = chart.primaryPoints.ifEmpty { chart.secondaryPoints }
        drawXAxisLabels(canvas, timeSource, plotLeft, plotRight, HEIGHT - 12f, axisLabelPaint)

        return bitmap
    }

    private fun drawSingleSeries(
        canvas: Canvas,
        chart: DailyMetricChart,
        plotLeft: Float,
        plotTop: Float,
        plotRight: Float,
        plotBottom: Float,
        plotWidth: Float,
        plotHeight: Float,
        gridPaint: Paint,
        zeroLinePaint: Paint,
        axisLabelPaint: Paint
    ) {
        val points = chart.primaryPoints
        if (points.isEmpty()) return

        val rawMin = points.minOf { it.value }
        val rawMax = points.maxOf { it.value }
        val minVal = when (chart.metric) {
            MetricType.BATTERY -> 0.0
            else -> if (rawMin < 0.0) -niceMax(abs(rawMin)) else 0.0
        }
        val maxVal = when (chart.metric) {
            MetricType.BATTERY -> 100.0
            else -> niceMax(max(rawMax, 0.0))
        }
        val span = (maxVal - minVal).coerceAtLeast(0.01)
        val zeroY = plotBottom - (((0.0 - minVal) / span).toFloat() * plotHeight)

        // Horizontal gridlines, including a highlighted zero line when the series goes negative.
        val steps = if (minVal < 0.0) 4 else 2
        for (i in 0..steps) {
            val frac = i / steps.toFloat()
            val y = plotBottom - frac * plotHeight
            val labelVal = minVal + span * frac
            val isZero = abs(labelVal) < span / 1000.0
            canvas.drawLine(plotLeft, y, plotRight, y, if (isZero) zeroLinePaint else gridPaint)
            val label = if (chart.metric == MetricType.BATTERY) {
                "${labelVal.roundToIntOrZero()}%"
            } else {
                formatAxisNumber(labelVal)
            }
            canvas.drawText(label, 12f, y + 5f, axisLabelPaint)
        }

        val lineColor = when (chart.metric) {
            MetricType.SOLAR -> Color.parseColor("#FFC107")
            MetricType.BATTERY -> Color.parseColor("#4CAF50")
            MetricType.LOAD -> Color.parseColor("#29B6F6")
            MetricType.GRID -> Color.parseColor("#4CAF50")
        }
        val fillColor = Color.argb(65, Color.red(lineColor), Color.green(lineColor), Color.blue(lineColor))

        drawSeriesPath(canvas, points, minVal, maxVal, plotLeft, plotWidth, plotBottom, plotHeight, zeroY, lineColor, fillColor)
    }

    private fun drawBidirectionalGrid(
        canvas: Canvas,
        chart: DailyMetricChart,
        plotLeft: Float,
        plotTop: Float,
        plotRight: Float,
        plotBottom: Float,
        plotWidth: Float,
        plotHeight: Float,
        gridPaint: Paint,
        zeroLinePaint: Paint,
        axisLabelPaint: Paint
    ) {
        val exportPts = chart.primaryPoints
        val importPts = chart.secondaryPoints

        val maxExport = exportPts.maxOfOrNull { abs(it.value) } ?: 0.0
        val maxImport = importPts.maxOfOrNull { abs(it.value) } ?: 0.0
        val symmetricMax = niceMax(max(maxExport, maxImport))

        val midY = plotTop + plotHeight / 2f
        canvas.drawLine(plotLeft, plotTop, plotRight, plotTop, gridPaint)
        canvas.drawLine(plotLeft, midY, plotRight, midY, zeroLinePaint)
        canvas.drawLine(plotLeft, plotBottom, plotRight, plotBottom, gridPaint)

        canvas.drawText("+${formatAxisNumber(symmetricMax)}", 8f, plotTop + 5f, axisLabelPaint)
        canvas.drawText("0", 12f, midY + 5f, axisLabelPaint)
        canvas.drawText("-${formatAxisNumber(symmetricMax)}", 8f, plotBottom + 5f, axisLabelPaint)

        // Top-right legend: Export (green) / Import (orange)
        val exportColor = Color.parseColor("#4CAF50")
        val importColor = Color.parseColor("#FF5722")
        val legendPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 21f; isFakeBoldText = true }
        legendPaint.color = exportColor
        canvas.drawText("● Export", plotRight - 196f, 27f, legendPaint)
        legendPaint.color = importColor
        canvas.drawText("● Import", plotRight - 91f, 27f, legendPaint)

        if (exportPts.isNotEmpty()) {
            val positive = exportPts.map { ChartPoint(it.timeLabel, abs(it.value)) }
            drawSeriesPath(
                canvas, positive, -symmetricMax, symmetricMax,
                plotLeft, plotWidth, plotBottom, plotHeight, midY,
                exportColor, Color.argb(70, 76, 175, 80)
            )
        }
        if (importPts.isNotEmpty()) {
            val negative = importPts.map { ChartPoint(it.timeLabel, -abs(it.value)) }
            drawSeriesPath(
                canvas, negative, -symmetricMax, symmetricMax,
                plotLeft, plotWidth, plotBottom, plotHeight, midY,
                importColor, Color.argb(70, 255, 87, 34)
            )
        }
    }

    private fun drawSeriesPath(
        canvas: Canvas,
        points: List<ChartPoint>,
        minVal: Double,
        maxVal: Double,
        plotLeft: Float,
        plotWidth: Float,
        plotBottom: Float,
        plotHeight: Float,
        baselineY: Float,
        lineColor: Int,
        fillColor: Int
    ) {
        if (points.isEmpty()) return
        val span = (maxVal - minVal).coerceAtLeast(0.01)

        val linePath = Path()
        val fillPath = Path()
        val n = points.size

        points.forEachIndexed { idx, pt ->
            val x = if (n == 1) plotLeft + plotWidth / 2f else plotLeft + (idx.toFloat() / (n - 1)) * plotWidth
            val clamped = pt.value.coerceIn(minVal, maxVal)
            val norm = ((clamped - minVal) / span).toFloat()
            val y = plotBottom - norm * plotHeight
            if (idx == 0) {
                linePath.moveTo(x, y)
                fillPath.moveTo(x, baselineY)
                fillPath.lineTo(x, y)
            } else {
                linePath.lineTo(x, y)
                fillPath.lineTo(x, y)
            }
            if (idx == n - 1) {
                fillPath.lineTo(x, baselineY)
                fillPath.close()
            }
        }

        if (n == 1) {
            val cx = plotLeft + plotWidth / 2f
            val norm = ((points.first().value.coerceIn(minVal, maxVal) - minVal) / span).toFloat()
            val cy = plotBottom - norm * plotHeight
            val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = lineColor }
            canvas.drawCircle(cx, cy, 5f, dotPaint)
            return
        }

        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = fillColor
            style = Paint.Style.FILL
        }
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = lineColor
            style = Paint.Style.STROKE
            strokeWidth = 6f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        canvas.drawPath(fillPath, fillPaint)
        canvas.drawPath(linePath, strokePaint)
    }

    private fun drawXAxisLabels(
        canvas: Canvas,
        points: List<ChartPoint>,
        plotLeft: Float,
        plotRight: Float,
        y: Float,
        paint: Paint
    ) {
        if (points.isEmpty()) return
        val first = points.first().timeLabel
        val mid = points[points.size / 2].timeLabel
        val last = points.last().timeLabel

        paint.textAlign = Paint.Align.LEFT
        canvas.drawText(first, plotLeft, y, paint)
        if (points.size >= 3) {
            paint.textAlign = Paint.Align.CENTER
            canvas.drawText(mid, (plotLeft + plotRight) / 2f, y, paint)
        }
        paint.textAlign = Paint.Align.RIGHT
        canvas.drawText(last, plotRight, y, paint)
        paint.textAlign = Paint.Align.LEFT
    }

    private fun niceMax(rawMax: Double): Double {
        if (rawMax <= 0.5) return 1.0
        if (rawMax <= 1.0) return 1.0
        return ceil(rawMax * 1.15)
    }

    private fun formatAxisNumber(value: Double): String {
        return if (value >= 10.0 || value == 0.0 || value % 1.0 == 0.0) {
            String.format(Locale.US, "%.0f", value)
        } else {
            String.format(Locale.US, "%.1f", value)
        }
    }

    private fun Double.roundToIntOrZero(): Int = kotlin.math.round(this).toInt()
}
