package com.spop.poverlay.overlay

import androidx.compose.runtime.Immutable
import com.spop.poverlay.antplus.AntPlusStatus
import com.spop.poverlay.ble.BleTransportState
import com.spop.poverlay.ble.BleTransportStatus
import com.spop.poverlay.dircon.DirConStatus
import com.spop.poverlay.sensor.interfaces.EquipmentStatus
import kotlin.math.roundToInt

/**
 * Rider-facing status severity for the floating Grupetto status chip and collapsed G badge.
 *
 * Design rule: green ([Connected]) means an app or watch is actually receiving data.
 * Healthy-but-idle broadcasting with zero clients is neutral [Ready], never falsely green.
 */
enum class ChipSeverity {
    /** Healthy and ready/listening, with no external receiver linked yet (neutral white/grey). */
    Ready,
    /** Actively connected and exchanging data with at least one watch/app (emerald green). */
    Connected,
    /** Starting up, waiting for bike sensors, or searching for a saved sensor (amber). */
    Waiting,
    /** Hardware, radio, or permission error needing rider attention (coral-red). */
    Error,
}

enum class StatusChipIcon {
    Bike,
    Tread,
    Bluetooth,
    HeartRate,
    Wifi,
    AntPlus,
}

@Immutable
data class StatusChipRadio(
    val icon: StatusChipIcon,
    val label: String,
    val severity: ChipSeverity,
    val clientCount: Int = 0,
)

@Immutable
data class StatusChipHeartRate(
    val bpm: Int?,
    val severity: ChipSeverity,
)

@Immutable
data class StatusChipSnapshot(
    val bikeIcon: StatusChipIcon,
    val bikeLabel: String,
    val bikeSeverity: ChipSeverity,
    val connectedCount: Int,
    val radios: List<StatusChipRadio>,
    val heartRate: StatusChipHeartRate?,
    val overall: ChipSeverity,
)

internal fun buildStatusChipSnapshot(
    isTread: Boolean,
    equipmentStatus: EquipmentStatus?,
    bleEnabled: Boolean,
    hasBlePermissions: Boolean,
    bleStatus: BleTransportStatus,
    dirConEnabled: Boolean,
    dirConStatus: DirConStatus,
    dirConClientCount: Int,
    antSupported: Boolean,
    antEnabled: Boolean,
    antStatus: AntPlusStatus,
    hrBpm: Int?,
    hrConnected: Boolean,
    hrConnecting: Boolean,
    hrHasSavedDevices: Boolean,
    hrManuallyDisconnected: Boolean,
    hrPermissionRequired: Boolean,
): StatusChipSnapshot {
    val equipmentName = if (isTread) "Tread" else "Bike"
    val bikeIcon = if (isTread) StatusChipIcon.Tread else StatusChipIcon.Bike
    val (bikeLabel, bikeSeverity) = when {
        equipmentStatus == null -> "$equipmentName…" to ChipSeverity.Waiting
        equipmentStatus.connected -> "$equipmentName ✓" to ChipSeverity.Connected
        equipmentStatus.standalonePermissionDenied -> "$equipmentName Perm" to ChipSeverity.Error
        equipmentStatus.usbPermissionFor != null -> "$equipmentName USB" to ChipSeverity.Error
        equipmentStatus.terminalError -> "$equipmentName !" to ChipSeverity.Error
        else -> "$equipmentName…" to ChipSeverity.Waiting
    }

    val bleClients = if (bleEnabled && hasBlePermissions) bleStatus.clientCount.coerceAtLeast(0) else 0
    val dirConClients = if (dirConEnabled && dirConStatus == DirConStatus.Listening) {
        dirConClientCount.coerceAtLeast(0)
    } else 0
    val connectedCount = bleClients + dirConClients

    val radios = buildList {
        if (bleEnabled) {
            val severity = when {
                !hasBlePermissions -> ChipSeverity.Error
                bleStatus.state == BleTransportState.Unavailable -> ChipSeverity.Error
                bleClients > 0 -> ChipSeverity.Connected
                bleStatus.state == BleTransportState.Advertising -> ChipSeverity.Ready
                else -> ChipSeverity.Waiting
            }
            add(StatusChipRadio(StatusChipIcon.Bluetooth, "BT", severity, clientCount = bleClients))
        }
        if (dirConEnabled) {
            val severity = when {
                dirConStatus == DirConStatus.Failed -> ChipSeverity.Error
                dirConStatus == DirConStatus.Listening && dirConClients > 0 -> ChipSeverity.Connected
                dirConStatus == DirConStatus.Listening -> ChipSeverity.Ready
                else -> ChipSeverity.Waiting
            }
            add(StatusChipRadio(StatusChipIcon.Wifi, "Wi-Fi", severity, clientCount = dirConClients))
        }
        if (antSupported && antEnabled) {
            // ANT+ is connectionless: broadcasting is Ready (neutral), never claims a linked client.
            val severity = when (antStatus) {
                AntPlusStatus.Broadcasting -> ChipSeverity.Ready
                AntPlusStatus.Unavailable -> ChipSeverity.Error
                AntPlusStatus.Starting, AntPlusStatus.Stopped -> ChipSeverity.Waiting
            }
            add(StatusChipRadio(StatusChipIcon.AntPlus, "ANT+", severity, clientCount = 0))
        }
    }

    val liveBpm = hrBpm?.takeIf { it in 1..255 }
    val heartRate = when {
        hrPermissionRequired -> StatusChipHeartRate(bpm = null, severity = ChipSeverity.Error)
        liveBpm != null -> StatusChipHeartRate(bpm = liveBpm, severity = ChipSeverity.Connected)
        hrConnected -> StatusChipHeartRate(bpm = null, severity = ChipSeverity.Connected)
        hrConnecting || (hrHasSavedDevices && !hrManuallyDisconnected) ->
            StatusChipHeartRate(bpm = null, severity = ChipSeverity.Waiting)
        else -> null
    }

    // HR errors escalate the overall badge to Error, while an unworn/searching optional HR strap
    // stays amber in the expanded chip without forcing the collapsed G badge amber.
    val hasError = bikeSeverity == ChipSeverity.Error ||
        radios.any { it.severity == ChipSeverity.Error } ||
        heartRate?.severity == ChipSeverity.Error
    val hasWaiting = bikeSeverity == ChipSeverity.Waiting ||
        radios.any { it.severity == ChipSeverity.Waiting }

    // Overall collapsed G priority: Error > Waiting > Connected (bike live + 1+ receiver) > Ready.
    val overall = when {
        hasError -> ChipSeverity.Error
        hasWaiting -> ChipSeverity.Waiting
        bikeSeverity == ChipSeverity.Connected && connectedCount > 0 -> ChipSeverity.Connected
        else -> ChipSeverity.Ready
    }

    return StatusChipSnapshot(
        bikeIcon = bikeIcon,
        bikeLabel = bikeLabel,
        bikeSeverity = bikeSeverity,
        connectedCount = connectedCount,
        radios = radios,
        heartRate = heartRate,
        overall = overall,
    )
}

internal data class ChipWindowBounds(val x: Int, val y: Int)

internal object StatusChipPosition {
    /**
     * Converts normalized screen center fractions into clamped top-left window coordinates.
     * Both X and Y track the window center so collapsing and expanding stay anchored dead-center
     * over the chip's location without vertical or horizontal drift.
     */
    fun computeWindowPosition(
        screenWidthPx: Int,
        screenHeightPx: Int,
        chipWidthPx: Int,
        chipHeightPx: Int,
        centerXFraction: Float,
        centerYFraction: Float?,
        defaultTopMarginPx: Int,
    ): ChipWindowBounds {
        val safeScreenW = screenWidthPx.coerceAtLeast(0)
        val safeScreenH = screenHeightPx.coerceAtLeast(0)
        val safeChipW = chipWidthPx.coerceAtLeast(0)
        val safeChipH = chipHeightPx.coerceAtLeast(0)
        val maxX = (safeScreenW - safeChipW).coerceAtLeast(0)
        val maxY = (safeScreenH - safeChipH).coerceAtLeast(0)
        val normX = centerXFraction.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0.5f
        val x = (normX * safeScreenW - safeChipW / 2f).roundToInt().coerceIn(0, maxX)
        val y = if (centerYFraction == null || !centerYFraction.isFinite()) {
            defaultTopMarginPx.coerceIn(0, maxY)
        } else {
            (centerYFraction.coerceIn(0f, 1f) * safeScreenH - safeChipH / 2f)
                .roundToInt()
                .coerceIn(0, maxY)
        }
        return ChipWindowBounds(x = x, y = y)
    }

    fun clampDragPosition(
        targetX: Int,
        targetY: Int,
        screenWidthPx: Int,
        screenHeightPx: Int,
        chipWidthPx: Int,
        chipHeightPx: Int,
    ): ChipWindowBounds {
        val maxX = (screenWidthPx.coerceAtLeast(0) - chipWidthPx.coerceAtLeast(0)).coerceAtLeast(0)
        val maxY = (screenHeightPx.coerceAtLeast(0) - chipHeightPx.coerceAtLeast(0)).coerceAtLeast(0)
        return ChipWindowBounds(
            x = targetX.coerceIn(0, maxX),
            y = targetY.coerceIn(0, maxY),
        )
    }

    fun toSavedFractions(
        x: Int,
        y: Int,
        screenWidthPx: Int,
        screenHeightPx: Int,
        chipWidthPx: Int,
        chipHeightPx: Int,
    ): Pair<Float, Float> {
        val safeScreenW = screenWidthPx.coerceAtLeast(0)
        val safeScreenH = screenHeightPx.coerceAtLeast(0)
        val centerXFraction = if (safeScreenW > 0) {
            ((x + chipWidthPx.coerceAtLeast(0) / 2f) / safeScreenW).coerceIn(0f, 1f)
        } else 0.5f
        val centerYFraction = if (safeScreenH > 0) {
            ((y + chipHeightPx.coerceAtLeast(0) / 2f) / safeScreenH).coerceIn(0f, 1f)
        } else 0f
        return centerXFraction to centerYFraction
    }
}
