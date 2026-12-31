package com.spop.poverlay.overlay

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.Icon
import androidx.compose.material.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.spop.poverlay.ConfigurationRepository
import com.spop.poverlay.GrupettoApplication
import com.spop.poverlay.R
import com.spop.poverlay.StatusChipItem
import com.spop.poverlay.hasStatusIndicator
import com.spop.poverlay.sensor.heartrate.HeartRateManager
import com.spop.poverlay.sensor.interfaces.DeviceType
import com.spop.poverlay.sensor.interfaces.EquipmentStatus

// Palette tuned for crisp contrast over both light Peloton class video and dark UI chrome.
// Semantic rule: emerald green means an app or watch is actively connected; neutral white/grey
// means healthy and ready with zero clients linked yet.
private val ChipBackground = Color(0xEB0F172A)
private val ChipBadgeOuterRim = Color(0xBF090E14)
private val SeverityReadyColor = Color(0xFFE2E8F0)      // Neutral crisp white/slate (ready, 0 linked)
private val SeverityMutedColor = Color(0xFF94A3B8)      // Subtle muted slate for idle radios / 0 count
private val SeverityConnectedColor = Color(0xFF22C55E)  // Emerald green (actively connected!)
private val SeverityWaitingColor = Color(0xFFFBBF24)    // Starting/waiting amber
private val SeverityErrorColor = Color(0xFFFB7185)      // Error/permission coral-red
private val HeartRateLiveColor = Color(0xFFFB7185)      // Coral heart for live BPM

internal fun severityColor(severity: ChipSeverity): Color = when (severity) {
    ChipSeverity.Ready -> SeverityReadyColor
    ChipSeverity.Connected -> SeverityConnectedColor
    ChipSeverity.Waiting -> SeverityWaitingColor
    ChipSeverity.Error -> SeverityErrorColor
}

/**
 * Collects connection/transport state for [StatusChip], [StatusChipIconOnly], and
 * [StatusChipConnectivityItems]. When [collectHeartRate] is false (Icon-only mode), avoids
 * subscribing to 1 Hz BPM updates so the idle circular icon does zero per-second redraws.
 */
@Composable
private fun collectStatusChipSnapshot(
    app: GrupettoApplication,
    config: ConfigurationRepository,
    hasBlePermissions: Boolean,
    liveBpm: State<Int?>,
    hrConnected: Boolean,
    collectHeartRate: Boolean,
): StatusChipSnapshot {
    val antSupported = app.antPlusServer.isSupported
    // Developer rides use simulated readings and intentionally leave the radios off.
    val demo = app.emulatedModel != null
    val equipment = if (demo) EquipmentStatus("Simulated", connected = true)
        else (app.equipment?.status ?: app.bikeServiceDiscovery.manualStatus).collectAsStateWithLifecycle().value
    val bleEnabled = !demo && config.bleTxEnabled.collectAsStateWithLifecycle().value
    val dirConEnabled = !demo && config.dirConEnabled.collectAsStateWithLifecycle().value
    val antEnabled = !demo && antSupported && config.antPlusTxEnabled.collectAsStateWithLifecycle().value
    val bleStatus by app.bleServer.transportStatus.collectAsStateWithLifecycle()
    val dirConStatus by app.bleServer.dirConStatus.collectAsStateWithLifecycle()
    val clients by app.bleServer.dirConClientCount.collectAsStateWithLifecycle()
    val antStatus by app.antPlusServer.status.collectAsStateWithLifecycle()
    val hasBpm by remember(liveBpm, collectHeartRate) {
        derivedStateOf { collectHeartRate && liveBpm.value in 1..255 }
    }
    val hrConnecting = collectHeartRate && HeartRateManager.connectingDevice.collectAsStateWithLifecycle().value != null
    val hrHasSavedDevices = collectHeartRate && HeartRateManager.savedDevices.collectAsStateWithLifecycle().value.isNotEmpty()
    val hrManuallyDisconnected = collectHeartRate && HeartRateManager.manuallyDisconnected.collectAsStateWithLifecycle().value
    val hrPermissionRequired = HeartRateManager.permissionRequired.collectAsStateWithLifecycle().value

    // Only presence affects the status. The heart-rate label reads the actual value independently.
    return buildStatusChipSnapshot(
        isTread = app.sensorInterface.deviceType == DeviceType.Tread,
        equipmentStatus = equipment,
        bleEnabled = bleEnabled,
        hasBlePermissions = hasBlePermissions,
        bleStatus = bleStatus,
        dirConEnabled = dirConEnabled,
        dirConStatus = dirConStatus,
        dirConClientCount = clients,
        antSupported = antSupported,
        antEnabled = antEnabled,
        antStatus = antStatus,
        hrBpm = null,
        hrConnected = collectHeartRate && (hrConnected || hasBpm),
        hrConnecting = hrConnecting,
        hrHasSavedDevices = hrHasSavedDevices,
        hrManuallyDisconnected = hrManuallyDisconnected,
        hrPermissionRequired = hrPermissionRequired,
    )
}

/** The overlay owns visibility and gestures. Only the visible chip subscribes to connection changes. */
@Composable
internal fun StatusChip(
    app: GrupettoApplication,
    config: ConfigurationRepository,
    hasBlePermissions: Boolean,
    liveBpm: State<Int?>,
    hrConnected: Boolean,
    onBadgeClick: (() -> Unit)? = null,
) {
    val items by config.statusChipItems.collectAsStateWithLifecycle()
    val antSupported = app.antPlusServer.isSupported
    if (!items.hasStatusIndicator(antSupported)) return

    val snapshot = collectStatusChipSnapshot(
        app = app,
        config = config,
        hasBlePermissions = hasBlePermissions,
        liveBpm = liveBpm,
        hrConnected = hrConnected,
        collectHeartRate = StatusChipItem.HeartRate in items,
    )
    StatusChipContent(snapshot, items, liveBpm, onBadgeClick = onBadgeClick)
}

/** Level 0 overlay: circular Grupetto app icon inside the status ring only (no ride metrics, no 1 Hz HR redraws). */
@Composable
internal fun StatusChipIconOnly(
    app: GrupettoApplication,
    config: ConfigurationRepository,
    hasBlePermissions: Boolean,
    size: Dp = 44.dp,
    onClick: () -> Unit,
) {
    val noBpm = remember { mutableStateOf<Int?>(null) }
    val snapshot = collectStatusChipSnapshot(
        app = app,
        config = config,
        hasBlePermissions = hasBlePermissions,
        liveBpm = noBpm,
        hrConnected = false,
        collectHeartRate = false,
    )
    GrupettoAppIconBadge(
        severity = snapshot.overall,
        size = size,
        touchSize = 48.dp,
        onClick = onClick,
        clickLabel = "Expand overlay",
    )
}

/** Level 1 overlay: connectivity-only items (always keeps the circular Grupetto icon tappable to collapse). */
@Composable
internal fun StatusChipConnectivityItems(
    app: GrupettoApplication,
    config: ConfigurationRepository,
    hasBlePermissions: Boolean,
    onBadgeClick: () -> Unit,
) {
    val configuredItems by config.statusChipItems.collectAsStateWithLifecycle()
    val items = configuredItems + StatusChipItem.Overall
    val showHr = StatusChipItem.HeartRate in items
    val liveBpm = if (showHr) {
        HeartRateManager.heartRate.collectAsStateWithLifecycle()
    } else {
        remember { mutableStateOf<Int?>(null) }
    }
    val hrConnected = if (showHr) {
        HeartRateManager.connectedDevice.collectAsStateWithLifecycle().value != null
    } else {
        false
    }
    val snapshot = collectStatusChipSnapshot(
        app = app,
        config = config,
        hasBlePermissions = hasBlePermissions,
        liveBpm = liveBpm,
        hrConnected = hrConnected,
        collectHeartRate = showHr,
    )
    StatusChipContent(
        snapshot = snapshot,
        items = items,
        liveBpm = liveBpm,
        badgeSize = 28.dp,
        badgeTouchSize = 36.dp,
        onBadgeClick = onBadgeClick,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StatusChipContent(
    snapshot: StatusChipSnapshot,
    items: Set<StatusChipItem>,
    liveBpm: State<Int?>,
    badgeSize: Dp = 24.dp,
    badgeTouchSize: Dp = badgeSize,
    onBadgeClick: (() -> Unit)? = null,
) {
    val showBadge = StatusChipItem.Overall in items
    val showEquipment = StatusChipItem.Equipment in items
    val radios = snapshot.radios.filter { it.icon.item in items }
    val heartRate = snapshot.heartRate.takeIf { StatusChipItem.HeartRate in items }
    if (!showBadge && !showEquipment && radios.isEmpty() && heartRate == null) return

    // One line on the timer bar. Wrap between indicators in the narrow side dock.
    FlowRow(
        modifier = Modifier
            .padding(horizontal = 3.dp)
            .background(Color(0x6640546E), RoundedCornerShape(8.dp))
            .padding(horizontal = 4.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        if (showBadge) {
            GrupettoAppIconBadge(
                severity = snapshot.overall,
                size = badgeSize,
                touchSize = badgeTouchSize,
                onClick = onBadgeClick,
                clickLabel = "Collapse to icon",
                modifier = Modifier.align(Alignment.CenterVertically),
            )
        }
        if (showEquipment) BikeStatusItem(snapshot.bikeIcon, snapshot.bikeLabel, snapshot.bikeSeverity, Modifier.align(Alignment.CenterVertically))
        radios.forEach { radio -> RadioStatusItem(radio, StatusChipItem.ClientCounts in items, Modifier.align(Alignment.CenterVertically)) }
        if (heartRate != null) HeartRateStatusItem(heartRate, liveBpm, Modifier.align(Alignment.CenterVertically))
    }
}

@Composable
private fun BikeStatusItem(
    icon: StatusChipIcon,
    label: String,
    severity: ChipSeverity,
    modifier: Modifier = Modifier,
) {
    val color = severityColor(severity)
    Row(
        modifier = modifier.heightIn(min = 22.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(
            imageVector = moduleIconVector(icon),
            contentDescription = null,
            tint = color,
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = label,
            color = color,
            fontSize = 12.sp,
            lineHeight = 15.sp,
            fontWeight = FontWeight.SemiBold,
            // Allow a permission warning to wrap in the narrow side dock.
            maxLines = 2,
        )
    }
}

@Composable
private fun RadioStatusItem(
    radio: StatusChipRadio,
    showCount: Boolean,
    modifier: Modifier = Modifier,
) {
    val isLinked = radio.severity == ChipSeverity.Connected && radio.clientCount > 0
    val tint = when (radio.severity) {
        ChipSeverity.Connected -> SeverityConnectedColor
        ChipSeverity.Ready -> SeverityMutedColor
        ChipSeverity.Waiting -> SeverityWaitingColor
        ChipSeverity.Error -> SeverityErrorColor
    }
    Row(
        modifier = if (isLinked) {
            modifier
                .heightIn(min = 22.dp)
                .background(SeverityConnectedColor.copy(alpha = 0.18f), RoundedCornerShape(999.dp))
                .padding(horizontal = 4.dp)
        } else {
            modifier.heightIn(min = 22.dp)
        },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Icon(
            imageVector = moduleIconVector(radio.icon),
            contentDescription = "${radio.label} ${radio.severity}",
            tint = tint,
            modifier = Modifier.size(15.dp),
        )
        if (isLinked && showCount) {
            Icon(
                imageVector = SwapArrowsVectorIcon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(14.dp),
            )
            Text(
                text = "${radio.clientCount}",
                color = tint,
                fontSize = 12.sp,
                lineHeight = 15.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
            )
        } else if (radio.icon == StatusChipIcon.AntPlus) {
            Text(
                text = "ANT+",
                color = tint,
                fontSize = 10.sp,
                lineHeight = 12.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
            )
        }
        if (radio.severity == ChipSeverity.Error) {
            Text(
                text = "!",
                color = tint,
                fontSize = 11.sp,
                lineHeight = 12.sp,
                fontWeight = FontWeight.ExtraBold,
            )
        }
    }
}

@Composable
private fun HeartRateStatusItem(
    hr: StatusChipHeartRate,
    liveBpm: State<Int?>,
    modifier: Modifier = Modifier,
) {
    val bpm = liveBpm.value?.takeIf { it in 1..255 } ?: hr.bpm
    val color = when (hr.severity) {
        ChipSeverity.Connected -> HeartRateLiveColor
        ChipSeverity.Waiting -> SeverityWaitingColor
        ChipSeverity.Error -> SeverityErrorColor
        ChipSeverity.Ready -> SeverityMutedColor
    }
    val text = when {
        hr.severity == ChipSeverity.Error -> "!"
        bpm != null -> "$bpm"
        hr.severity == ChipSeverity.Connected -> "HR"
        else -> "…"
    }
    Row(
        modifier = modifier.heightIn(min = 22.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Icon(
            imageVector = Icons.Filled.Favorite,
            contentDescription = "Heart rate",
            tint = color,
            modifier = Modifier.size(14.dp),
        )
        Text(
            text = text,
            color = color,
            fontSize = 12.sp,
            lineHeight = 15.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
    }
}

private fun moduleIconVector(icon: StatusChipIcon): ImageVector = when (icon) {
    StatusChipIcon.Bike -> BikeVectorIcon
    StatusChipIcon.Tread -> TreadVectorIcon
    StatusChipIcon.Bluetooth -> BluetoothRuneIcon
    StatusChipIcon.Wifi -> WifiVectorIcon
    StatusChipIcon.AntPlus -> AntRadioVectorIcon
}

private val SwapArrowsVectorIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "SwapVert",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        path(fill = SolidColor(Color.White)) {
            moveTo(16f, 17.01f)
            verticalLineTo(10f)
            horizontalLineToRelative(-2f)
            verticalLineToRelative(7.01f)
            horizontalLineToRelative(-3f)
            lineTo(15f, 21f)
            lineToRelative(4f, -3.99f)
            horizontalLineToRelative(-3f)
            close()
            moveTo(9f, 3f)
            lineTo(5f, 6.99f)
            horizontalLineToRelative(3f)
            verticalLineTo(14f)
            horizontalLineToRelative(2f)
            verticalLineTo(6.99f)
            horizontalLineToRelative(3f)
            lineTo(9f, 3f)
            close()
        }
    }.build()
}

// Lightweight, cached Material 24x24 vector icons (zero APK dependency bloat, zero per-frame allocations).
private val BluetoothRuneIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "Bluetooth",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        path(fill = SolidColor(Color.White)) {
            moveTo(17.71f, 7.71f)
            lineTo(12f, 2f)
            horizontalLineToRelative(-1f)
            verticalLineToRelative(7.59f)
            lineTo(6.41f, 5f)
            lineTo(5f, 6.41f)
            lineTo(10.59f, 12f)
            lineTo(5f, 17.59f)
            lineTo(6.41f, 19f)
            lineTo(11f, 14.41f)
            verticalLineTo(22f)
            horizontalLineToRelative(1f)
            lineToRelative(5.71f, -5.71f)
            lineToRelative(-4.3f, -4.29f)
            lineToRelative(4.3f, -4.29f)
            close()
            moveTo(13f, 5.83f)
            lineToRelative(1.88f, 1.88f)
            lineTo(13f, 9.59f)
            verticalLineTo(5.83f)
            close()
            moveTo(14.88f, 16.29f)
            lineTo(13f, 18.17f)
            verticalLineToRelative(-3.76f)
            lineToRelative(1.88f, 1.88f)
            close()
        }
    }.build()
}

private val WifiVectorIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "Wifi",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        path(fill = SolidColor(Color.White)) {
            moveTo(1f, 9f)
            lineToRelative(2f, 2f)
            curveToRelative(4.97f, -4.97f, 13.03f, -4.97f, 18f, 0f)
            lineToRelative(2f, -2f)
            curveTo(16.93f, 2.93f, 7.08f, 2.93f, 1f, 9f)
            close()
            moveTo(9f, 17f)
            lineToRelative(3f, 3f)
            lineToRelative(3f, -3f)
            curveToRelative(-1.65f, -1.66f, -4.34f, -1.66f, -6f, 0f)
            close()
            moveTo(5f, 13f)
            lineToRelative(2f, 2f)
            curveToRelative(2.76f, -2.76f, 7.24f, -2.76f, 10f, 0f)
            lineToRelative(2f, -2f)
            curveTo(15.14f, 9.14f, 8.87f, 9.14f, 5f, 13f)
            close()
        }
    }.build()
}

private val BikeVectorIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "DirectionsBike",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        path(fill = SolidColor(Color.White)) {
            moveTo(15.5f, 5.5f)
            curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2f)
            reflectiveCurveToRelative(-0.9f, -2f, -2f, -2f)
            reflectiveCurveToRelative(-2f, 0.9f, -2f, 2f)
            reflectiveCurveToRelative(0.9f, 2f, 2f, 2f)
            close()
            moveTo(5f, 12f)
            curveToRelative(-2.8f, 0f, -5f, 2.2f, -5f, 5f)
            reflectiveCurveToRelative(2.2f, 5f, 5f, 5f)
            reflectiveCurveToRelative(5f, -2.2f, 5f, -5f)
            reflectiveCurveToRelative(-2.2f, -5f, -5f, -5f)
            close()
            moveTo(5f, 20.5f)
            curveToRelative(-1.9f, 0f, -3.5f, -1.6f, -3.5f, -3.5f)
            reflectiveCurveToRelative(1.6f, -3.5f, 3.5f, -3.5f)
            reflectiveCurveToRelative(3.5f, 1.6f, 3.5f, 3.5f)
            reflectiveCurveToRelative(-1.6f, 3.5f, -3.5f, 3.5f)
            close()
            moveTo(10.8f, 10.5f)
            lineToRelative(2.4f, -2.4f)
            lineToRelative(0.8f, 0.8f)
            curveToRelative(1.3f, 1.3f, 3f, 2.1f, 5.1f, 2.1f)
            verticalLineTo(9f)
            curveToRelative(-1.5f, 0f, -2.7f, -0.6f, -3.6f, -1.5f)
            lineToRelative(-1.9f, -1.9f)
            curveToRelative(-0.5f, -0.4f, -1f, -0.6f, -1.6f, -0.6f)
            reflectiveCurveToRelative(-1.1f, 0.2f, -1.4f, 0.6f)
            lineTo(7.8f, 8.4f)
            curveTo(7.4f, 8.8f, 7.2f, 9.3f, 7.2f, 9.8f)
            curveToRelative(0f, 0.6f, 0.2f, 1.1f, 0.6f, 1.4f)
            lineTo(11f, 14f)
            verticalLineToRelative(5f)
            horizontalLineToRelative(2f)
            verticalLineToRelative(-6.2f)
            lineToRelative(-2.2f, -2.3f)
            close()
            moveTo(19f, 12f)
            curveToRelative(-2.8f, 0f, -5f, 2.2f, -5f, 5f)
            reflectiveCurveToRelative(2.2f, 5f, 5f, 5f)
            reflectiveCurveToRelative(5f, -2.2f, 5f, -5f)
            reflectiveCurveToRelative(-2.2f, -5f, -5f, -5f)
            close()
            moveTo(19f, 20.5f)
            curveToRelative(-1.9f, 0f, -3.5f, -1.6f, -3.5f, -3.5f)
            reflectiveCurveToRelative(1.6f, -3.5f, 3.5f, -3.5f)
            reflectiveCurveToRelative(3.5f, 1.6f, 3.5f, 3.5f)
            reflectiveCurveToRelative(-1.6f, 3.5f, -3.5f, 3.5f)
            close()
        }
    }.build()
}

private val TreadVectorIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "DirectionsRun",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        path(fill = SolidColor(Color.White)) {
            moveTo(13.49f, 5.48f)
            curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2f)
            reflectiveCurveToRelative(-0.9f, -2f, -2f, -2f)
            reflectiveCurveToRelative(-2f, 0.9f, -2f, 2f)
            reflectiveCurveToRelative(0.9f, 2f, 2f, 2f)
            close()
            moveTo(9.89f, 19.38f)
            lineToRelative(1f, -4.4f)
            lineToRelative(2.1f, 2f)
            verticalLineToRelative(6f)
            horizontalLineToRelative(2f)
            verticalLineToRelative(-7.5f)
            lineToRelative(-2.1f, -2f)
            lineToRelative(0.6f, -3f)
            curveToRelative(1.3f, 1.5f, 3.3f, 2.5f, 5.5f, 2.5f)
            verticalLineToRelative(-2f)
            curveToRelative(-1.9f, 0f, -3.5f, -1f, -4.3f, -2.4f)
            lineToRelative(-1f, -1.6f)
            curveToRelative(-0.4f, -0.6f, -1f, -1f, -1.7f, -1f)
            curveToRelative(-0.3f, 0f, -0.5f, 0.1f, -0.8f, 0.1f)
            lineTo(6f, 8.3f)
            verticalLineTo(13f)
            horizontalLineToRelative(2f)
            verticalLineTo(9.6f)
            lineToRelative(1.8f, -0.7f)
            lineToRelative(-1.6f, 8.1f)
            lineToRelative(-4.9f, -1f)
            lineToRelative(-0.4f, 2f)
            lineToRelative(7f, 1.4f)
            close()
        }
    }.build()
}

private val AntRadioVectorIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "Sensors",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        path(fill = SolidColor(Color.White)) {
            moveTo(7.76f, 16.24f)
            lineToRelative(-1.41f, 1.41f)
            curveTo(4.78f, 16.1f, 4f, 14.05f, 4f, 12f)
            reflectiveCurveToRelative(0.78f, -4.1f, 2.34f, -5.66f)
            lineToRelative(1.41f, 1.41f)
            curveTo(6.59f, 8.93f, 6f, 10.46f, 6f, 12f)
            reflectiveCurveToRelative(0.59f, 3.07f, 1.76f, 4.24f)
            close()
            moveTo(16.24f, 7.76f)
            lineToRelative(1.41f, -1.41f)
            curveTo(19.22f, 7.9f, 20f, 9.95f, 20f, 12f)
            reflectiveCurveToRelative(-0.78f, 4.1f, -2.34f, 5.66f)
            lineToRelative(-1.41f, -1.41f)
            curveTo(17.41f, 15.07f, 18f, 13.54f, 18f, 12f)
            reflectiveCurveToRelative(-0.59f, -3.07f, -1.76f, -4.24f)
            close()
            moveTo(12f, 10f)
            curveToRelative(-1.1f, 0f, -2f, 0.9f, -2f, 2f)
            reflectiveCurveToRelative(0.9f, 2f, 2f, 2f)
            reflectiveCurveToRelative(2f, -0.9f, 2f, -2f)
            reflectiveCurveToRelative(-0.9f, -2f, -2f, -2f)
            close()
            moveTo(4.93f, 19.07f)
            lineToRelative(1.41f, -1.41f)
            curveTo(4.78f, 16.1f, 4f, 14.05f, 4f, 12f)
            curveToRelative(0f, -2.05f, 0.78f, -4.1f, 2.34f, -5.66f)
            lineTo(4.93f, 4.93f)
            curveTo(2.98f, 6.88f, 2f, 9.44f, 2f, 12f)
            reflectiveCurveToRelative(0.98f, 5.12f, 2.93f, 7.07f)
            close()
            moveTo(19.07f, 4.93f)
            lineToRelative(-1.41f, 1.41f)
            curveTo(19.22f, 7.9f, 20f, 9.95f, 20f, 12f)
            reflectiveCurveToRelative(-0.78f, 4.1f, -2.34f, 5.66f)
            lineToRelative(1.41f, 1.41f)
            curveTo(21.02f, 17.12f, 22f, 14.56f, 22f, 12f)
            reflectiveCurveToRelative(-0.98f, -5.12f, -2.93f, -7.07f)
            close()
        }
    }.build()
}

// Process-wide downsampled cache for the launcher icon so mode transitions (Icon/Status/Metrics,
// bar/side dock) never re-decode the full-resolution PNG on the UI thread.
private object CachedBadgeIcon {
    private const val TargetPx = 128
    @Volatile private var cached: ImageBitmap? = null

    fun get(resources: Resources): ImageBitmap? {
        cached?.let { return it }
        return synchronized(this) {
            cached ?: decodeDownsampled(resources)?.also { cached = it }
        }
    }

    private fun decodeDownsampled(resources: Resources): ImageBitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeResource(resources, R.drawable.ic_launcher_foreground, bounds)
        val rawSize = maxOf(bounds.outWidth, bounds.outHeight)
        if (rawSize <= 0) return null
        var sampleSize = 1
        while (rawSize / (sampleSize * 2) >= TargetPx) {
            sampleSize *= 2
        }
        val decoded = BitmapFactory.decodeResource(
            resources,
            R.drawable.ic_launcher_foreground,
            BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inScaled = false
            },
        ) ?: return null
        val bitmap = if (decoded.width > TargetPx || decoded.height > TargetPx) {
            Bitmap.createScaledBitmap(decoded, TargetPx, TargetPx, true).also {
                if (it !== decoded) decoded.recycle()
            }
        } else {
            decoded
        }
        return bitmap.asImageBitmap()
    }
}

/**
 * Circular Grupetto app icon framed inside a [ChipSeverity] status ring.
 * Uses a process-cached downsampled bitmap and pre-built remembered strokes (zero per-frame
 * allocations, zero background animation loops):
 * - Ready / Connected: solid outer ring (neutral slate vs. emerald green)
 * - Waiting: static dashed amber ring
 * - Error: solid coral-red ring + top-right alert dot
 */
@Composable
internal fun GrupettoAppIconBadge(
    severity: ChipSeverity,
    size: Dp,
    touchSize: Dp = size,
    onClick: (() -> Unit)? = null,
    clickLabel: String? = null,
    modifier: Modifier = Modifier,
) {
    val accent = severityColor(severity)
    val density = LocalDensity.current
    val resources = LocalContext.current.resources
    val iconBitmap = remember(resources) { CachedBadgeIcon.get(resources) }
    val geometry = remember(density, size) {
        with(density) { buildBadgeRingGeometry(size.toPx()) }
    }
    val innerIconSize = remember(density, size, geometry) {
        with(density) { geometry.innerDiameter.toDp() }
    }
    val outerSize = maxOf(size, touchSize)
    val clickableModifier = if (onClick != null) {
        Modifier.clickable(role = Role.Button, onClickLabel = clickLabel, onClick = onClick)
    } else {
        Modifier
    }
    Box(
        modifier = modifier
            .size(outerSize)
            .clip(CircleShape)
            .then(clickableModifier)
            .semantics { contentDescription = "Grupetto status, $severity" },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(size)
                .clip(CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            // Subtle dark outer halo keeps the circular ring crisp over bright studio video.
            Canvas(modifier = Modifier.fillMaxSize()) {
                val radius = geometry.diameter / 2f
                val center = Offset(radius, radius)
                drawCircle(color = ChipBadgeOuterRim, radius = radius, center = center)
                drawCircle(color = ChipBackground, radius = radius * 0.94f, center = center)
            }
            // Clip the square launcher foreground to its centered circular cyclist emblem.
            if (iconBitmap != null) {
                Box(
                    modifier = Modifier
                        .size(innerIconSize)
                        .clip(CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        bitmap = iconBitmap,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxSize()
                            .scale(1.38f),
                    )
                }
            }
            // Outer status ring and optional error dot drawn over the perimeter.
            Canvas(modifier = Modifier.fillMaxSize()) {
                drawArc(
                    color = accent,
                    startAngle = 0f,
                    sweepAngle = 360f,
                    useCenter = false,
                    topLeft = geometry.ringTopLeft,
                    size = geometry.ringSize,
                    style = if (severity == ChipSeverity.Waiting) geometry.dashedRing else geometry.solidRing,
                )
                if (severity == ChipSeverity.Error) {
                    val dotRadius = (geometry.diameter * 0.11f).coerceAtLeast(2.4f)
                    val dotCenter = Offset(geometry.diameter - dotRadius * 1.4f, dotRadius * 1.4f)
                    drawCircle(color = ChipBackground, radius = dotRadius * 1.35f, center = dotCenter)
                    drawCircle(color = accent, radius = dotRadius, center = dotCenter)
                }
            }
        }
    }
}

private data class BadgeRingGeometry(
    val diameter: Float,
    val innerDiameter: Float,
    val ringTopLeft: Offset,
    val ringSize: Size,
    val solidRing: Stroke,
    val dashedRing: Stroke,
)

private fun buildBadgeRingGeometry(diameter: Float): BadgeRingGeometry {
    val ringWidth = (diameter * 0.085f).coerceAtLeast(1.8f)
    val ringInset = ringWidth * 0.9f
    val ringTopLeft = Offset(ringInset, ringInset)
    val ringDiameter = (diameter - ringInset * 2f).coerceAtLeast(1f)
    val innerDiameter = (diameter - ringWidth * 3.1f).coerceAtLeast(1f)
    val ringSize = Size(ringDiameter, ringDiameter)
    // Exact integer number of dashes around circumference with Butt caps so Waiting is
    // clearly distinct from Ready/Connected even in greyscale and has no visible seam at 0 degrees.
    val circumference = (Math.PI * ringDiameter).toFloat()
    val dashPeriod = circumference / 10f
    val dash = dashPeriod * 0.54f
    val gap = dashPeriod * 0.46f

    return BadgeRingGeometry(
        diameter = diameter,
        innerDiameter = innerDiameter,
        ringTopLeft = ringTopLeft,
        ringSize = ringSize,
        solidRing = Stroke(width = ringWidth, cap = StrokeCap.Round),
        dashedRing = Stroke(
            width = ringWidth,
            cap = StrokeCap.Butt,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(dash, gap), 0f),
        ),
    )
}
