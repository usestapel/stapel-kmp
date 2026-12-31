package stapel.chat.ui

import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.clearAndSetSemantics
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import stapel.ui.LocalStapelReduceMotion
import stapel.ui.StapelInput
import stapel.ui.StapelText
import stapel.ui.StapelTheme
import stapel.ui.composerKeys
import stapel.ui.stapelString

/**
 * The composer's geometry: islands 42.5 dp tall (the pill, the round attach, send and voice buttons) 6 dp
 * apart, 26 dp pill corners, a 36 dp inner line, five lines at most.
 */
internal object ComposerMetrics {
    val Height = 42.5.dp
    val Gap = 6.dp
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
 * The pictures part of the composer.
 *
 * @property staged the staged pictures (drawn above the pill while any).
 * @property onAttach opens the picker; null = no attach button (no picker, no queue, or an edit).
 * @property onRetry retries a failed staged picture.
 * @property onRemove takes a staged picture out.
 * @property onPaste asks for clipboard pictures (Cmd/Ctrl+V under a pointer); null = text paste only.
 * @property onOpen opens a staged picture's preview (crop, draw); null = thumbnails are not tappable.
 * @property limit how many pictures one message takes, once that many are staged: the attach button is off
 *   and a line under the pictures says so; null while more fit.
 */
internal class ComposerPictures(
    val staged: List<stapel.chat.upload.StagedPicture> = emptyList(),
    val onAttach: (() -> Unit)? = null,
    val onRetry: (Long) -> Unit = {},
    val onRemove: (Long) -> Unit = {},
    val onPaste: (() -> Unit)? = null,
    val onOpen: ((stapel.chat.upload.StagedPicture) -> Unit)? = null,
    val limit: Int? = null,
)

/**
 * The composer: the reply / edit strip, the staged pictures, then a row of islands: the round attach
 * button (or the app's leading slot), the pill with the multi-line field, and the round send button, which
 * appears when there is text or a staged picture (the idle slot inside the pill, or the voice island, is
 * there otherwise) and is enabled only when
 * [canSend] (every staged picture stored). Keys follow the composer keymap of stapel-ui
 * ([stapel.ui.ComposerKeyAction]): a hardware Enter or NumPadEnter sends (when [canSend]), Shift, Ctrl or
 * Cmd+Enter breaks the line at the caret, an on-screen keyboard's Enter is a new line, and nothing is sent
 * during an IME composition. With [voice] the voice button sits outside the pill at the
 * end while the composer is empty, and a recording or a voice draft covers the attach island and the pill
 * (which stay laid out, so the row keeps its height).
 */
@Composable
internal fun Composer(
    text: String,
    strip: ComposerStrip?,
    onText: (String) -> Unit,
    onSend: () -> Unit,
    onCancelStrip: () -> Unit,
    modifier: Modifier = Modifier,
    pictures: ComposerPictures = ComposerPictures(),
    canSend: Boolean = text.isNotBlank(),
    voice: ComposerVoice? = null,
    maxLength: Int? = null,
) {
    val skin = chatSkin()
    val palette = skin.palette()
    val colors = StapelTheme.colors
    val slots = LocalChatThreadSlots.current
    val pointer = StapelTheme.layout.input == StapelInput.Pointer
    val showSend = text.isNotBlank() || pictures.staged.isNotEmpty()
    val focus = remember { FocusRequester() }
    val recording = voice != null && (voice.state.phase == VoicePhase.Recording || voice.state.phase == VoicePhase.Locked)
    val draft = if (recording) null else voice?.draft
    val covered = recording || draft != null
    // A covered field takes no focus: an edit or a reply gets it once the field is back.
    LaunchedEffect(strip?.editing, strip?.preview, covered) { if (strip != null && !covered) focus.requestFocus() }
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
        val full = pictures.limit?.let { stapelString(ChatUiStrings.AttachLimit, "count" to it.toString()) }
        if (pictures.staged.isNotEmpty()) {
            StagedStrip(pictures.staged, pictures.onRetry, pictures.onRemove, Modifier.fillMaxWidth().padding(horizontal = 4.dp), pictures.onOpen)
        }
        if (full != null) {
            StapelText(full, Modifier.padding(horizontal = 8.dp).testTag(ChatTestTags.ATTACH_LIMIT), style = metaTextStyle(), color = colors.textMuted)
        }
        if (maxLength != null) LengthLine(textLength(text), maxLength)
        // While recording or holding a draft the pill stays laid out (invisible, inert) under what covers
        // it, so the row keeps exactly the pill's height whatever the font scale.
        val field = remember { ComposerField() }
        // A recording and a draft keep their button whatever else the composer holds.
        val mic = voice != null && (voice.state.active || draft != null || (slots.composerIdle == null && !showSend && strip?.editing != true))
        // One child: the empty notice does not take a gap of its own.
        Column {
            if (voice != null) VoiceNotice(voice, gap = 4.dp)
            Row(Modifier.fillMaxWidth().testTag(ChatTestTags.COMPOSER_ROW), verticalAlignment = Alignment.Bottom) {
                // Three islands: the attach button (or the app's leading slot), the field's pill, the send disc.
                // A recording or a voice draft covers the attach island and the pill together.
                Box(Modifier.weight(1f)) {
                    val inert = if (covered) Modifier.alpha(0f).clearAndSetSemantics {} else Modifier
                    Row(verticalAlignment = Alignment.Bottom) {
                        val leading = slots.composerLeading
                        if (leading != null) {
                            Box(inert) { leading() }
                        } else if (pictures.onAttach != null) {
                            Box(inert) { AttachButton(full, pictures.onAttach) }
                        }
                        if (leading != null || pictures.onAttach != null) Spacer(Modifier.width(ComposerMetrics.Gap))
                        skin.Floating(
                            RoundedCornerShape(ComposerMetrics.Corner),
                            Modifier.weight(1f).heightIn(min = ComposerMetrics.Height).testTag(ChatTestTags.COMPOSER_PILL).then(inert),
                        ) {
                            Row(Modifier.padding(3.dp), verticalAlignment = Alignment.Bottom) {
                                Box(Modifier.weight(1f).heightIn(min = ComposerMetrics.Disc).padding(horizontal = 10.dp, vertical = 6.dp), contentAlignment = Alignment.CenterStart) {
                                    val style = StapelTheme.type.body
                                    if (text.isEmpty()) StapelText(stapelString(ChatStrings.ComposerPlaceholder), style = style, color = colors.textSubtle, maxLines = 1)
                                    BasicTextField(
                                        value = field.value(text),
                                        onValueChange = { field.edit(it, onText) },
                                        enabled = !covered,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .focusRequester(focus)
                                            .composerKeys({ field.current }, { field.edit(it, onText) }, canSend, onSend)
                                            .onPreviewKeyEvent { e ->
                                                // A paste also asks for clipboard pictures; the text paste still happens.
                                                if (pointer && e.type == KeyEventType.KeyDown && e.key == Key.V && (e.isCtrlPressed || e.isMetaPressed)) pictures.onPaste?.invoke()
                                                false
                                            }
                                            .testTag(ChatTestTags.COMPOSER),
                                        textStyle = style.copy(color = colors.text),
                                        cursorBrush = SolidColor(palette.accent),
                                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                                        maxLines = ComposerMetrics.MAX_LINES,
                                    )
                                }
                                if (!showSend) slots.composerIdle?.invoke()
                            }
                        }
                    }
                    // They take the touches too: what is under them is out of sight.
                    if (voice != null && recording) RecordingPill(voice.state, Modifier.matchParentSize().pointerInput(Unit) {})
                    if (voice != null && draft != null) DraftPill(draft, voice.onDiscardDraft, Modifier.matchParentSize().pointerInput(Unit) {})
                }
                val still = LocalStapelReduceMotion.current
                AnimatedVisibility(
                    visible = showSend && !covered,
                    enter = if (still) fadeIn() else fadeIn() + scaleIn(initialScale = 0.6f),
                    exit = if (still) fadeOut() else fadeOut() + scaleOut(targetScale = 0.6f),
                ) {
                    val label = stapelString(if (strip?.editing == true) ChatUiStrings.EditSave else ChatStrings.ComposerSend)
                    Row {
                        Spacer(Modifier.width(ComposerMetrics.Gap))
                        Box(
                            Modifier.size(ComposerMetrics.Height).clip(CircleShape).background(if (canSend) palette.accent else colors.textSubtle)
                                .clickable(role = Role.Button, enabled = canSend, onClick = onSend)
                                .semantics { contentDescription = label }
                                .testTag(ChatTestTags.SEND),
                            contentAlignment = Alignment.Center,
                        ) { ChatGlyph(if (strip?.editing == true) stapel.ui.StapelIconIds.Check else ChatIconIds.Send, palette.onAccent, size = 20.dp) }
                    }
                }
                if (voice != null) {
                    AnimatedVisibility(
                        visible = mic,
                        enter = if (still) fadeIn(snap()) else fadeIn(tween(300)) + expandHorizontally(tween(300), expandFrom = Alignment.Start, clip = false),
                        exit = if (still) fadeOut(snap()) else fadeOut(tween(300)) + shrinkHorizontally(tween(300), shrinkTowards = Alignment.Start, clip = false),
                    ) {
                        Box {
                            if (voice.state.phase == VoicePhase.Recording) LockBadge(Modifier.align(Alignment.TopCenter).offset(x = 2.dp, y = (-52).dp))
                            Row {
                                Spacer(Modifier.width(ComposerMetrics.Gap))
                                MicButton(voice)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** How many characters a send of [text] carries, counted as the server counts them (trimmed, in code points). */
internal fun textLength(text: String): Int = text.trim().let { trimmed -> trimmed.count { !it.isLowSurrogate() } }

/** From how many characters before [max] the composer counts them. */
internal fun lengthWarningRoom(max: Int): Int = (max / 10).coerceIn(1, 200)

/** The counter near the limit; over it, why the message cannot be sent. Nothing while the text is well under. */
@Composable
private fun LengthLine(length: Int, max: Int) {
    if (length < max - lengthWarningRoom(max)) return
    val over = length > max
    val key = if (over) ChatUiStrings.BodyTooLong else ChatUiStrings.BodyCounter
    StapelText(
        stapelString(key, "count" to length.toString(), "max" to max.toString()),
        Modifier.padding(horizontal = 8.dp)
            .then(if (over) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier)
            .testTag(if (over) ChatTestTags.TOO_LONG else ChatTestTags.LENGTH_COUNTER),
        style = metaTextStyle(),
        color = if (over) StapelTheme.colors.error else StapelTheme.colors.textMuted,
    )
}

/**
 * The thread's composer for a screen of the app's own (a discussion drawn inline in another page): the
 * same islands, geometry, skin and keyboard canon as the composer of [ThreadScreen], without the reply
 * strip, pictures and voice. The thread slots apply as they do in the thread
 * ([ChatThreadSlots.composerLeading], [ChatThreadSlots.composerIdle] through [LocalChatThreadSlots]).
 * The caller records its own analytics in [onSend].
 *
 * @param text the draft (the caller's state).
 * @param onTextChange a changed draft.
 * @param onSend sends the draft: the send button, or a hardware Enter while [canSend].
 * @param modifier applied to the composer's column.
 * @param canSend whether the draft can be sent; an empty or whitespace-only draft never is.
 * @param maxLength how many characters a message takes (capability `max_body_length`), or null for no limit:
 *   near it the composer counts, over it nothing is sent and a line says why.
 */
@Composable
public fun ChatComposer(
    text: String,
    onTextChange: (String) -> Unit,
    onSend: () -> Unit,
    modifier: Modifier = Modifier,
    canSend: Boolean = text.isNotBlank(),
    maxLength: Int? = null,
) {
    val fits = maxLength == null || textLength(text) <= maxLength
    Composer(text, null, onTextChange, onSend, {}, modifier, canSend = canSend && fits && text.isNotBlank(), maxLength = maxLength)
}

/**
 * The composer field's own value. The text is presenter state, which answers a keystroke a frame or more
 * later; handing that stale text back to the field while keys are still arriving would move the cursor
 * and reorder or drop what is typed. So the field keeps what it shows (text, cursor, composition) and
 * takes the presenter's text only when the presenter changes it to something the field never sent: a
 * send that empties it, an edit that fills it.
 */
internal class ComposerField {
    private var shown by mutableStateOf(TextFieldValue())

    /** What the field shows now, with its cursor and composition. */
    val current: TextFieldValue get() = shown
    private var seen: String? = null
    private val sent = ArrayDeque<String>()

    /** What the field shows for the presenter's [text]. */
    fun value(text: String): TextFieldValue {
        if (text != seen) {
            seen = text
            val answered = sent.indexOf(text)
            if (answered >= 0) {
                repeat(answered + 1) { sent.removeFirst() }
            } else {
                sent.clear()
                if (text != shown.text) shown = TextFieldValue(text, TextRange(text.length))
            }
        }
        return shown
    }

    /** A change typed in the field: shown at once, told to the presenter when the text changed. */
    fun edit(next: TextFieldValue, onText: (String) -> Unit) {
        val changed = next.text != shown.text
        shown = next
        if (!changed) return
        sent.addLast(next.text)
        while (sent.size > MAX_PENDING) sent.removeFirst()
        onText(next.text)
    }

    private companion object {
        const val MAX_PENDING = 64
    }
}
