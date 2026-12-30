package stapel.chat.ui

import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import stapel.chat.api.model.AttachmentResponse
import stapel.chat.model.ChatMessage
import stapel.chat.model.isUnavailable
import stapel.chat.model.SendRefusal
import stapel.ui.LocalStapelStrings
import stapel.ui.LocalStapelErrorText
import stapel.result.text.interpolate
import stapel.result.text.LocaleTag
import stapel.result.ErrorCode
import stapel.chat.model.catalogCode
import stapel.chat.model.OutboxEntry
import stapel.chat.model.OutboxVoice
import stapel.chat.model.refusal
import stapel.chat.presentation.ThreadItem
import stapel.chat.upload.LocalPicture
import stapel.ui.StapelAsyncImage
import stapel.ui.StapelIconIds
import stapel.ui.StapelMenu
import stapel.ui.StapelText
import stapel.ui.StapelTheme
import stapel.ui.rememberTrack
import stapel.ui.skin.MenuItemSpec
import stapel.ui.stapelString
import stapel.ui.tracked

/** Opens the thread's viewer at a picture id ([messagePictureId] / [pendingPictureId]); null = not tappable. */
internal val LocalOpenPicture: androidx.compose.runtime.ProvidableCompositionLocal<((String) -> Unit)?> =
    androidx.compose.runtime.staticCompositionLocalOf { null }

/**
 * What a reply bubble quotes.
 *
 * @property author "You" or the author's name; null when the quoted message is unknown.
 * @property preview one line of it ("Message deleted" when it is gone).
 * @property onJump scroll to it; null when it cannot be reached (deleted).
 */
internal class Quote(val author: String?, val preview: String, val onJump: (() -> Unit)?)

/** What the menu of one bubble offers; a null action is not offered. */
internal class BubbleActions(
    val onReply: (() -> Unit)?,
    val onCopy: (() -> Unit)?,
    val onEdit: (() -> Unit)?,
    val onDelete: (() -> Unit)?,
    val custom: List<MenuItemSpec> = emptyList(),
)

/**
 * One committed message: the bubble in its run's shape on its side, its quote, pictures, text and
 * meta. A long press (or a secondary click) opens the message menu; a double tap answers it.
 */
@Composable
internal fun MessageBubble(
    row: ThreadRow.Bubble,
    message: ChatMessage,
    readByAll: Boolean,
    senderName: String?,
    quote: Quote?,
    actions: BubbleActions,
    maxWidth: Dp,
    highlight: Float,
    modifier: Modifier = Modifier,
    localVoice: stapel.chat.model.OutboxVoice? = null,
    senderSubtitle: String? = null,
) {
    val palette = chatSkin().palette()
    val clock = LocalChatClock.current
    val slots = LocalChatThreadSlots.current
    val mine = row.mine
    var menu by remember { mutableStateOf(false) }
    val reach = LocalFileReach.current
    val drawn = remember(message.attachments) { message.pictures().map { a -> if (a.loadable) a.toStapelImage() else null } }
    val pictures = message.pictures().withIndex().filter { (i, _) -> drawn[i]?.let { reach?.isGone(it) != true } == true }
    val voices = message.attachments.withIndex().filter { it.value.type == VOICE_TYPE }
    val lost = message.pictures().filterIndexed { i, _ -> pictures.none { it.index == i } }
    // Drawn by name: a picture with nothing to load, and what the app has no slot for.
    val chips = message.attachments.withIndex().filter { (_, a) ->
        if (a.type in PICTURE_TYPES) lost.any { it === a } else a.type != VOICE_TYPE && slots.attachment == null
    }
    val others = message.attachments.filter { it.type !in PICTURE_TYPES && it.type != VOICE_TYPE && slots.attachment != null }
    val delivery = when {
        !mine -> Delivery.None
        readByAll -> Delivery.Read
        else -> Delivery.Sent
    }
    val time = timeOfDay(message.createdAt, clock.zone)
    val track = rememberTrack()
    val items = buildList {
        actions.onReply?.let {
            add(MenuItemSpec(stapelString(ChatUiStrings.MenuReply), it, testTag = ChatTestTags.MENU_REPLY, event = ChatUiEvents.ReplyStarted.with("via" to "menu")))
        }
        actions.onCopy?.let { add(MenuItemSpec(stapelString(ChatUiStrings.MenuCopy), it, testTag = ChatTestTags.MENU_COPY, event = ChatUiEvents.MessageCopied)) }
        actions.onEdit?.let { add(MenuItemSpec(stapelString(ChatUiStrings.MenuEdit), it, testTag = ChatTestTags.MENU_EDIT, event = ChatUiEvents.EditStarted)) }
        actions.onDelete?.let {
            add(MenuItemSpec(stapelString(ChatUiStrings.MenuDelete), it, destructive = true, testTag = ChatTestTags.MENU_DELETE, event = ChatUiEvents.MessageDeleted))
        }
        addAll(actions.custom)
    }
    val menuOpened = { via: String -> track(ChatUiEvents.MenuOpened, mapOf("target" to "message", "via" to via)) }
    val shape = remember(mine, row.tail, row.groupedAbove) { BubbleShape(mine, row.tail, row.groupedAbove) }
    Row(modifier.fillMaxWidth(), horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start) {
        StapelMenu(menu, { menu = false }, items, stapelString(ChatUiStrings.MenuLabel), testTag = ChatTestTags.MENU) {
            val width = if (pictures.isNotEmpty()) minOf(maxWidth, BubbleMetrics.PictureWidth) else null
            Column(
                Modifier
                    .then(if (width != null) Modifier.width(width) else Modifier.widthIn(max = maxWidth))
                    .then(if ((quote != null || chips.isNotEmpty() && others.isEmpty()) && width == null) Modifier.width(IntrinsicSize.Max) else Modifier)
                    .background(palette.bubble(mine), shape)
                    .clip(shape)
                    .drawWithContent {
                        drawContent()
                        if (highlight > 0f) drawRect(palette.highlight.copy(alpha = palette.highlight.alpha * highlight))
                    }
                    .then(
                        if (items.isEmpty()) {
                            Modifier
                        } else {
                            Modifier
                                .semantics { onLongClick { menuOpened("accessibility"); menu = true; true } }
                                .pointerInput(actions.onReply, track) {
                                    detectTapGestures(
                                        onLongPress = { track(ChatUiEvents.MenuOpened, mapOf("target" to "message", "via" to "long_press")); menu = true },
                                        onDoubleTap = actions.onReply?.let { r -> { track(ChatUiEvents.ReplyStarted, mapOf("via" to "double_tap")); r() } },
                                    )
                                }
                                .pointerInput(track) {
                                    awaitEachGesture {
                                        val event = awaitPointerEvent()
                                        if (event.changes.any { it.type == PointerType.Mouse } && event.buttons.isSecondaryPressed) {
                                            event.changes.forEach { it.consume() }
                                            menuOpened("secondary_click")
                                            menu = true
                                        }
                                    }
                                }
                        },
                    )
                    .testTag(ChatTestTags.bubble(message.id)),
            ) {
                if (senderName != null) {
                    AuthorLine(senderName, senderSubtitle, palette.accent, palette.meta(mine), Modifier.padding(start = 12.dp, end = 12.dp, top = 6.dp).testTag(ChatTestTags.author(message.id)))
                }
                if (quote != null) {
                    QuoteRow(
                        quote.author, quote.preview, palette.accent, palette.meta(mine),
                        Modifier
                            .fillMaxWidth()
                            .padding(start = 6.dp, end = 6.dp, top = 4.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .then(
                                if (quote.onJump != null) {
                                    val jump = quote.onJump
                                    Modifier.clickable(role = Role.Button, onClick = tracked(ChatUiEvents.QuoteTapped) { jump() })
                                } else {
                                    Modifier
                                },
                            )
                            .padding(start = 4.dp, end = 4.dp, top = 4.dp, bottom = 2.dp)
                            .testTag(ChatTestTags.quote(message.id)),
                    )
                }
                val mediaOnly = pictures.isNotEmpty() && message.body.isBlank() && others.isEmpty() && chips.isEmpty()
                val open = LocalOpenPicture.current
                pictures.forEachIndexed { n, (i, attachment) ->
                    val image = drawn[i] ?: return@forEachIndexed
                    val onOpen = slots.onOpenImage?.let { o -> { o(message, attachment) } } ?: open?.let { o -> { o(messagePictureId(message.id, i)) } }
                    Picture(
                        image, mine, row, top = n == 0 && quote == null && senderName == null,
                        bottom = mediaOnly && n == pictures.lastIndex, testTag = ChatTestTags.picture(message.id, i), onOpen = onOpen, pending = false,
                    ) {
                        if (mediaOnly && n == pictures.lastIndex) MediaBadge { MetaLine(time, message.edited, delivery, palette.onMediaScrim, palette.onMediaScrim) }
                    }
                }
                val voiceOnly = voices.isNotEmpty() && pictures.isEmpty() && others.isEmpty() && chips.isEmpty() && message.body.isBlank()
                voices.forEachIndexed { n, (index, attachment) ->
                    val spec = voiceSpec(messageVoiceId(message.id, index), attachment, localVoice)
                    val last = voiceOnly && n == voices.lastIndex
                    VoiceMessage(
                        spec, mine,
                        Modifier.padding(start = 8.dp, end = 10.dp, top = if (n == 0 && quote == null && senderName == null) 8.dp else 4.dp, bottom = if (last) 6.dp else 2.dp),
                    ) {
                        if (last) MetaLine(time, message.edited, delivery, palette.meta(mine), palette.accent)
                    }
                }
                if (!mediaOnly && !voiceOnly) {
                    val fill = pictures.isNotEmpty() || quote != null || voices.isNotEmpty() || chips.isNotEmpty() && others.isEmpty()
                    val text = if (message.hidden) stapelString(ChatUiStrings.Hidden) else message.body
                    val first = pictures.isEmpty() && voices.isEmpty() && quote == null && senderName == null
                    chips.forEachIndexed { n, (index, attachment) ->
                        AttachmentChip(
                            attachment, palette.text(mine), palette.meta(mine),
                            Modifier.padding(start = 12.dp, end = 12.dp, top = if (first && n == 0) 8.dp else 4.dp).testTag(ChatTestTags.attachment(message.id, index)),
                        )
                    }
                    others.forEach { a -> slots.attachment?.invoke(message, a) }
                    TextWithMeta(
                        text,
                        if (message.hidden) messageTextStyle().copy(fontStyle = FontStyle.Italic) else messageTextStyle(),
                        if (message.hidden) palette.meta(mine) else palette.text(mine),
                        fill,
                        Modifier.padding(start = 12.dp, end = 12.dp, top = if (first && chips.isEmpty()) 8.dp else 4.dp, bottom = 8.dp),
                    ) {
                        MetaLine(time, message.edited, delivery, palette.meta(mine), palette.accent)
                    }
                }
            }
        }
    }
}

/** The words for an attachment [type]. */
@Composable
private fun kindOf(type: String): String = stapelString(
    when (type) {
        "image" -> ChatUiStrings.AttachmentPhoto
        "gif" -> ChatUiStrings.AttachmentGif
        "video" -> ChatUiStrings.AttachmentVideo
        "file" -> ChatUiStrings.AttachmentFile
        "location" -> ChatUiStrings.AttachmentLocation
        else -> ChatStrings.ListPreviewAttachment
    },
)

/**
 * An attachment by its name and type: a file this library does not open itself, or a picture there is nothing to load
 * for. Every type says the same words when there is nothing to open, with the name when it is known. One node for a
 * screen reader.
 */
@Composable
private fun AttachmentChip(attachment: AttachmentResponse, ink: Color, quiet: Color, modifier: Modifier = Modifier) {
    val kind = kindOf(attachment.type)
    val unavailable = stapelString(ChatUiStrings.AttachmentUnavailable).takeIf { attachment.type in PICTURE_TYPES || attachment.isUnavailable }
    val name = attachment.name?.takeIf { it.isNotBlank() } ?: attachment.title?.takeIf { it.isNotBlank() }
    val said = unavailable ?: kind
    FileChip(attachment.type, name ?: said, said.takeIf { name != null }, ink, quiet, modifier)
}

/** The icon of an attachment [type], [title] and the line under it: one node for a screen reader. */
@Composable
private fun FileChip(type: String, title: String, detail: String?, ink: Color, quiet: Color, modifier: Modifier) {
    Row(modifier.semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
        val icon = when (type) {
            in PICTURE_TYPES -> StapelIconIds.Image
            "location" -> StapelIconIds.MapPin
            else -> ChatIconIds.Attach
        }
        ChatGlyph(icon, quiet, size = 22.dp)
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f, fill = false)) {
            StapelText(title, style = messageTextStyle(), color = ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (detail != null) StapelText(detail, style = metaTextStyle(), color = quiet)
        }
    }
}

/** The dark translucent badge over the bottom end of a picture (time and ticks on a picture-only bubble). */
@Composable
internal fun MediaBadge(content: @Composable () -> Unit) {
    val palette = chatSkin().palette()
    Box(Modifier.padding(6.dp).clip(RoundedCornerShape(10.dp)).background(palette.mediaScrim).padding(horizontal = 6.dp, vertical = 3.dp)) {
        content()
    }
}

/**
 * One picture of a bubble, through the app's image loader, at its own aspect (clamped), inset 1 dp in
 * the bubble with corners following the bubble's: the full radius on the far side, the run's corner on
 * the sender's side, square where text or another picture continues. Pictures of one bubble stack
 * 2 dp apart (1 dp inset each).
 */
@Composable
private fun Picture(
    image: stapel.image.StapelImage,
    mine: Boolean,
    row: ThreadRow.Bubble,
    top: Boolean,
    bottom: Boolean,
    testTag: String,
    onOpen: (() -> Unit)?,
    pending: Boolean,
    overlay: @Composable () -> Unit,
) {
    val inner = BubbleMetrics.Radius - 1.dp
    val outerTop = (if (row.groupedAbove) BubbleMetrics.Grouped else BubbleMetrics.Radius) - 1.dp
    val outerBottom = BubbleMetrics.Grouped - 1.dp
    val shape = RoundedCornerShape(
        topStart = if (!top) 0.dp else if (mine) inner else outerTop,
        topEnd = if (!top) 0.dp else if (mine) outerTop else inner,
        bottomStart = if (!bottom) 0.dp else if (mine) inner else outerBottom,
        bottomEnd = if (!bottom) 0.dp else if (mine) outerBottom else inner,
    )
    val opened = onOpen?.let { open -> tracked(ChatUiEvents.PhotoOpened.with("pending" to pending.toString())) { open() } }
    val aspect = (image.reservedAspect?.toFloat() ?: (4f / 3f)).coerceIn(0.6f, 2f)
    Box(Modifier.padding(1.dp), contentAlignment = Alignment.BottomEnd) {
        if (pending && image.url.isEmpty()) {
            // Sent from a picker that gave no preview: a quiet box at the picture's aspect until the server's
            // picture replaces it, never the error arm of a picture that failed to load.
            val alt = stapelString(ChatStrings.AttachmentImageAlt)
            Box(
                Modifier.fillMaxWidth().aspectRatio(aspect).clip(shape).background(StapelTheme.colors.surfaceSunken)
                    .semantics { contentDescription = alt }
                    .testTag(testTag),
                contentAlignment = Alignment.Center,
            ) { stapel.ui.StapelProgress(modifier = Modifier.size(24.dp)) }
        } else {
            // A new attempt is a new request of the loader.
            var attempt by remember(image.url) { mutableStateOf(0) }
            val alt = stapelString(ChatStrings.AttachmentImageAlt)
            key(attempt) {
                StapelAsyncImage(
                    image,
                    alt,
                    Modifier
                        .fillMaxWidth()
                        .clip(shape)
                        .then(opened?.let { open -> Modifier.clickable(role = Role.Image, onClick = open) } ?: Modifier),
                    aspectRatio = aspect,
                    testTag = testTag,
                    error = { PictureNotLoaded(it, alt, "$testTag.retry") { attempt++ } },
                )
            }
        }
        overlay()
    }
}

/**
 * A send the server has not confirmed: the viewer's bubble with the sending clock; refused, the error
 * marker before it and the reason under it ([refusalText]); waiting to be retried, a quiet marker and a line
 * saying so. Tapping a refused or waiting bubble or its marker offers retry now, copying its text ([onCopy]) and discard;
 * instead of a retry that can only fail again, [onChooseAgain] for a refused attachment, or nothing. A picture this
 * device cannot draw any more (the thread was reopened) is a tile with its state.
 */
@Composable
internal fun PendingBubble(
    row: ThreadRow.Bubble,
    entry: stapel.chat.model.OutboxEntry,
    quote: Quote?,
    maxWidth: Dp,
    onRetry: () -> Unit,
    onDiscard: () -> Unit,
    local: Map<String, LocalPicture> = emptyMap(),
    onCopy: (() -> Unit)? = null,
    onChooseAgain: (() -> Unit)? = null,
) {
    val palette = chatSkin().palette()
    val reach = LocalFileReach.current
    val stopped = entry.failure != null || entry.waitingToRetry
    val files = entry.attachments.filter { attachmentType(it) != VOICE_TYPE }
        .mapNotNull { a ->
            // One without a reference is a picture not stored yet: its name is all there is.
            val key = attachmentKey(a)
            val name = attachmentText(a, "name")
            if (key == null && name == null) null else PendingFile(attachmentType(a) ?: "image", key?.let(local::get), attachmentText(a, "href"), name)
        }
        .withIndex().toList()
    // The quiet box is for a send under way from this screen; it never stands for one that waits or was refused.
    val (pictures, tiles) = files.partition { (_, f) -> f.type in PICTURE_TYPES && (f.address != null || f.local != null && !stopped) && reach?.isGone(f.image()) != true }
    val voice = entry.voice
    val mediaOnly = pictures.isNotEmpty() && tiles.isEmpty() && entry.body.isBlank() && voice == null
    val voiceOnly = voice != null && files.isEmpty() && entry.body.isBlank()
    val open = LocalOpenPicture.current
    val clock = LocalChatClock.current
    val failed = entry.failure != null
    val waiting = entry.waitingToRetry
    val stuck = stopped
    val status = stapelString(if (waiting) ChatUiStrings.StatusWaiting else ChatUiStrings.StatusFailed)
    var menu by remember { mutableStateOf(false) }
    val shape = remember(row.tail, row.groupedAbove) { BubbleShape(true, row.tail, row.groupedAbove) }
    val items = listOfNotNull(
        MenuItemSpec(
            stapelString(if (failed && voice != null && entry.refusal?.catalogCode == SendRefusal.REST_ATTACHMENT_NOT_OWNED) ChatUiStrings.PendingUploadAgain else ChatUiStrings.PendingRetry),
            onRetry, testTag = ChatTestTags.PENDING_RETRY, event = ChatUiEvents.SendRetried,
        ).takeIf { entry.canRetry },
        onChooseAgain?.takeIf { entry.needsNewAttachment }
            ?.let { MenuItemSpec(stapelString(ChatUiStrings.PendingChooseAgain), it, testTag = ChatTestTags.PENDING_CHOOSE_AGAIN, event = ChatUiEvents.SendTakenBack) },
        onCopy?.let { MenuItemSpec(stapelString(ChatUiStrings.PendingCopy), it, testTag = ChatTestTags.PENDING_COPY, event = ChatUiEvents.MessageCopied) },
        MenuItemSpec(stapelString(ChatUiStrings.PendingDiscard), onDiscard, destructive = true, testTag = ChatTestTags.PENDING_DISCARD, event = ChatUiEvents.SendDiscarded),
    )
    val openFailedMenu = tracked(ChatUiEvents.MenuOpened.with("target" to "failed_send", "via" to "tap")) { menu = true }
    val reason = if (waiting) stapelString(ChatUiStrings.PendingWaiting) else refusalText(entry)
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
            StapelMenu(menu, { menu = false }, items, status, testTag = ChatTestTags.PENDING_MENU) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (stuck) {
                        val marker = if (waiting) ChatTestTags.pendingWaiting(entry.clientMsgId) else ChatTestTags.pendingFailed(entry.clientMsgId)
                        ChatGlyph(
                            ChatIconIds.Alert, if (waiting) palette.otherMeta else palette.failed,
                            Modifier.clip(RoundedCornerShape(50)).clickable(role = Role.Button, onClick = openFailedMenu).testTag(marker),
                            size = 22.dp,
                            contentDescription = status,
                        )
                        Spacer(Modifier.width(6.dp))
                    }
                    val pictureWidth = if (pictures.isNotEmpty()) minOf(maxWidth, BubbleMetrics.PictureWidth) else null
                    Column(
                        Modifier
                            .then(if (pictureWidth != null) Modifier.width(pictureWidth) else Modifier.widthIn(max = maxWidth))
                            .then(if (quote != null && pictureWidth == null) Modifier.width(IntrinsicSize.Max) else Modifier)
                            .background(palette.mineBubble, shape)
                            .clip(shape)
                            .then(if (stuck) Modifier.clickable(role = Role.Button, onClick = openFailedMenu) else Modifier)
                            .testTag(ChatTestTags.pending(entry.clientMsgId)),
                    ) {
                        if (quote != null) {
                            QuoteRow(
                                quote.author, quote.preview, palette.accent, palette.mineMeta,
                                Modifier.fillMaxWidth().padding(start = 10.dp, end = 10.dp, top = 8.dp, bottom = 2.dp),
                            )
                        }
                        val time = timeOfDay(entry.createdAt, clock.zone)
                        val delivery = if (stuck) Delivery.None else Delivery.Sending
                        pictures.forEachIndexed { n, (i, picture) ->
                            Picture(
                                picture.image(), true, row, top = n == 0 && quote == null, bottom = mediaOnly && n == pictures.lastIndex,
                                testTag = ChatTestTags.pendingPicture(entry.clientMsgId, i),
                                onOpen = if (failed || picture.local?.preview == null) null else open?.let { o -> { o(pendingPictureId(entry.clientMsgId, i)) } },
                                pending = true,
                            ) {
                                if (mediaOnly && n == pictures.lastIndex) MediaBadge { MetaLine(time, false, delivery, palette.onMediaScrim, palette.onMediaScrim) }
                            }
                        }
                        val state = stapelString(if (failed) ChatUiStrings.StatusFailed else ChatUiStrings.StatusWaiting)
                        tiles.forEachIndexed { n, (i, file) ->
                            FileChip(
                                file.type, file.name ?: kindOf(file.type), state, palette.mineText, palette.mineMeta,
                                Modifier.padding(start = 12.dp, end = 12.dp, top = if (n == 0 && pictures.isEmpty() && quote == null) 8.dp else 4.dp)
                                    .testTag(ChatTestTags.pendingPicture(entry.clientMsgId, i)),
                            )
                        }
                        if (voice != null) {
                            VoiceMessage(
                                voiceSpec(pendingVoiceId(entry.clientMsgId), voice), true,
                                Modifier.padding(start = 8.dp, end = 10.dp, top = if (quote == null) 8.dp else 4.dp, bottom = if (voiceOnly) 6.dp else 2.dp),
                            ) {
                                if (voiceOnly) MetaLine(time, false, delivery, palette.mineMeta, palette.accent)
                            }
                        }
                        if (!mediaOnly && !voiceOnly) {
                            TextWithMeta(
                                if (tiles.isNotEmpty()) entry.body else entry.body.ifBlank { stapelString(ChatStrings.ListPreviewAttachment) },
                                messageTextStyle(), palette.mineText, quote != null || files.isNotEmpty() || voice != null,
                                Modifier.padding(start = 12.dp, end = 12.dp, top = if (quote == null && files.isEmpty() && voice == null) 8.dp else 4.dp, bottom = 8.dp),
                            ) {
                                MetaLine(time, false, delivery, palette.mineMeta, palette.accent)
                            }
                        }
                    }
                }
            }
        }
        if (reason != null) {
            StapelText(
                reason,
                Modifier.padding(top = 2.dp, end = 4.dp).widthIn(max = maxWidth).testTag(ChatTestTags.pendingReason(entry.clientMsgId)),
                style = metaTextStyle(),
                color = if (waiting) palette.otherMeta else palette.failed,
            )
        }
    }
}

/** A file of a pending send: what this device drew for it ([local]), and the address and name its descriptor carries, if any. */
private class PendingFile(val type: String, val local: LocalPicture?, private val href: String?, val name: String?) {
    /** Where the picture is to be had; null when nowhere. */
    val address: String? get() = local?.preview ?: href

    fun image(): stapel.image.StapelImage = (local?.takeIf { it.preview != null } ?: LocalPicture(href, local?.width, local?.height)).toStapelImage()
}

/**
 * Why the send [entry] was refused, or null while it waits: the brick's own words for a refusal it knows as
 * a case, the error catalog's text for any other code of the contract, and the neutral line for a code
 * nothing describes (or whose text names something the refusal did not say).
 */
@Composable
internal fun refusalText(entry: OutboxEntry): String? = when (val refusal = entry.refusal) {
    null -> null
    is SendRefusal.RoomClosed -> stapelString(ChatUiStrings.FailedRoomClosed)
    is SendRefusal.WriteForbidden -> stapelString(ChatUiStrings.FailedWriteForbidden)
    is SendRefusal.Refused -> stapelString(ChatUiStrings.FailedRefused)
    is SendRefusal.Other if refusal.code == OutboxEntry.UNREADABLE -> stapelString(ChatUiStrings.FailedUnreadable)
    is SendRefusal.Other if refusal.code == OutboxEntry.UPLOAD_INTERRUPTED -> stapelString(ChatUiStrings.FailedUpload)
    is SendRefusal.Other if refusal.code == OutboxVoice.FILE_MISSING -> stapelString(ChatUiStrings.FailedRecordingGone)
    is SendRefusal.Other if refusal.catalogCode == SendRefusal.REST_ATTACHMENT_NOT_OWNED && entry.voice != null -> stapelString(ChatUiStrings.FailedRecording)
    is SendRefusal.Other if refusal.catalogCode == SendRefusal.REST_ATTACHMENT_NOT_OWNED ->
        // The server counts from 0; the socket's refusal names no attachment.
        entry.failureParams["index"]?.toIntOrNull()?.let { stapelString(ChatUiStrings.FailedAttachment, "number" to it + 1) }
            ?: stapelString(ChatUiStrings.FailedAnAttachment)
    is SendRefusal.Other ->
        LocalStapelErrorText.current.template(ErrorCode(refusal.catalogCode), LocaleTag(LocalStapelStrings.current.locale.value))
            ?.takeIf { text -> PLACEHOLDER.findAll(text).all { it.groupValues[1] in entry.failureParams } }
            ?.let { interpolate(it, entry.failureParams) }
            ?: stapelString(ChatUiStrings.FailedOther)
}

private val PLACEHOLDER = Regex("""\{([\w.]+)\}""")

/**
 * The quoted message of [replyTo] among [items], as a [Quote] (a hidden one quotes its placeholder). Not
 * among them: deleted when it is in [purged] (deleted or moved away), else an earlier message (reachable
 * by paging) while [hasOlder], else deleted (not reachable).
 */
@Composable
internal fun quoteOf(replyTo: String?, items: List<ThreadItem>, hasOlder: Boolean, onJump: (String) -> Unit, purged: Set<String> = emptySet()): Quote? {
    if (replyTo == null) return null
    val target = items.firstOrNull { it is ThreadItem.Message && it.message.id == replyTo } as ThreadItem.Message?
    return when {
        target != null -> Quote(authorOf(target), previewOf(target.message)) { onJump(replyTo) }
        replyTo in purged -> Quote(null, stapelString(ChatStrings.ListPreviewDeleted), null)
        hasOlder -> Quote(null, stapelString(ChatUiStrings.QuoteEarlier)) { onJump(replyTo) }
        else -> Quote(null, stapelString(ChatStrings.ListPreviewDeleted), null)
    }
}

/** Between the author's name and their [ChatPerson.subtitle]. */
internal const val AUTHOR_SUBTITLE_SEPARATOR: String = " · "

/**
 * The author line of a group bubble: the name in [nameColor], then the subtitle (when there is one) in
 * [subtitleColor]. A long name gives way first, so the subtitle stays readable.
 */
@Composable
internal fun AuthorLine(name: String, subtitle: String?, nameColor: Color, subtitleColor: Color, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        StapelText(
            name, Modifier.weight(1f, fill = false),
            style = StapelTheme.type.label, color = nameColor, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        if (!subtitle.isNullOrBlank()) {
            StapelText(
                AUTHOR_SUBTITLE_SEPARATOR + subtitle.trim(), style = StapelTheme.type.label, color = subtitleColor,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** "You" or the author's name. */
@Composable
internal fun authorOf(item: ThreadItem.Message): String =
    if (item.mine) {
        stapelString(ChatUiStrings.You)
    } else {
        item.message.senderId?.let { LocalChatPeople.current.person(it)?.name } ?: stapelString(ChatStrings.PersonSomeone)
    }

/** One line for a message: its text, else "Attachment" / "System message"; a hidden one's placeholder. */
@Composable
internal fun previewOf(message: ChatMessage): String = when {
    message.hidden -> stapelString(ChatUiStrings.Hidden)
    message.kind == "system" -> systemLineText(message.body)
    message.body.isNotBlank() -> message.body.lineSequence().first()
    else -> stapelString(ChatStrings.ListPreviewAttachment)
}
