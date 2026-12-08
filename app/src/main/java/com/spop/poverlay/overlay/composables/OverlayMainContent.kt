package com.spop.poverlay.overlay.composables

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.Text
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.spop.poverlay.R
import com.spop.poverlay.overlay.MetricType
import com.spop.poverlay.overlay.RideChartSample
import com.spop.poverlay.overlay.PowerChartFullWidth
import com.spop.poverlay.overlay.PowerChartShrunkWidth
import com.spop.poverlay.overlay.StatCard
import com.spop.poverlay.overlay.StatCardWidth
import androidx.compose.ui.graphics.Color
import com.spop.poverlay.ui.theme.MetricCadenceColor
import com.spop.poverlay.ui.theme.MetricCalorieColor
import com.spop.poverlay.ui.theme.MetricHeartRateColor
import com.spop.poverlay.ui.theme.MetricInclineColor
import com.spop.poverlay.ui.theme.MetricPowerColor
import com.spop.poverlay.ui.theme.MetricResistanceColor
import com.spop.poverlay.ui.theme.MetricSpeedColor
import com.spop.poverlay.util.LineChart
import com.spop.poverlay.util.livechart.ZoneBand

@Composable
private fun ChartTraceCheckbox(
    label: String,
    description: String,
    color: Color,
    checked: Boolean,
    enabled: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    Box(
        modifier = modifier
            .height(30.dp)
            .toggleable(value = checked, enabled = enabled, role = Role.Checkbox, onValueChange = { onClick() })
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = if (checked) "✓ $label" else label,
            color = color.copy(alpha = when {
                !enabled -> .35f
                checked -> 1f
                else -> .7f
            }),
            fontSize = 13.sp,
            fontWeight = if (checked) FontWeight.Bold else FontWeight.Normal,
        )
    }
}

@Composable
fun OverlayMainContent(
        modifier: Modifier,
        rowAlignment: Alignment.Vertical,
        isTread: Boolean,
        power: String,
        rpm: String,
        currentGraph: List<Float>,
        selectedMetric: MetricType,
        resistance: String,
        speed: String,
        speedLabel: String,
        heartRate: String,
        heartRateColor: Color,
        heartRateZoneBands: List<ZoneBand>?,
        calories: String,
        pauseChart: Boolean,
        maxPower: String,
        maxCadence: String,
        maxResistance: String,
        maxSpeed: String,
        maxPowerValue: Float,
        maxCadenceValue: Float,
        maxResistanceValue: Float,
        maxSpeedValue: Float,
        totalEnergy: String,
        totalDistance: String,
        distanceUnit: String,
        avgCadence: String,
        avgResistance: String,
        maxHeartRate: String,
        avgHeartRate: String,
        showHeartRateCard: Boolean,
        incline: String,
        showInclineCard: Boolean,
        showPowerCard: Boolean,
        showCadenceCard: Boolean,
        showResistanceCard: Boolean,
        onMetricSelected: (MetricType) -> Unit,
        onSpeedUnitClicked: () -> Unit,
        onChartClicked: () -> Unit,
        // Hoisted so the setting survives the content being dropped while minimized.
        shrinkChart: Boolean,
        onShrinkChartToggled: () -> Unit,
        // Settings › Show on the overlay: off hides the card (power, cadence, resistance, incline and
        // heart rate come in already combined with what the machine has).
        showSpeedCard: Boolean = true,
        showCaloriesCard: Boolean = true,
        showChart: Boolean = true,
        powerComparison: String? = null,
        powerSourceLabel: String = if (powerComparison != null) "External" else "Power",
        resistanceTargetLabel: String? = null,
        showSimSpeed: Boolean = false,
        powerZoneFtpWatts: Int? = null,
        rideChartSamples: SnapshotStateList<RideChartSample>? = null,
        visibleChartTraces: Set<MetricType> = setOf(MetricType.POWER),
        onChartTraceToggled: (MetricType) -> Unit = {},
        allowHeartRateTrace: Boolean = showHeartRateCard,
) {

    val chartColor =
            when (selectedMetric) {
                MetricType.POWER -> MetricPowerColor
                MetricType.CADENCE -> MetricCadenceColor
                MetricType.RESISTANCE -> MetricResistanceColor
                MetricType.SPEED -> MetricSpeedColor
                MetricType.HEART_RATE -> MetricHeartRateColor
                MetricType.INCLINE -> MetricInclineColor
            }

    // Define minimum thresholds to prevent chart from getting too compressed at low values
    // Use session max if higher than threshold, otherwise use threshold
    val chartMaxValue =
            when (selectedMetric) {
                MetricType.POWER -> maxOf(250f, maxPowerValue)
                MetricType.CADENCE -> maxOf(160f, maxCadenceValue)
                MetricType.RESISTANCE -> maxOf(100f, maxResistanceValue)
                MetricType.SPEED -> maxOf(40f, maxSpeedValue)
                MetricType.HEART_RATE -> 220f
                MetricType.INCLINE -> 15f
            }

    val statCardModifier = Modifier.requiredWidth(StatCardWidth)

    // The live chart plots the currently-selected metric. Long-press shrinks it.
    // Shared between the bike and tread layouts so the tap-to-select behavior and
    // shrink state are identical in both.
    val chart = @Composable {
        val chartWidth =
                if (shrinkChart) {
                    PowerChartShrunkWidth
                } else {
                    PowerChartFullWidth
                }
        val chartPadding =
                if (shrinkChart) {
                    15.dp
                } else {
                    8.dp
                }

        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            val combined = !isTread && selectedMetric == MetricType.POWER && rideChartSamples != null
            val traces = remember(visibleChartTraces, allowHeartRateTrace, showResistanceCard) {
                visibleChartTraces.filterTo(mutableSetOf()) { metric ->
                    when (metric) {
                        MetricType.HEART_RATE -> allowHeartRateTrace
                        MetricType.RESISTANCE -> showResistanceCard
                        else -> true
                    }
                }
            }
            if (!isTread) {
                Row(Modifier.width(chartWidth).padding(horizontal = chartPadding)) {
                    ChartTraceCheckbox("P", "Power trace", MetricPowerColor, combined && MetricType.POWER in traces,
                        enabled = true, Modifier.weight(1f)) { onChartTraceToggled(MetricType.POWER) }
                    ChartTraceCheckbox("H", "Heart rate trace", MetricHeartRateColor, combined && MetricType.HEART_RATE in traces,
                        enabled = allowHeartRateTrace, Modifier.weight(1f)) { onChartTraceToggled(MetricType.HEART_RATE) }
                    ChartTraceCheckbox("R", "Resistance trace", MetricResistanceColor, combined && MetricType.RESISTANCE in traces,
                        enabled = showResistanceCard, Modifier.weight(1f)) { onChartTraceToggled(MetricType.RESISTANCE) }
                }
            }
            val chartModifier = Modifier
                .requiredWidth(chartWidth)
                .requiredHeight(if (isTread) 90.dp else 60.dp)
                .padding(horizontal = chartPadding)
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = { onChartClicked() },
                        onLongPress = { onShrinkChartToggled() },
                    )
                }
            if (combined) {
                RideChart(rideChartSamples, traces, chartMaxValue, powerZoneFtpWatts, pauseChart, chartModifier)
            } else {
                val zoneBands = when (selectedMetric) {
                    MetricType.POWER -> remember(powerZoneFtpWatts) { powerZoneFtpWatts?.let(::powerZoneChartBands) }
                    MetricType.HEART_RATE -> heartRateZoneBands
                    else -> null
                }
                LineChart(
                    data = currentGraph,
                    maxValue = chartMaxValue,
                    pauseChart = pauseChart,
                    modifier = chartModifier,
                    fillColor = if (selectedMetric == MetricType.HEART_RATE || zoneBands != null) Color.Transparent
                                else chartColor.copy(alpha = 0.6f),
                    lineColor = if (selectedMetric == MetricType.HEART_RATE) Color.White else chartColor,
                    zoneBands = zoneBands,
                )
            }
        }
    }

    val powerCard = @Composable {
        StatCard(
                name = powerSourceLabel,
                value = power,
                secondaryValue = powerComparison,
                unit = "watts",
                modifier = statCardModifier,
                iconDrawable = R.drawable.ic_power,
                maxValue = maxPower,
                totalValue = totalEnergy,
                totalUnit = "kJ",
                color = MetricPowerColor,
                onClick = { onMetricSelected(MetricType.POWER) }
        )
    }

    val cadenceCard = @Composable {
        StatCard(
                name = "Cadence",
                value = rpm,
                unit = "rpm",
                modifier = statCardModifier,
                iconDrawable = R.drawable.ic_cadence,
                maxValue = maxCadence,
                totalValue = avgCadence,
                totalUnit = "avg",
                color = MetricCadenceColor,
                onClick = { onMetricSelected(MetricType.CADENCE) }
        )
    }

    val resistanceCard = @Composable {
        StatCard(
                name = "Resistance",
                value = resistance,
                secondaryValue = resistanceTargetLabel,
                unit = "%",
                modifier = statCardModifier,
                iconDrawable = R.drawable.ic_resistance,
                maxValue = maxResistance,
                totalValue = avgResistance,
                totalUnit = "avg",
                color = MetricResistanceColor,
                onClick = { onMetricSelected(MetricType.RESISTANCE) }
        )
    }

    val speedCard = @Composable {
        StatCard(
                name = if (showSimSpeed) "Sim Speed" else "Speed",
                value = speed,
                unit = speedLabel,
                modifier = statCardModifier,
                iconDrawable = R.drawable.ic_speed,
                maxValue = maxSpeed,
                totalValue = totalDistance,
                totalUnit = distanceUnit,
                color = MetricSpeedColor,
                onClick = { onMetricSelected(MetricType.SPEED) },
                onUnitClick = onSpeedUnitClicked
        )
    }

    val inclineCard = @Composable {
        // Placeholder icon: reuses ic_speed until a dedicated incline/slope
        // drawable is added (follow-up).
        StatCard(
                name = "Incline",
                value = incline,
                unit = "%",
                modifier = statCardModifier,
                iconDrawable = R.drawable.ic_speed,
                maxValue = "",
                color = MetricInclineColor,
                onClick = { onMetricSelected(MetricType.INCLINE) }
        )
    }

    val heartRateCard = @Composable {
        StatCard(
                name = "Heart Rate",
                value = heartRate,
                unit = "bpm",
                modifier = statCardModifier,
                iconDrawable = R.drawable.ic_hrm,
                maxValue = maxHeartRate,
                totalValue = avgHeartRate,
                totalUnit = "avg",
                color = heartRateColor,
                onClick = { onMetricSelected(MetricType.HEART_RATE) }
        )
    }

    val caloriesCard = @Composable {
        StatCard(
                "Calories",
                calories,
                color = MetricCalorieColor,
                unit = "kcal",
                maxValue = "",
                modifier = statCardModifier,
                iconDrawable = R.drawable.ic_calories
        )
    }

    Row(
            modifier = modifier,
            verticalAlignment = rowAlignment,
            horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        if (isTread) {
            // Mirror the Peloton Tread's physical controls: incline on the left,
            // the live graph in the middle, speed on the right. Cycling-based
            // calorie estimates do not apply to a treadmill.
            if (showInclineCard) {
                inclineCard()
            }
            if (showChart) chart()
            if (showSpeedCard) speedCard()
            if (showHeartRateCard) {
                heartRateCard()
            }
        } else {
            // Bike layout: unchanged.
            if (showPowerCard) {
                powerCard()
            }
            if (showCadenceCard) {
                cadenceCard()
            }
            if (showChart) chart()
            if (showResistanceCard) {
                resistanceCard()
            }
            if (showSpeedCard) speedCard()
            if (showHeartRateCard) {
                heartRateCard()
            }
            if (showCaloriesCard) caloriesCard()
        }
    }
}
