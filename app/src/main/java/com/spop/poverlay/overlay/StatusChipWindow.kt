package com.spop.poverlay.overlay

import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.Icon
import androidx.compose.material.Surface
import androidx.compose.material.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.spop.poverlay.Appearance
import com.spop.poverlay.ui.theme.LocalAppearance
import com.spop.poverlay.ui.theme.greyscale
import com.spop.poverlay.util.disableAnimations
import timber.log.Timber
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

// Palette tuned for crisp contrast over both light Peloton class video and dark UI chrome.
// Semantic rule: emerald green means an app or watch is actively connected; neutral white/grey
// means healthy and ready with zero clients linked yet.
private val ChipBackground = Color(0xEB0F172A)
private val ChipBorderNeutral = Color(0x55384B61)
private val ChipDividerColor = Color(0x66475E78)
private val ChipBadgeOuterRim = Color(0xBF090E14)
private val ChipIconTint = Color(0xFFB4C2D1)
private val SeverityReadyColor = Color(0xFFE2E8F0)      // Neutral crisp white/slate (ready, 0 linked)
private val SeverityMutedColor = Color(0xFF94A3B8)      // Subtle muted slate for idle radios / 0 count
private val SeverityConnectedColor = Color(0xFF22C55E)  // Emerald green (actively connected!)
private val SeverityWaitingColor = Color(0xFFFBBF24)    // Starting/waiting amber
private val SeverityErrorColor = Color(0xFFFB7185)      // Error/permission coral-red
private val HeartRateLiveColor = Color(0xFFFB7185)      // Coral heart for live BPM

private const val DefaultTopMarginDp = 12f
private const val MinDragSlopDp = 12f

// Peloton's bottom-center "P" button is ~48 dp; the collapsed "G" emblem is 3/4 scale (36 dp)
// centered inside a 52 dp touch target matching the expanded chip height for sweaty-finger accuracy.
internal val CollapsedBadgeVisualDp = 36.dp
internal val StatusChipTouchHeightDp = 52.dp

/**
 * Floating WindowManager controller for the headless Grupetto status chip.
 *
 * Dragging runs completely outside Compose via [StatusChipContainerView] + [WindowManager.updateViewLayout]
 * so pointer motion never triggers Compose recompositions and never conflicts with tap handlers.
 */
internal class StatusChipWindow(
    private val context: Context,
    private val owner: LifecycleOwner,
    private val savedStateOwner: SavedStateRegistryOwner,
    initialCollapsed: Boolean,
    initialXFraction: Float,
    initialYFraction: Float?,
    private val onCollapsedChanged: (Boolean) -> Unit,
    private val onPositionChanged: (Float, Float) -> Unit,
    private val onOpenSettings: () -> Unit,
) : AutoCloseable {
    private val manager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var container: StatusChipContainerView? = null
    private var composeView: ComposeView? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var closed = false

    private var savedCenterXFraction: Float = initialXFraction.coerceIn(0f, 1f)
    private var savedCenterYFraction: Float? = initialYFraction?.coerceIn(0f, 1f)
    private var isDragging = false
    private var dragStartX = 0
    private var dragStartY = 0
    private var dragScreenW = 0
    private var dragScreenH = 0
    private var pendingReveal = false

    // Only discrete status/collapse/greyscale changes trigger Compose recomposition.
    private var snapshot by mutableStateOf(
        StatusChipSnapshot(
            bikeIcon = StatusChipIcon.Bike,
            bikeLabel = "Bike…",
            bikeSeverity = ChipSeverity.Waiting,
            connectedCount = 0,
            radios = emptyList(),
            heartRate = null,
            overall = ChipSeverity.Waiting,
        )
    )
    private var collapsed by mutableStateOf(initialCollapsed)
    private var greyscale by mutableStateOf(false)
    private var liveHrBpm by mutableStateOf<Int?>(null)
    private var currentOverlayAlpha = 1f

    private val observer = LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_DESTROY) close()
    }

    init {
        owner.lifecycle.addObserver(observer)
    }

    fun updateLiveHeartRate(bpm: Int?) {
        if (closed) return
        if (liveHrBpm != bpm) liveHrBpm = bpm
    }

    fun update(
        visible: Boolean,
        newSnapshot: StatusChipSnapshot,
        newAppearance: Appearance,
        newCollapsed: Boolean? = null,
    ) {
        if (closed) return
        if (snapshot != newSnapshot) snapshot = newSnapshot
        if (greyscale != newAppearance.greyscale) greyscale = newAppearance.greyscale
        currentOverlayAlpha = newAppearance.overlayAlpha
        if (newCollapsed != null && collapsed != newCollapsed) collapsed = newCollapsed

        // StatusChipHost already gates [visible] on canDrawOverlaysState; re-check Settings only on attach().
        if (!visible || !owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            hide()
            return
        }

        if (container == null) {
            attach()
        } else if (!pendingReveal) {
            applyWindowAlpha()
        }
    }

    fun refreshBounds() {
        if (closed) return
        container?.post {
            if (!closed) repositionFromSaved()
        }
    }

    private fun toggleCollapsed() {
        // Capture actual visible window center right before toggling so collapsing/expanding
        // lands dead-center over where the chip was, even if clamped near a screen edge.
        val host = container
        val params = layoutParams
        val next = !collapsed
        if (host != null && params != null && host.width > 0 && host.height > 0) {
            val (sw, sh) = screenDimensionsPx()
            val (cx, cy) = StatusChipPosition.toSavedFractions(
                x = params.x,
                y = params.y,
                screenWidthPx = sw,
                screenHeightPx = sh,
                chipWidthPx = host.width,
                chipHeightPx = host.height,
            )
            savedCenterXFraction = cx
            savedCenterYFraction = cy
            if (next) {
                // Collapsed touch target is fixed at 52x52 dp: position before flipping state
                // so there is zero 1-frame jump to the expanded chip's left edge.
                val collapsedPx = (StatusChipTouchHeightDp.value * context.resources.displayMetrics.density).roundToInt()
                val defaultTopPx = (DefaultTopMarginDp * context.resources.displayMetrics.density).roundToInt()
                val target = StatusChipPosition.computeWindowPosition(
                    screenWidthPx = sw,
                    screenHeightPx = sh,
                    chipWidthPx = collapsedPx,
                    chipHeightPx = collapsedPx,
                    centerXFraction = cx,
                    centerYFraction = cy,
                    defaultTopMarginPx = defaultTopPx,
                )
                params.x = target.x
                params.y = target.y
                safeUpdateLayout(host, params)
            } else {
                // Expanded width depends on active modules: hide for the layout frame and
                // reveal atomically once measured and centered.
                pendingReveal = true
                params.alpha = 0f
                safeUpdateLayout(host, params)
            }
        }
        collapsed = next
        onCollapsedChanged(next)
    }

    private fun attach() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(context)) {
            return
        }
        val (screenW, screenH) = screenDimensionsPx()
        val density = context.resources.displayMetrics.density
        val defaultTopPx = (DefaultTopMarginDp * density).roundToInt()
        val touchHeight = StatusChipTouchHeightDp.value
        val initialEstimateW = (if (collapsed) touchHeight else 280f) * density
        val initialEstimateH = touchHeight * density
        val initialBounds = StatusChipPosition.computeWindowPosition(
            screenWidthPx = screenW,
            screenHeightPx = screenH,
            chipWidthPx = initialEstimateW.roundToInt(),
            chipHeightPx = initialEstimateH.roundToInt(),
            centerXFraction = savedCenterXFraction,
            centerYFraction = savedCenterYFraction,
            defaultTopMarginPx = defaultTopPx,
        )

        val layoutType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_SYSTEM_ALERT
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            layoutType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = initialBounds.x
            y = initialBounds.y
            // Start invisible until first measured layout positions the real width cleanly.
            alpha = 0f
            title = "Grupetto status chip"
            disableAnimations()
        }
        pendingReveal = true

        val content = ComposeView(context).apply {
            setViewTreeLifecycleOwner(owner)
            setViewTreeSavedStateRegistryOwner(savedStateOwner)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent {
                val isGreyscale = greyscale
                CompositionLocalProvider(LocalAppearance provides Appearance(greyscale = isGreyscale)) {
                    StatusChipContent(
                        snapshot = snapshot,
                        collapsed = collapsed,
                        liveBpmProvider = { liveHrBpm },
                        onToggleCollapsed = ::toggleCollapsed,
                        onOpenSettings = onOpenSettings,
                    )
                }
            }
        }

        val host = StatusChipContainerView(
            context = context,
            onDragStart = {
                isDragging = true
                dragStartX = params.x
                dragStartY = params.y
                val (sw, sh) = screenDimensionsPx()
                dragScreenW = sw
                dragScreenH = sh
            },
            onDragDelta = { dx, dy ->
                val v = container ?: return@StatusChipContainerView
                val clamped = StatusChipPosition.clampDragPosition(
                    targetX = (dragStartX + dx).roundToInt(),
                    targetY = (dragStartY + dy).roundToInt(),
                    screenWidthPx = dragScreenW,
                    screenHeightPx = dragScreenH,
                    chipWidthPx = v.width,
                    chipHeightPx = v.height,
                )
                if (params.x != clamped.x || params.y != clamped.y) {
                    params.x = clamped.x
                    params.y = clamped.y
                    safeUpdateLayout(v, params)
                }
            },
            onDragFinished = {
                isDragging = false
                val v = container ?: return@StatusChipContainerView
                val (xf, yf) = StatusChipPosition.toSavedFractions(
                    x = params.x,
                    y = params.y,
                    screenWidthPx = dragScreenW,
                    screenHeightPx = dragScreenH,
                    chipWidthPx = v.width,
                    chipHeightPx = v.height,
                )
                savedCenterXFraction = xf
                savedCenterYFraction = yf
                onPositionChanged(xf, yf)
            },
        ).apply {
            // Compose resolves ViewTreeLifecycleOwner / SavedStateRegistryOwner from the root
            // window ViewGroup when attaching; set both on the container as well as ComposeView.
            setViewTreeLifecycleOwner(owner)
            setViewTreeSavedStateRegistryOwner(savedStateOwner)
            addView(content)
            addOnLayoutChangeListener { view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
                val newW = right - left
                val newH = bottom - top
                val oldW = oldRight - oldLeft
                val oldH = oldBottom - oldTop
                if (!isDragging && newW > 0 && newH > 0 && (pendingReveal || newW != oldW || newH != oldH)) {
                    view.post {
                        if (!closed && !isDragging) repositionFromSaved(reveal = pendingReveal)
                    }
                }
            }
        }

        try {
            manager.addView(host, params)
            container = host
            composeView = content
            layoutParams = params
        } catch (e: RuntimeException) {
            // Permission may have been revoked between check and addView (BadTokenException / SecurityException).
            Timber.w(e, "Could not attach headless status chip overlay")
            runCatching { content.disposeComposition() }
            container = null
            composeView = null
            layoutParams = null
        }
    }

    private fun applyWindowAlpha() {
        val host = container ?: return
        val params = layoutParams ?: return
        if (params.alpha != currentOverlayAlpha) {
            params.alpha = currentOverlayAlpha
            safeUpdateLayout(host, params)
        }
    }

    private fun repositionFromSaved(widthPx: Int? = null, heightPx: Int? = null, reveal: Boolean = false) {
        val host = container ?: return
        val params = layoutParams ?: return
        val w = widthPx ?: host.width
        val h = heightPx ?: host.height
        if (w <= 0 || h <= 0) return
        val (sw, sh) = screenDimensionsPx()
        val defaultTopPx = (DefaultTopMarginDp * context.resources.displayMetrics.density).roundToInt()
        val target = StatusChipPosition.computeWindowPosition(
            screenWidthPx = sw,
            screenHeightPx = sh,
            chipWidthPx = w,
            chipHeightPx = h,
            centerXFraction = savedCenterXFraction,
            centerYFraction = savedCenterYFraction,
            defaultTopMarginPx = defaultTopPx,
        )
        val revealing = reveal && pendingReveal
        if (revealing) pendingReveal = false
        val needsAlphaUpdate = revealing && params.alpha != currentOverlayAlpha
        if (params.x != target.x || params.y != target.y || needsAlphaUpdate) {
            params.x = target.x
            params.y = target.y
            if (revealing) params.alpha = currentOverlayAlpha
            safeUpdateLayout(host, params)
        }
    }

    private fun safeUpdateLayout(view: View, params: WindowManager.LayoutParams) {
        if (closed || !view.isAttachedToWindow) return
        runCatching { manager.updateViewLayout(view, params) }
            .onFailure { Timber.w(it, "Failed to update headless status chip layout") }
    }

    private fun screenDimensionsPx(): Pair<Int, Int> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = manager.currentWindowMetrics.bounds
            bounds.width() to bounds.height()
        } else {
            val metrics = context.resources.displayMetrics
            metrics.widthPixels to metrics.heightPixels
        }
    }

    private fun hide() {
        val host = container
        val content = composeView
        container = null
        composeView = null
        layoutParams = null
        isDragging = false
        pendingReveal = false
        if (host != null && host.isAttachedToWindow) {
            runCatching { manager.removeViewImmediate(host) }
                .onFailure { Timber.w(it, "Failed to remove headless status chip view") }
        }
        runCatching { content?.disposeComposition() }
    }

    override fun close() {
        if (closed) return
        closed = true
        hide()
        owner.lifecycle.removeObserver(observer)
    }
}

/**
 * Intercepts drag gestures past a sweaty-finger touch slop (`max(scaledTouchSlop, 12 dp)`) so
 * dragging works from anywhere on the chip without firing child Compose tap actions on release
 * and without jumping when crossing the slop threshold.
 */
private class StatusChipContainerView(
    context: Context,
    private val onDragStart: () -> Unit,
    private val onDragDelta: (Float, Float) -> Unit,
    private val onDragFinished: () -> Unit,
) : FrameLayout(context) {
    private val touchSlop = max(
        ViewConfiguration.get(context).scaledTouchSlop.toFloat(),
        MinDragSlopDp * context.resources.displayMetrics.density,
    )
    private var downRawX = 0f
    private var downRawY = 0f
    private var dragOriginRawX = 0f
    private var dragOriginRawY = 0f
    private var activePointerId = MotionEvent.INVALID_POINTER_ID
    private var dragging = false

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activePointerId = ev.getPointerId(0)
                downRawX = ev.rawX
                downRawY = ev.rawY
                dragging = false
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && ev.pointerCount == 1 && ev.getPointerId(0) == activePointerId &&
                    hypot(ev.rawX - downRawX, ev.rawY - downRawY) > touchSlop
                ) {
                    dragging = true
                    // Anchor deltas from the threshold crossing point so the chip never jumps.
                    dragOriginRawX = ev.rawX
                    dragOriginRawY = ev.rawY
                    onDragStart()
                    return true
                }
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                // Multi-touch cancels any pending drag so lifting the primary finger cannot jump.
                if (dragging) {
                    dragging = false
                    activePointerId = MotionEvent.INVALID_POINTER_ID
                    onDragFinished()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
                activePointerId = MotionEvent.INVALID_POINTER_ID
            }
        }
        return dragging
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                if (dragging && event.pointerCount == 1 && event.getPointerId(0) == activePointerId) {
                    onDragDelta(event.rawX - dragOriginRawX, event.rawY - dragOriginRawY)
                    return true
                }
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP,
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragging) {
                    dragging = false
                    activePointerId = MotionEvent.INVALID_POINTER_ID
                    onDragFinished()
                    return true
                }
            }
        }
        return super.onTouchEvent(event)
    }
}

internal fun severityColor(severity: ChipSeverity): Color = when (severity) {
    ChipSeverity.Ready -> SeverityReadyColor
    ChipSeverity.Connected -> SeverityConnectedColor
    ChipSeverity.Waiting -> SeverityWaitingColor
    ChipSeverity.Error -> SeverityErrorColor
}

@Composable
internal fun StatusChipContent(
    snapshot: StatusChipSnapshot,
    collapsed: Boolean,
    liveBpmProvider: () -> Int? = { snapshot.heartRate?.bpm },
    onToggleCollapsed: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    if (collapsed) {
        CollapsedGrupettoBadge(
            severity = snapshot.overall,
            connectedCount = snapshot.connectedCount,
            onExpand = onToggleCollapsed,
        )
    } else {
        ExpandedStatusChip(
            snapshot = snapshot,
            liveBpmProvider = liveBpmProvider,
            onCollapse = onToggleCollapsed,
            onOpenSettings = onOpenSettings,
        )
    }
}

@Composable
private fun CollapsedGrupettoBadge(
    severity: ChipSeverity,
    connectedCount: Int,
    onExpand: () -> Unit,
) {
    val stateLabel = when (severity) {
        ChipSeverity.Connected -> "$connectedCount connected"
        ChipSeverity.Ready -> "ready, none connected"
        ChipSeverity.Waiting -> "waiting for bike"
        ChipSeverity.Error -> "attention needed"
    }
    Box(
        modifier = Modifier
            .size(StatusChipTouchHeightDp)
            .greyscale()
            .semantics { contentDescription = "Grupetto status: $stateLabel. Tap to expand." }
            .clickable(onClickLabel = "Expand status chip", onClick = onExpand),
        contentAlignment = Alignment.Center,
    ) {
        Box(contentAlignment = Alignment.Center) {
            StylizedGrupettoEmblem(
                severity = severity,
                size = CollapsedBadgeVisualDp,
            )
            // Crisp count badge at bottom-right when connected (zero false green when 0 linked).
            if (severity == ChipSeverity.Connected && connectedCount > 0) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .size(16.dp)
                        .background(ChipBackground, CircleShape)
                        .padding(1.5.dp)
                        .background(SeverityConnectedColor, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (connectedCount > 9) "9+" else "$connectedCount",
                        color = Color(0xFF052E16),
                        fontSize = 9.sp,
                        lineHeight = 10.sp,
                        fontWeight = FontWeight.ExtraBold,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun ExpandedStatusChip(
    snapshot: StatusChipSnapshot,
    liveBpmProvider: () -> Int?,
    onCollapse: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val overallAccent = severityColor(snapshot.overall)
    val borderColor = if (snapshot.overall == ChipSeverity.Error) {
        overallAccent.copy(alpha = 0.65f)
    } else {
        ChipBorderNeutral
    }
    Surface(
        modifier = Modifier
            .height(StatusChipTouchHeightDp)
            .greyscale(),
        shape = RoundedCornerShape(16.dp),
        color = ChipBackground,
        border = BorderStroke(1.dp, borderColor),
        elevation = 4.dp,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Left/main sibling region: minimize bar + G + Bike status + ⇅ count pill + enabled radio icons + live HR.
            Row(
                modifier = Modifier
                    .height(StatusChipTouchHeightDp)
                    .semantics { contentDescription = "Grupetto status. Tap to collapse." }
                    .clickable(onClickLabel = "Collapse status chip", onClick = onCollapse)
                    .padding(start = 8.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    // Non-directional minimize bar ("−") matches centered inward collapse cleanly.
                    Canvas(modifier = Modifier.size(width = 14.dp, height = 14.dp)) {
                        val stroke = 2.2.dp.toPx()
                        val y = size.height / 2f
                        drawLine(
                            color = ChipIconTint,
                            start = Offset(1.dp.toPx(), y),
                            end = Offset(size.width - 1.dp.toPx(), y),
                            strokeWidth = stroke,
                            cap = StrokeCap.Round,
                        )
                    }
                    StylizedGrupettoEmblem(
                        severity = snapshot.overall,
                        size = 24.dp,
                    )
                }

                // 1. Bike / Tread sensor status (emerald ✓ when reading, amber when waiting, coral on error).
                BikeStatusItem(
                    icon = snapshot.bikeIcon,
                    label = snapshot.bikeLabel,
                    severity = snapshot.bikeSeverity,
                )

                // 2. Enabled radios: per-radio emerald pill ([ icon ⇅N ]) when linked, muted icon when idle.
                ConnectionRadiosItem(
                    radios = snapshot.radios,
                )

                // 3. Live heart rate BPM when flowing (or connecting / permission error).
                snapshot.heartRate?.let { hr ->
                    HeartRateStatusItem(hr, liveBpmProvider)
                }
            }

            // 17 dp non-interactive dead-zone buffer (8 dp + 1 dp divider + 8 dp) separating
            // the collapse tap zone from the isolated Settings button for sweaty-finger safety.
            Spacer(Modifier.width(8.dp))
            Box(
                Modifier
                    .width(1.dp)
                    .height(28.dp)
                    .background(ChipDividerColor)
            )
            Spacer(Modifier.width(8.dp))

            // Isolated right sibling region (52 x 52 dp): sole Settings entry point.
            Box(
                modifier = Modifier
                    .size(StatusChipTouchHeightDp)
                    .clickable(onClickLabel = "Open Grupetto settings", onClick = onOpenSettings),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Filled.Settings,
                    contentDescription = "Open Grupetto settings",
                    tint = ChipIconTint,
                    modifier = Modifier.size(22.dp),
                )
            }
        }
    }
}

@Composable
private fun BikeStatusItem(
    icon: StatusChipIcon,
    label: String,
    severity: ChipSeverity,
) {
    val color = severityColor(severity)
    Row(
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
            maxLines = 1,
        )
    }
}

@Composable
private fun ConnectionRadiosItem(
    radios: List<StatusChipRadio>,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        // Each enabled radio renders its own emerald green bubble ([ icon ⇅N ]) when clients are
        // actively linked on that transport, or a muted icon when ready/idle (no pill, no 0).
        radios.forEach { radio ->
            val isLinked = radio.severity == ChipSeverity.Connected && radio.clientCount > 0
            val tint = when (radio.severity) {
                ChipSeverity.Connected -> SeverityConnectedColor
                ChipSeverity.Ready -> SeverityMutedColor
                ChipSeverity.Waiting -> SeverityWaitingColor
                ChipSeverity.Error -> SeverityErrorColor
            }
            Row(
                modifier = if (isLinked) {
                    Modifier
                        .background(SeverityConnectedColor.copy(alpha = 0.18f), RoundedCornerShape(999.dp))
                        .padding(horizontal = 7.dp, vertical = 2.dp)
                } else {
                    Modifier
                },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Icon(
                    imageVector = moduleIconVector(radio.icon),
                    contentDescription = radio.label,
                    tint = tint,
                    modifier = Modifier.size(15.dp),
                )
                if (isLinked) {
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
    }
}

@Composable
private fun HeartRateStatusItem(hr: StatusChipHeartRate, liveBpmProvider: () -> Int?) {
    val bpm = liveBpmProvider() ?: hr.bpm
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
    StatusChipIcon.HeartRate -> Icons.Filled.Favorite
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

/**
 * Stylized Concept #2 ("Ring Speed-Slash") geometric "G" emblem inspired by Peloton's slashed "P".
 * Uses pre-built remembered Paths and Strokes (zero per-frame allocations) at both 36 dp and 24 dp.
 *
 * Non-color cues for greyscale / color-blind clarity:
 * - Go / Connected: solid full outer ring + speed-slash
 * - Waiting: dashed outer ring + speed-slash
 * - Error: solid outer ring + speed-slash + top-right corner alert dot
 */
@Composable
private fun StylizedGrupettoEmblem(
    severity: ChipSeverity,
    size: Dp,
) {
    val accent = severityColor(severity)
    val density = LocalDensity.current
    val geometry = remember(density, size) {
        with(density) { buildEmblemGeometry(size.toPx()) }
    }
    Canvas(modifier = Modifier.size(size)) {
        val radius = geometry.diameter / 2f
        val center = Offset(radius, radius)

        // Subtle dark outer halo keeps the badge crisp over bright Peloton studio backgrounds.
        drawCircle(color = ChipBadgeOuterRim, radius = radius, center = center)
        drawCircle(color = ChipBackground, radius = radius * 0.94f, center = center)
        drawCircle(color = accent.copy(alpha = 0.12f), radius = radius * 0.88f, center = center)

        // Outer status ring (solid for Go/Error, dashed for Waiting).
        drawArc(
            color = accent,
            startAngle = 0f,
            sweepAngle = 360f,
            useCenter = false,
            topLeft = geometry.ringTopLeft,
            size = geometry.ringSize,
            style = if (severity == ChipSeverity.Waiting) geometry.dashedRing else geometry.solidRing,
        )

        // Bold ~12-degree forward-slanted geometric G.
        drawPath(path = geometry.glyphPath, color = accent)

        // Tapered diagonal speed-slash slicing cleanly through lower-left ring and top-left G curve.
        drawPath(path = geometry.slashPath, color = ChipBackground)

        // Error alert dot at top-right rim kept strictly inside Canvas bounds (zero edge clipping).
        if (severity == ChipSeverity.Error) {
            val dotRadius = (geometry.diameter * 0.11f).coerceAtLeast(2.4f)
            val dotCenter = Offset(geometry.diameter - dotRadius * 1.4f, dotRadius * 1.4f)
            drawCircle(color = ChipBackground, radius = dotRadius * 1.35f, center = dotCenter)
            drawCircle(color = accent, radius = dotRadius, center = dotCenter)
        }
    }
}

private data class EmblemGeometry(
    val diameter: Float,
    val ringTopLeft: Offset,
    val ringSize: Size,
    val solidRing: Stroke,
    val dashedRing: Stroke,
    val glyphPath: Path,
    val slashPath: Path,
)

/**
 * Builds the Concept #2 ("Ring Speed-Slash") italic geometric G and tapered diagonal cut in
 * normalized [0..1] coordinates scaled to [diameter].
 */
private fun buildEmblemGeometry(diameter: Float): EmblemGeometry {
    val ringWidth = (diameter * 0.068f).coerceAtLeast(1.5f)
    val ringInset = ringWidth * 1.1f
    val ringTopLeft = Offset(ringInset, ringInset)
    val ringDiameter = diameter - ringInset * 2f
    val ringSize = Size(ringDiameter, ringDiameter)
    // Exact integer number of dashes around circumference with Butt caps so Waiting is
    // clearly distinct from Go even in greyscale and has no visible seam at 0 degrees.
    val circumference = (Math.PI * ringDiameter).toFloat()
    val dashPeriod = circumference / 10f
    val dash = dashPeriod * 0.54f
    val gap = dashPeriod * 0.46f

    fun x(nx: Float) = nx * diameter
    fun y(ny: Float) = ny * diameter

    // Bold ~12-degree forward-slanted geometric "G" matching Concept #2 proportions.
    val glyph = Path().apply {
        // Outer silhouette starting at top-right end of upper bar, tracing counter-clockwise
        // around top-left -> bottom-left -> bottom-right -> right leg -> middle bar -> inner cavity.
        moveTo(x(0.755f), y(0.410f))
        lineTo(x(0.775f), y(0.345f))
        cubicTo(x(0.790f), y(0.285f), x(0.750f), y(0.245f), x(0.675f), y(0.245f))
        lineTo(x(0.425f), y(0.245f))
        cubicTo(x(0.345f), y(0.245f), x(0.305f), y(0.288f), x(0.288f), y(0.355f))
        lineTo(x(0.228f), y(0.635f))
        cubicTo(x(0.212f), y(0.708f), x(0.252f), y(0.755f), x(0.335f), y(0.755f))
        lineTo(x(0.688f), y(0.755f))
        lineTo(x(0.756f), y(0.468f))
        lineTo(x(0.495f), y(0.468f))
        lineTo(x(0.472f), y(0.562f))
        lineTo(x(0.606f), y(0.562f))
        lineTo(x(0.586f), y(0.648f))
        lineTo(x(0.390f), y(0.648f))
        cubicTo(x(0.356f), y(0.648f), x(0.344f), y(0.628f), x(0.352f), y(0.592f))
        lineTo(x(0.398f), y(0.392f))
        cubicTo(x(0.406f), y(0.358f), x(0.424f), y(0.346f), x(0.456f), y(0.346f))
        lineTo(x(0.626f), y(0.346f))
        cubicTo(x(0.654f), y(0.346f), x(0.664f), y(0.360f), x(0.658f), y(0.388f))
        lineTo(x(0.652f), y(0.410f))
        close()
    }

    // Tapered diagonal negative-space speed-slash cutting from lower-left through the outer ring
    // (~7:40-8:10, r = 0.466 strictly outside ring edge 0.459 and inside disc 0.470) up across
    // the G spine and top bar to a razor point slicing into the inner edge of the upper-right ring.
    val slash = Path().apply {
        moveTo(x(0.074f), y(0.690f))
        lineTo(x(0.143f), y(0.800f))
        lineTo(x(0.730f), y(0.148f))
        close()
    }

    return EmblemGeometry(
        diameter = diameter,
        ringTopLeft = ringTopLeft,
        ringSize = ringSize,
        solidRing = Stroke(width = ringWidth, cap = StrokeCap.Round),
        dashedRing = Stroke(
            width = ringWidth,
            cap = StrokeCap.Butt,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(dash, gap), 0f),
        ),
        glyphPath = glyph,
        slashPath = slash,
    )
}
