package com.spop.poverlay.overlay.composables

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.spop.poverlay.util.livechart.ZoneBand

private val zoneUpperPercentages = intArrayOf(55, 75, 90, 105, 120, 150)
private val zoneColors = listOf(
    Color(0xFF62B8D7),
    Color(0xFF59C5AA),
    Color(0xFFB4D65C),
    Color(0xFFF8D247),
    Color(0xFFF5A33B),
    Color(0xFFF87171),
    Color(0xFFE2536D),
)
private val segmentShape = RoundedCornerShape(2.dp)
internal val PowerZoneBarHeight = 39.dp

// Compare exact ratios using integer arithmetic so fractional percentages never leave a gap.
internal fun powerZone(watts: Int, ftpWatts: Int): Int {
    val scaledPower = watts.toLong() * 100
    val index = zoneUpperPercentages.indexOfFirst { scaledPower <= ftpWatts.toLong() * it }
    return if (index == -1) zoneColors.size else index + 1
}

private fun powerZoneThresholds(ftpWatts: Int): List<Long> =
    listOf(0L) + zoneUpperPercentages.map { ftpWatts.toLong() * it / 100 + 1 }

internal fun powerZoneChartBands(ftpWatts: Int): List<ZoneBand> {
    // The readout rounds to whole watts. Match its zone transition for fractional chart samples.
    val boundaries = powerZoneThresholds(ftpWatts).mapIndexed { index, watts ->
        if (index == 0) 0f else watts.toFloat() - .5f
    }
    return zoneColors.mapIndexed { index, color ->
        ZoneBand(boundaries[index], boundaries.getOrElse(index + 1) { Float.POSITIVE_INFINITY }, color.toArgb())
    }
}

@Composable
internal fun PowerZoneBar(ftpWatts: Int, watts: Int?, zone: Int?) {
    val thresholds = remember(ftpWatts) { powerZoneThresholds(ftpWatts) }
    val thresholdLabels = remember(thresholds) { thresholds.map(Long::toString) }
    val percent = watts?.let { (it.toLong() * 100 + ftpWatts / 2) / ftpWatts }
    Row(
        modifier = Modifier.width(320.dp).height(PowerZoneBarHeight)
            .background(Color.Black.copy(alpha = .35f), RoundedCornerShape(4.dp))
            .padding(horizontal = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PowerZoneReadout("ZONE", zone?.toString() ?: "—", 34.dp, TextAlign.Start)
        Row(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            zoneColors.forEachIndexed { index, color ->
                val number = index + 1
                val active = zone == number
                val start = thresholds[index]
                val next = thresholds.getOrNull(index + 1)
                val fill = when {
                    zone == null || number > zone -> 0f
                    !active || next == null || next <= start -> 1f
                    watts == null -> 0f
                    else -> ((watts - start + 1).toFloat() / (next - start)).coerceIn(0f, 1f)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Box(
                        Modifier.fillMaxWidth().height(8.dp)
                            .background(color.copy(alpha = .18f), segmentShape)
                            .then(if (active) Modifier.border(1.dp, color, segmentShape) else Modifier),
                    ) {
                        Box(Modifier.fillMaxWidth(fill).height(8.dp).background(color, segmentShape))
                    }
                    Text(
                        text = thresholdLabels[index],
                        color = if (zone != null && number <= zone) Color.White else Color.Gray,
                        fontSize = 9.sp,
                        maxLines = 1,
                    )
                }
            }
        }
        PowerZoneReadout("FTP", percent?.let { "$it%" } ?: "—", 48.dp, TextAlign.End)
    }
}

@Composable
private fun PowerZoneReadout(label: String, value: String, width: Dp, alignment: TextAlign) {
    Column(Modifier.width(width)) {
        Text(label, Modifier.fillMaxWidth(), color = Color.LightGray, fontSize = 9.sp,
            letterSpacing = 1.sp, textAlign = alignment, maxLines = 1)
        Text(value, Modifier.fillMaxWidth(), color = Color.White, fontSize = 17.sp,
            textAlign = alignment, maxLines = 1)
    }
}

@Composable
internal fun CollapsedPowerZoneLabel(zone: Int, modifier: Modifier = Modifier) {
    Text(
        text = "Z$zone",
        modifier = modifier,
        color = zoneColors[zone - 1],
        fontSize = 12.sp,
        maxLines = 1,
    )
}

@Composable
internal fun PowerZoneIndicator(zone: Int?, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Text(
            text = if (zone == null) "Zone —" else "Zone ${zone}",
            color = zone?.let { zoneColors[it - 1] } ?: Color.LightGray,
            fontSize = 11.sp,
            lineHeight = 14.sp,
            maxLines = 1,
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            zoneColors.forEachIndexed { index, color ->
                Box(
                    Modifier.weight(1f).height(5.dp)
                        .background(color.copy(alpha = if (zone == index + 1) 1f else .35f), segmentShape),
                )
            }
        }
    }
}
