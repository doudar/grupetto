package com.spop.poverlay.overlay

/**
 * Progressive disclosure levels for the floating overlay.
 *
 * - [Icon]: Circular Grupetto app icon inside the status ring only (zero live ride metrics).
 * - [Status]: Compact connectivity-only bar/column (bike/tread, BLE, DirCon, ANT+, HR) with zero ride metrics.
 * - [Metrics]: Existing ride metrics overlay (minimized strip or expanded cards/chart).
 */
enum class OverlayLevel(val label: String) {
    Icon("Icon only"),
    Status("Status bar"),
    Metrics("Metrics");

    companion object {
        fun fromName(name: String?): OverlayLevel =
            entries.firstOrNull { it.name == name } ?: Metrics

        fun openLevelFromName(name: String?): OverlayLevel =
            when (fromName(name)) {
                Status -> Status
                Icon, Metrics -> Metrics
            }
    }
}

/**
 * Pure state transitions for the 3-level overlay so dual-app riders get 1-tap `Icon <-> Status`
 * while Grupetto-only riders keep 1-tap `Icon <-> Metrics` and zero surprise on upgrade.
 */
data class OverlayLevelState(
    val level: OverlayLevel = OverlayLevel.Metrics,
    val lastOpenLevel: OverlayLevel = OverlayLevel.Metrics,
) {
    /** Tap the circular Grupetto badge: collapse to Icon, or reopen the last open level. */
    fun onBadgeTap(): OverlayLevelState = when (level) {
        OverlayLevel.Icon -> copy(
            level = lastOpenLevel.takeUnless { it == OverlayLevel.Icon } ?: OverlayLevel.Metrics,
        )
        OverlayLevel.Status, OverlayLevel.Metrics -> OverlayLevelState(
            level = OverlayLevel.Icon,
            lastOpenLevel = level,
        )
    }

    /** Expand from Icon or Status into Metrics. */
    fun onExpandToMetrics(): OverlayLevelState = OverlayLevelState(
        level = OverlayLevel.Metrics,
        lastOpenLevel = OverlayLevel.Metrics,
    )

    /** Collapse from Metrics down to the connectivity-only Status bar. */
    fun onCollapseToStatus(): OverlayLevelState = OverlayLevelState(
        level = OverlayLevel.Status,
        lastOpenLevel = OverlayLevel.Status,
    )

    /** Explicit selection from settings. */
    fun select(target: OverlayLevel): OverlayLevelState = when (target) {
        OverlayLevel.Icon -> copy(level = OverlayLevel.Icon)
        OverlayLevel.Status, OverlayLevel.Metrics -> OverlayLevelState(
            level = target,
            lastOpenLevel = target,
        )
    }
}
