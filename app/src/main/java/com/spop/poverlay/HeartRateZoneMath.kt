package com.spop.poverlay

import kotlin.math.roundToInt

/** Zone boundaries as a percentage of maximum heart rate: 1-2, 2-3, 3-4, 4-5. */
private val ZoneBoundaryPercents = listOf(60, 70, 80, 90)

/**
 * Called after the boundary at [anchorIndex] was edited, with the boundaries [before] and [after]
 * the edit. If that boundary did not change (a box was only tapped), nothing is recalculated.
 * Otherwise every other boundary is recalculated from it at 60/70/80/90% of max heart rate.
 */
internal fun fillZoneBoundaries(before: List<Int?>, after: List<Int?>, anchorIndex: Int): List<Int?> {
    if (before.size != ZoneBoundaryPercents.size || after.size != before.size) return after
    if (before.getOrNull(anchorIndex) == after.getOrNull(anchorIndex)) return after
    val anchor = after.getOrNull(anchorIndex)?.takeIf { it > 0 } ?: return after
    val anchorPercent = ZoneBoundaryPercents[anchorIndex]
    // anchor * percent / anchorPercent is the same as max HR * percent, without rounding error
    // (115 at 60% gives exactly 172.5 at 90%, which rounds up).
    return ZoneBoundaryPercents.mapIndexed { index, percent ->
        if (index == anchorIndex) anchor else (anchor * percent / anchorPercent.toDouble()).roundToInt()
    }
}
