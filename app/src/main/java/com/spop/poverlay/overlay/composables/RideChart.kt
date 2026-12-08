package com.spop.poverlay.overlay.composables

import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.spop.poverlay.overlay.MetricType
import com.spop.poverlay.overlay.OverlaySensorViewModel
import com.spop.poverlay.overlay.RideChartSample
import com.spop.poverlay.ui.theme.MetricHeartRateColor
import com.spop.poverlay.ui.theme.MetricPowerColor
import com.spop.poverlay.ui.theme.MetricResistanceColor

@Composable
internal fun RideChart(
    samples: SnapshotStateList<RideChartSample>,
    visibleTraces: Set<MetricType>,
    maxPower: Float,
    ftpWatts: Int?,
    paused: Boolean,
    modifier: Modifier,
) {
    var frame by remember(samples) { mutableStateOf(samples.toList()) }
    LaunchedEffect(samples, paused) {
        if (!paused) snapshotFlow { samples.toList() }.collect { frame = it }
    }
    val bands = remember(ftpWatts) { ftpWatts?.let(::powerZoneChartBands).orEmpty() }
    Spacer(modifier.drawWithCache {
        val firstTick = (frame.lastOrNull()?.tick ?: 0L) - OverlaySensorViewModel.GraphMaxDataPoints + 1
        val strokeWidth = 2.dp.toPx()
        val stroke = Stroke(strokeWidth)
        val inset = strokeWidth / 2
        val height = (size.height - strokeWidth).coerceAtLeast(0f)
        val width = (size.width - strokeWidth).coerceAtLeast(0f)
        val tickWidth = width / (OverlaySensorViewModel.GraphMaxDataPoints - 1)

        fun append(
            path: Path,
            from: RideChartSample,
            to: RideChartSample,
            startValue: Float,
            endValue: Float,
            scale: Float,
        ) {
            path.moveTo(inset + ((from.tick - firstTick) * tickWidth).coerceIn(0f, width),
                inset + height * (1f - (startValue / scale).coerceIn(0f, 1f)))
            path.lineTo(inset + ((to.tick - firstTick) * tickWidth).coerceIn(0f, width),
                inset + height * (1f - (endValue / scale).coerceIn(0f, 1f)))
        }

        val powerPaths = List(bands.size + 1) { Path() }
        val heartRatePath = Path()
        val resistancePath = Path()
        for (index in 1 until frame.size) {
            val from = frame[index - 1]
            val to = frame[index]
            if (from.tick < firstTick || to.tick - from.tick > 2L) continue
            if (MetricType.POWER in visibleTraces && from.power != null && to.power != null) {
                val colorIndex = bands.indexOfLast { from.power >= it.lowerBound } + 1
                append(powerPaths[colorIndex], from, to, from.power, to.power, maxPower)
            }
            if (MetricType.HEART_RATE in visibleTraces && from.heartRate != null && to.heartRate != null) {
                append(heartRatePath, from, to, from.heartRate, to.heartRate, 220f)
            }
            if (MetricType.RESISTANCE in visibleTraces && from.resistance != null && to.resistance != null) {
                append(resistancePath, from, to, from.resistance, to.resistance, 100f)
            }
        }
        val powerColors = listOf(MetricPowerColor) + bands.map { Color(it.color) }
        onDrawBehind {
            powerPaths.forEachIndexed { index, path -> drawPath(path, powerColors[index], style = stroke) }
            drawPath(heartRatePath, MetricHeartRateColor, style = stroke)
            drawPath(resistancePath, MetricResistanceColor, style = stroke)
        }
    })
}
