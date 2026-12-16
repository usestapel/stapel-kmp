package stapel.chat.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.foundation.clickable
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import stapel.ui.LocalStapelReduceMotion
import stapel.ui.StapelText
import stapel.ui.StapelTheme
import stapel.ui.rememberTrack
import stapel.ui.stapelString
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/** The bubble geometry: the corner radius, the corner against a neighbour of the same run, the tail. */
internal object BubbleMetrics {
    val Radius: Dp = 18.dp
    val Grouped: Dp = 6.dp
    val Tail: Dp = 7.dp
    val StatusIcon: Dp = 15.dp
    val MaxWidth: Dp = 850.dp
    const val MAX_FRACTION: Float = 0.85f
    val PictureWidth: Dp = 240.dp
}

/** The widest a bubble may be in a list [listWidth] wide: 85 % of it, at most 850 dp. */
internal fun bubbleMaxWidth(listWidth: Dp): Dp = minOf(listWidth * BubbleMetrics.MAX_FRACTION, BubbleMetrics.MaxWidth)

/**
 * The outline of a bubble. The sender's side ("outer": the end for the viewer's, the start for
 * everyone else's, mirrored in right to left) gets the small corner against a neighbour of the same
 * run; the last bubble of a run gets the tail, an S-curve poking [BubbleMetrics.Tail] past the bottom
 * outer corner. The other side keeps the full radius.
 */
internal class BubbleShape(private val mine: Boolean, private val tail: Boolean, private val groupedAbove: Boolean) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val r = with(density) { BubbleMetrics.Radius.toPx() }.coerceAtMost(size.height / 2f)
        val g = with(density) { BubbleMetrics.Grouped.toPx() }
        val t = with(density) { BubbleMetrics.Tail.toPx() }
        val outerRight = mine == (layoutDirection == LayoutDirection.Ltr)
        val outerTop = if (groupedAbove) g else r
        val outerBottom = if (tail) r else g
        val tl = if (outerRight) r else outerTop
        val tr = if (outerRight) outerTop else r
        val br = if (outerRight) outerBottom else r
        val bl = if (outerRight) r else outerBottom
        val w = size.width
        val h = size.height
        val path = Path().apply {
            moveTo(0f, tl)
            arcTo(Rect(0f, 0f, 2 * tl, 2 * tl), 180f, 90f, false)
            lineTo(w - tr, 0f)
            arcTo(Rect(w - 2 * tr, 0f, w, 2 * tr), 270f, 90f, false)
            lineTo(w, h - br)
            if (tail && outerRight) {
                cubicTo(w, h - r * 0.15f, w + t * 0.9f, h - t * 0.35f, w + t, h)
                cubicTo(w + t * 0.45f, h, w - r * 0.15f, h, w - r, h)
            } else {
                arcTo(Rect(w - 2 * br, h - 2 * br, w, h), 0f, 90f, false)
            }
            lineTo(bl, h)
            if (tail && !outerRight) {
                cubicTo(r * 0.15f, h, -t * 0.45f, h, -t, h)
                cubicTo(-t * 0.9f, h - t * 0.35f, 0f, h - r * 0.15f, 0f, h - r)
            } else {
                arcTo(Rect(0f, h - 2 * bl, 2 * bl, h), 90f, 90f, false)
            }
            lineTo(0f, tl)
            close()
        }
        return Outline.Generic(path)
    }
}

/** The bubble's body text style: the body step with a tighter line (1.25×) and a touch of tracking. */
@Composable
internal fun messageTextStyle(): TextStyle {
    val body = StapelTheme.type.body
    return body.copy(lineHeight = body.fontSize * 1.25f, letterSpacing = 0.2.sp)
}

/** The time / status line inside a bubble. */
@Composable
internal fun metaTextStyle(): TextStyle = StapelTheme.type.caption

/**
 * Text with its meta (time, ticks) tucked into the last line when it fits, else on a line of its own
 * at the end. The bubble hugs the text: the width is the widest line (found by measuring the text at
 * the maximum width), not the maximum. With [fill] the block takes the whole width it is given (a
 * bubble whose width a picture or a quote already set), so the meta sits at the bubble's end.
 */
@Composable
internal fun TextWithMeta(text: String, style: TextStyle, color: Color, fill: Boolean, modifier: Modifier = Modifier, meta: @Composable () -> Unit) {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val gap = with(density) { 6.dp.roundToPx() }
    val drop = with(density) { 3.dp.roundToPx() }
    Layout(
        contents = listOf({ BasicText(text, style = style.copy(color = color)) }, meta),
        modifier = modifier,
    ) { (textMeasurables, metaMeasurables), constraints ->
        val metaPlaceable = metaMeasurables.first().measure(Constraints())
        val maxW = if (constraints.hasBoundedWidth) constraints.maxWidth else Constraints.Infinity
        val layout = measurer.measure(AnnotatedString(text), style, constraints = Constraints(maxWidth = maxW))
        var widest = 0f
        for (i in 0 until layout.lineCount) widest = max(widest, layout.getLineRight(i) - layout.getLineLeft(i))
        val fitWidth = (ceil(widest).toInt() + 1).coerceAtMost(maxW).coerceAtLeast(1)
        val textPlaceable = textMeasurables.first().measure(Constraints.fixedWidth(fitWidth))
        val last = layout.lineCount - 1
        val lastWidth = if (last >= 0) ceil(layout.getLineRight(last) - layout.getLineLeft(last)).toInt() else 0
        val inline = lastWidth + gap + metaPlaceable.width <= maxW
        var width = if (inline) max(fitWidth, lastWidth + gap + metaPlaceable.width) else max(fitWidth, metaPlaceable.width)
        if (fill && constraints.hasBoundedWidth) width = max(width, constraints.maxWidth)
        width = width.coerceIn(constraints.minWidth, if (constraints.hasBoundedWidth) constraints.maxWidth else width)
        val metaY = if (inline) textPlaceable.height - metaPlaceable.height + drop else textPlaceable.height
        val height = max(textPlaceable.height, metaY + metaPlaceable.height)
        layout(width, height) {
            textPlaceable.placeRelative(0, 0)
            metaPlaceable.placeRelative(width - metaPlaceable.width, metaY)
        }
    }
}

/** What a bubble's meta line says: edited, time, and for the viewer's messages its delivery. */
internal enum class Delivery { None, Sending, Sent, Read }

/** The meta line: "edited", the time, then a tick (sent), two ticks (read) or the clock (sending). */
@Composable
internal fun MetaLine(time: String, edited: Boolean, delivery: Delivery, color: Color, readColor: Color, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        val style = metaTextStyle()
        if (edited) {
            StapelText(stapel.ui.stapelString(ChatUiStrings.Edited), style = style, color = color)
            Spacer(Modifier.width(4.dp))
        }
        StapelText(time, style = style, color = color)
        when (delivery) {
            Delivery.None -> Unit
            Delivery.Sending -> {
                Spacer(Modifier.width(4.dp))
                SendingClock(color, Modifier.size(BubbleMetrics.StatusIcon))
            }
            Delivery.Sent -> {
                Spacer(Modifier.width(3.dp))
                ChatGlyph(ChatIconIds.Check, color, size = BubbleMetrics.StatusIcon, contentDescription = stapel.ui.stapelString(ChatUiStrings.StatusSent))
            }
            Delivery.Read -> {
                Spacer(Modifier.width(3.dp))
                ChatGlyph(ChatIconIds.CheckDouble, readColor, size = BubbleMetrics.StatusIcon, contentDescription = stapel.ui.stapelString(ChatUiStrings.StatusRead))
            }
        }
    }
}

/** A clock face with two turning hands: "sending". Still under reduce motion. */
@Composable
internal fun SendingClock(color: Color, modifier: Modifier = Modifier) {
    val still = LocalStapelReduceMotion.current
    val transition = rememberInfiniteTransition(label = "sending")
    val slow by transition.animateFloat(0f, if (still) 0f else 360f, infiniteRepeatable(tween(8000, easing = LinearEasing)), label = "slow")
    val fast by transition.animateFloat(0f, if (still) 0f else 360f, infiniteRepeatable(tween(2000, easing = LinearEasing)), label = "fast")
    val description = stapel.ui.stapelString(ChatStrings.ComposerSending)
    Canvas(modifier.semantics { contentDescription = description }) {
        val stroke = size.minDimension * 0.1f
        drawCircle(color, radius = size.minDimension / 2f - stroke / 2f, style = Stroke(stroke))
        fun hand(angle: Float, length: Float, width: Float) {
            val rad = (angle - 90f) * (PI.toFloat() / 180f)
            val l = size.minDimension / 2f * length
            drawLine(color, center, Offset(center.x + l * cos(rad), center.y + l * sin(rad)), width, StrokeCap.Round)
        }
        hand(slow + 150f, 0.5f, stroke * 0.9f)
        hand(fast, 0.62f, stroke * 0.7f)
    }
}

/**
 * A quote: a bar in [accent], then the author and one line of the quoted text, the bar exactly as tall
 * as the text. One line on purpose: a quote points at what is answered, it is not a second message.
 */
@Composable
internal fun QuoteRow(author: String?, preview: String, accent: Color, body: Color, modifier: Modifier = Modifier) {
    Row(modifier.height(IntrinsicSize.Min)) {
        Box(Modifier.width(3.dp).fillMaxHeight().clip(CircleShape).background(accent))
        Spacer(Modifier.width(8.dp))
        Column {
            if (!author.isNullOrBlank()) {
                StapelText(author, style = StapelTheme.type.label, color = accent, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            StapelText(preview, style = StapelTheme.type.bodySmall, color = body, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/**
 * A centred pill on the thread's background: a day chip or a system line. With [onClick] it is a button
 * (the accent colour says so); without, plain text.
 */
@Composable
internal fun ThreadChip(text: String, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, pillTag: String? = null) {
    val palette = chatSkin().palette()
    Box(modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .clip(CircleShape)
                .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
                .then(if (pillTag != null) Modifier.testTag(pillTag) else Modifier)
                .background(palette.chip)
                .padding(horizontal = 12.dp, vertical = 5.dp),
        ) {
            StapelText(text, style = metaTextStyle(), color = if (onClick != null) palette.accent else palette.onChip)
        }
    }
}

/** How far a bubble is pulled before a reply starts. */
internal val ReplySwipeTrigger: Dp = 56.dp

/**
 * Pull a bubble towards its start-of-reading edge (left in left-to-right) to answer it. The pull stops
 * at 1.35 × the trigger; on release the bubble springs back first and the reply starts after, so the
 * screen never changes with the bubble still pulled. Only that direction is consumed: the opposite one
 * stays free for a host's back gesture, and vertical motion stays the list's. The same reply is a
 * semantics custom action ("Reply"), so a screen reader needs no gesture, and [testTag] names the pulled
 * box for tests.
 */
@Composable
internal fun SwipeToReply(enabled: Boolean, accent: Color, onReply: () -> Unit, testTag: String? = null, content: @Composable () -> Unit) {
    if (!enabled) {
        content()
        return
    }
    val scope = rememberCoroutineScope()
    val track = rememberTrack()
    val trigger = with(LocalDensity.current) { ReplySwipeTrigger.toPx() }
    val sign = if (LocalLayoutDirection.current == LayoutDirection.Ltr) -1f else 1f
    val pull = remember { Animatable(0f) }
    val replyLabel = stapelString(ChatUiStrings.MenuReply)
    val progress = (pull.value / trigger).coerceIn(0f, 1f)
    Box(contentAlignment = Alignment.CenterEnd) {
        ChatGlyph(ChatIconIds.Reply, accent, Modifier.padding(end = 12.dp).alpha(progress), size = 20.dp)
        Box(
            Modifier
                .graphicsLayer { translationX = sign * pull.value }
                .semantics {
                    customActions = listOf(
                        CustomAccessibilityAction(replyLabel) {
                            track(ChatUiEvents.ReplyStarted, mapOf("via" to "accessibility"))
                            onReply()
                            true
                        },
                    )
                }
                .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
                .pointerInput(sign, trigger) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        // Only a pull toward the start is taken: the slop is consumed in that direction alone,
                        // so a drag toward the end is never consumed and stays the host's swipe back.
                        var pulled = 0f
                        val start = awaitHorizontalTouchSlopOrCancellation(down.id) { change, over ->
                            if (over * sign > 0f) {
                                change.consume()
                                pulled = over * sign
                            }
                        } ?: return@awaitEachGesture
                        scope.launch { pull.snapTo(pulled) }
                        horizontalDrag(start.id) { change ->
                            val towards = change.positionChange().x * sign
                            if (towards > 0f || pulled > 0f) {
                                change.consume()
                                pulled = (pulled + towards).coerceIn(0f, trigger * 1.35f)
                                scope.launch { pull.snapTo(pulled) }
                            }
                        }
                        val fired = pulled >= trigger
                        scope.launch {
                            pull.animateTo(0f)
                            if (fired) {
                                track(ChatUiEvents.ReplyStarted, mapOf("via" to "swipe"))
                                onReply()
                            }
                        }
                    }
                },
        ) { content() }
    }
}
