package stapel.chat.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import stapel.ui.LocalStapelReduceMotion
import stapel.ui.StapelInput
import stapel.ui.StapelText
import stapel.ui.StapelTheme
import stapel.ui.stapelString

/** The composer's geometry: a one-line pill 42.5 dp tall, 26 dp corners, 36 dp send disc, five lines at most. */
internal object ComposerMetrics {
    val Height = 42.5.dp
    val Corner = 26.dp
    val Disc = 36.dp
    const val MAX_LINES: Int = 5
}

/**
 * What the strip above the composer says: answering a message, or editing one.
 *
 * @property editing an edit (else a reply).
 * @property author the quoted author (a reply), or null.
 * @property preview one line of the message.
 */
internal class ComposerStrip(val editing: Boolean, val author: String?, val preview: String)

/**
 * The composer: the reply / edit strip, then a pill with the app's leading slot, the multi-line field
 * and the send disc, which appears only when there is text (the idle slot, a voice button, takes its
 * place otherwise). Under a pointer Enter sends and Shift+Enter breaks the line; on touch Enter is the
 * keyboard's new line.
 */
@Composable
internal fun Composer(
    text: String,
    strip: ComposerStrip?,
    onText: (String) -> Unit,
    onSend: () -> Unit,
    onCancelStrip: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val skin = chatSkin()
    val palette = skin.palette()
    val colors = StapelTheme.colors
    val slots = LocalChatThreadSlots.current
    val pointer = StapelTheme.layout.input == StapelInput.Pointer
    val canSend = text.isNotBlank()
    val focus = remember { FocusRequester() }
    LaunchedEffect(strip?.editing, strip?.preview) { if (strip != null) focus.requestFocus() }
    Column(modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (strip != null) {
            skin.Floating(RoundedCornerShape(20.dp), Modifier.fillMaxWidth().testTag(if (strip.editing) ChatTestTags.EDIT_STRIP else ChatTestTags.REPLY_STRIP)) {
                Row(Modifier.padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (strip.editing) {
                        ChatGlyph(ChatIconIds.Edit, palette.accent, size = 18.dp)
                        Spacer(Modifier.width(8.dp))
                    }
                    QuoteRow(
                        if (strip.editing) stapelString(ChatUiStrings.EditTitle) else strip.author,
                        strip.preview, palette.accent, colors.textMuted, Modifier.weight(1f),
                    )
                    val cancel = stapelString(if (strip.editing) ChatUiStrings.EditCancel else ChatUiStrings.ReplyCancel)
                    Box(
                        Modifier.size(StapelTheme.layout.minTouchTarget.coerceAtLeast(32.dp)).clip(CircleShape)
                            .clickable(role = Role.Button, onClick = onCancelStrip)
                            .semantics { contentDescription = cancel }
                            .testTag(ChatTestTags.STRIP_CANCEL),
                        contentAlignment = Alignment.Center,
                    ) { ChatGlyph(ChatIconIds.Close, colors.textMuted, size = 20.dp) }
                }
            }
        }
        skin.Floating(RoundedCornerShape(ComposerMetrics.Corner), Modifier.fillMaxWidth().heightIn(min = ComposerMetrics.Height)) {
            Row(Modifier.padding(3.dp), verticalAlignment = Alignment.Bottom) {
                slots.composerLeading?.invoke()
                Box(Modifier.weight(1f).heightIn(min = ComposerMetrics.Disc).padding(horizontal = 10.dp, vertical = 6.dp), contentAlignment = Alignment.CenterStart) {
                    val style = StapelTheme.type.body
                    if (text.isEmpty()) StapelText(stapelString(ChatStrings.ComposerPlaceholder), style = style, color = colors.textSubtle, maxLines = 1)
                    BasicTextField(
                        value = text,
                        onValueChange = onText,
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(focus)
                            .onPreviewKeyEvent { e ->
                                if (pointer && e.type == KeyEventType.KeyDown && e.key == Key.Enter && !e.isShiftPressed) {
                                    if (canSend) onSend()
                                    true
                                } else {
                                    false
                                }
                            }
                            .testTag(ChatTestTags.COMPOSER),
                        textStyle = style.copy(color = colors.text),
                        cursorBrush = SolidColor(palette.accent),
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                        maxLines = ComposerMetrics.MAX_LINES,
                    )
                }
                val still = LocalStapelReduceMotion.current
                if (!canSend) slots.composerIdle?.invoke()
                AnimatedVisibility(
                    visible = canSend,
                    enter = if (still) fadeIn() else fadeIn() + scaleIn(initialScale = 0.6f),
                    exit = if (still) fadeOut() else fadeOut() + scaleOut(targetScale = 0.6f),
                ) {
                    val label = stapelString(if (strip?.editing == true) ChatUiStrings.EditSave else ChatStrings.ComposerSend)
                    Box(
                        Modifier.size(ComposerMetrics.Disc).clip(CircleShape).background(palette.accent)
                            .clickable(role = Role.Button, onClick = onSend)
                            .semantics { contentDescription = label }
                            .testTag(ChatTestTags.SEND),
                        contentAlignment = Alignment.Center,
                    ) { ChatGlyph(if (strip?.editing == true) stapel.ui.StapelIconIds.Check else ChatIconIds.Send, palette.onAccent, size = 20.dp) }
                }
            }
        }
    }
}
