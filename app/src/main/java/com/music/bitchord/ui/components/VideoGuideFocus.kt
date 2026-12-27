package com.music.bitchord.ui.components

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/**
 * A spotlight target is only usable when its centre lies inside
 * the overlay: a row the scrolling page composed below the fold
 * reports non-null bounds, so null alone is not the trap test —
 * offscreen bounds trap exactly the same way (Lucy/Sophi, #58).
 */
internal fun guideTargetReachable(
    localTarget: Rect?,
    overlaySize: IntSize,
): Boolean {
    if (localTarget == null) return false
    if (overlaySize.width <= 0 || overlaySize.height <= 0) return false
    val centre = localTarget.center
    return centre.x >= 0f && centre.x <= overlaySize.width &&
        centre.y >= 0f && centre.y <= overlaySize.height
}

/**
 * Caption Y (overlay-local px) from the actual window height and
 * the measured caption height — never a fixed midpoint: in a
 * short split-screen window a fixed guess put the caption below
 * the fold while the spotlight stayed reachable (Lucy, #65).
 * Below the target when it fully fits there, above when it fully
 * fits there, otherwise whichever side has more room, clamped
 * inside [marginPx, height - marginPx - captionHeight] so the
 * whole caption stays visible; a caption taller than the window
 * pins to the top margin (readable start, never offscreen).
 */
internal fun guideCaptionY(
    localTarget: Rect,
    overlayHeightPx: Int,
    captionHeightPx: Int,
    marginPx: Float = 24f,
    gapPx: Float = 56f,
): Float {
    if (overlayHeightPx <= 0) return marginPx
    val height = overlayHeightPx.toFloat()
    val caption = captionHeightPx.coerceAtLeast(0).toFloat()
    val maxY = (height - marginPx - caption).coerceAtLeast(marginPx)
    val belowY = localTarget.bottom + gapPx
    if (belowY + caption <= height - marginPx) return belowY.coerceIn(marginPx, maxY)
    val aboveY = localTarget.top - gapPx - caption
    if (aboveY >= marginPx) return aboveY.coerceIn(marginPx, maxY)
    val roomBelow = height - marginPx - belowY
    val roomAbove = localTarget.top - gapPx - marginPx
    val preferred = if (roomBelow >= roomAbove) belowY else aboveY
    return preferred.coerceIn(marginPx, maxY)
}

/**
 * Focus mode for the Video guide walkthrough (Bani, 26 Dec 2026):
 * the whole screen greys out except [target] (window coordinates),
 * a hand tap animates on it, and every touch is swallowed except a
 * tap on the target itself, which fires [onTargetTap]. No Skip, no
 * Back affordance — the caller also swallows Back while this is up.
 * TalkBack gets the caption plus a click action for the target.
 */
@Composable
fun VideoGuideFocusOverlay(
    target: Rect?,
    caption: String,
    onTargetTap: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    var origin = Offset.Zero
    val transition = rememberInfiniteTransition(label = "guideHand")
    val pulse by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(700), RepeatMode.Reverse),
        label = "guideHandPulse",
    )
    val primary = MaterialTheme.colorScheme.primary
    // Safe recovery: if the target never becomes reachable — no
    // bounds at all, or non-null bounds whose centre sits outside
    // the overlay because auto-scroll left the row below the fold
    // (short/landscape viewport, 130% font) — it must not trap the
    // user: every tap swallowed, Back blocked, caption offscreen.
    // After a grace period for normal layout/scroll, the caption
    // stands on its own and any tap advances the step exactly as
    // tapping the target would. The timer restarts whenever the
    // target moves, so a scroll still in flight never trips it;
    // only a target settled unreachable does. The guide stays
    // compulsory; it just cannot dead-end on a bounds failure.
    var overlaySize by remember { mutableStateOf(IntSize.Zero) }
    var captionHeightPx by remember(caption) { mutableStateOf(0) }
    val reachable = guideTargetReachable(target?.translate(-origin), overlaySize)
    var recovery by remember { mutableStateOf(false) }
    LaunchedEffect(target, overlaySize) {
        if (reachable) {
            recovery = false
        } else {
            delay(1500)
            recovery = true
        }
    }
    Box(
        modifier
            .fillMaxSize()
            .onSizeChanged { overlaySize = it }
            .onGloballyPositioned { origin = it.positionInWindow() }
            .semantics {
                contentDescription = caption
                onClick(label = caption) { onTargetTap(); true }
            }
            .pointerInput(target, origin, recovery) {
                detectTapGestures { tap ->
                    val local = target?.translate(-origin)
                    if (recovery) onTargetTap()
                    else if (local != null && local.inflate(12f).contains(tap)) onTargetTap()
                    // Everywhere else: swallowed. Focus means focus.
                }
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val local = target?.translate(-origin)
            val path = Path().apply {
                fillType = PathFillType.EvenOdd
                addRect(Rect(Offset.Zero, size))
                if (local != null) {
                    addRoundRect(
                        RoundRect(
                            rect = local.inflate(6f),
                            cornerRadius = CornerRadius(18f, 18f),
                        ),
                    )
                }
            }
            drawPath(path, Color.Black.copy(alpha = 0.62f))
            if (local != null) {
                drawRoundRect(
                    color = primary,
                    topLeft = local.inflate(6f).topLeft,
                    size = local.inflate(6f).size,
                    cornerRadius = CornerRadius(18f, 18f),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(width = 3f),
                )
            }
        }
        if (recovery) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface,
                contentColor = MaterialTheme.colorScheme.onSurface,
                shadowElevation = 8.dp,
                modifier = Modifier
                    .padding(horizontal = 24.dp, vertical = 96.dp)
                    .widthIn(max = 420.dp)
                    .border(1.dp, primary.copy(alpha = 0.5f), RoundedCornerShape(16.dp)),
            ) {
                Text(caption, style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.padding(16.dp))
            }
        }
        if (target != null && !recovery) {
            val local = target.translate(-origin)
            // Hand tap on the target's lower-right, pulsing in.
            val handSize = 40.dp
            Icon(
                Icons.Rounded.TouchApp,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier
                    .offset {
                        IntOffset(
                            (local.right - with(density) { handSize.toPx() } * 0.55f).roundToInt(),
                            (local.bottom - with(density) { handSize.toPx() } * 0.35f +
                                pulse * 10f).roundToInt(),
                        )
                    }
                    .size(handSize)
                    .graphicsLayer {
                        scaleX = 1f - pulse * 0.18f
                        scaleY = 1f - pulse * 0.18f
                        shadowElevation = 8f
                    },
            )
            // Caption clear of the target, placed by the actual
            // window height and its own measured height (font130
            // included) and clamped inside safe bounds, so a
            // short split-screen/landscape window can never push
            // it offscreen (Lucy, #65). Until first measure, a
            // conservative estimate stands in for one frame.
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface,
                contentColor = MaterialTheme.colorScheme.onSurface,
                shadowElevation = 8.dp,
                modifier = Modifier
                    .onSizeChanged { captionHeightPx = it.height }
                    .offset {
                        val y = guideCaptionY(
                            localTarget = local,
                            overlayHeightPx = overlaySize.height,
                            captionHeightPx =
                                if (captionHeightPx > 0) captionHeightPx else 190,
                        )
                        IntOffset(0, y.roundToInt())
                    }
                    .padding(horizontal = 24.dp)
                    .widthIn(max = 420.dp)
                    .border(
                        1.dp,
                        primary.copy(alpha = 0.5f),
                        RoundedCornerShape(16.dp),
                    ),
            ) {
                Text(
                    caption,
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.padding(16.dp),
                )
            }
        }
    }
}
