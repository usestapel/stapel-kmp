package stapel.chat.ui

import stapel.ui.TrackedAction
import stapel.chat.api.model.ConversationResponseKind
import stapel.ui.skin.SkinChromeKey
import stapel.ui.skin.LocalStapelTopChromeInset
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.staticCompositionLocalOf
import stapel.ui.StapelText
import stapel.ui.StapelTheme
import stapel.ui.skin.AvatarSize
import stapel.ui.skin.MenuItemSpec
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.layout.layout
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import stapel.chat.model.ChatKickReason
import stapel.chat.model.OutboxEntry
import stapel.chat.model.ThreadAccess
import stapel.chat.presentation.ThreadIntent
import stapel.chat.presentation.ThreadItem
import stapel.chat.presentation.ThreadViewState
import stapel.realtime.RealtimeDegradation
import stapel.realtime.StreamState
import stapel.ui.EmptyState
import stapel.ui.ErrorState
import stapel.ui.LocalStapelReduceMotion
import stapel.ui.StapelBadge
import stapel.ui.StapelBanner
import stapel.ui.StapelIconIds
import stapel.ui.LocalStapelImagePicker
import stapel.ui.LocalStapelImages
import stapel.ui.PickedImage
import stapel.ui.StapelMediaViewer
import stapel.ui.StapelPage
import stapel.ui.StapelProgress
import stapel.ui.StapelSnackbarHostState
import stapel.ui.StapelTone
import stapel.ui.rememberTrack
import stapel.ui.tracked
import stapel.ui.skin.BadgeSize
import stapel.ui.skin.ButtonSpec
import stapel.ui.skin.ButtonVariant
import stapel.ui.skin.IconButtonSpec
import stapel.ui.stapelString
import stapel.i18n.StringKey
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.style.TextAlign

/** Room left above the oldest unread message when a thread opens on it. */
private val UNREAD_LANDING_MARGIN = 24.dp

/**
 * Told whether the full-screen viewer is open (the binding turns the host's swipe back off meanwhile:
 * the viewer pages sideways). Internal: the screen and its binding agree on it, nothing else.
 */
internal val LocalChatViewerShown: ProvidableCompositionLocal<(Boolean) -> Unit> = staticCompositionLocalOf { {} }

/** Pages of history fetched while looking for a quoted message before giving up. */
private const val QUOTE_JUMP_MAX_PAGES = 30

/**
 * The thread screen: a header (the title, then the transport word, typing or presence), the
 * degradation line when live updates are not working, the messages bottom-up with day chips and runs,
 * the floating composer with its reply / edit strip and the scroll-to-latest button. Stateless: the
 * state is [ThreadViewState], every action an intent; [onBack] null draws no back button (the first
 * screen of a detail pane). The header is the skin's top bar (`StapelPage`): back, the conversation's
 * avatar ([ChatPeople], the fallback ladder), the title and the status line, then the app's own buttons
 * ([ChatThreadSlots.headerActions]); under an app chrome that
 * names screens (the shell's top bar) the title, the status line and the avatar go to that chrome. A
 * tapped picture opens `StapelMediaViewer`, which covers the whole window under a window overlay host
 * (the shell), else this screen.
 *
 * Behaviour: opens so that the oldest message unread at open ([ThreadViewState.firstUnreadSeq]) is
 * visible near the top, else on the newest message, once per screen; follows new ones only while at
 * the bottom (a deliberate scroll up is never yanked down; an own send always scrolls down); reports the newest visible `seq` as
 * [ThreadIntent.Viewed]; asks [ThreadIntent.LoadOlder] near the top; a tapped quote scrolls to its
 * message (paging older history up to 30 pages) and flashes it, and so does the message a link names
 * ([ThreadViewState.focus]) once the presenter has it in the thread, in place of the unread landing.
 * When a message holds as many pictures as it takes ([ThreadViewState.attachmentRoom]) the attach button is
 * off and a line says why. Near [ThreadViewState.maxBodyLength] the composer counts the characters; over it
 * the send button is off, a line says why and the text stays as typed.
 *
 * A first load that failed shows the error's words and a retry ([ThreadIntent.Reload]).
 *
 * Pictures: with the app's picker ([LocalStapelImagePicker]) and an upload queue the attach button
 * opens the picker. With an [ImageEditRenderer][stapel.image.edit.ImageEditRenderer]
 * ([LocalChatImageEditRenderer]) one picked picture opens the preview ([pictureConfirm]: the picture
 * large, crop, draw, cancel, send) over the whole window, and confirming stages it and sends the
 * composer with its text ([ThreadIntent.AttachAndSend]); several are staged as thumbnails, and tapping one
 * opens the same preview on its pristine pick with its stored edit (a changed edit is
 * [ThreadIntent.ReplaceUpload], an unchanged one changes nothing). Without a renderer every pick is staged
 * ([ThreadIntent.Attach]) and thumbnails are not tappable. The host's swipe back is off while the preview
 * is open; platform back closes the editor (asking first when there are changes), then the preview.
 *
 * Voice messages ([LocalChatAudio]): with a recorder that is [stapel.audio.AudioRecorder.available] and
 * [ThreadViewState.canRecord], the voice button takes the send button's place while the composer is
 * empty ([ChatVoiceState] says how it behaves); a finished recording is sent as
 * [ThreadIntent.SendVoice], one that ended by itself is held as [ThreadIntent.StageVoice]. An edit, an opened
 * picture, a dialog or a sheet of the navigation host over the thread and a thread that turns read-only take the
 * recording's panel away: they end it the same way. Voice bubbles
 * play through the app's players, one at a time, and keep their position while scrolled away.
 *
 * The screen is of one conversation at a time: [onIntent] is the one of [state]'s. Given the state of another one it
 * starts anew: a recording under way is discarded, an open picture preview, the viewer and a menu are closed, the list opens
 * as on a new screen. What was being written stays with the conversation it was written in (its presenter's).
 */
@Composable
public fun ThreadScreen(
    state: ThreadViewState,
    onIntent: (ThreadIntent) -> Unit,
    onBack: (() -> Unit)?,
    modifier: Modifier = Modifier,
    snackbars: StapelSnackbarHostState? = null,
    listState: LazyListState = key(state.thread.conversationId) { rememberLazyListState() },
    voice: ChatVoiceState = key(state.thread.conversationId) { rememberChatVoiceState() },
    pictureConfirm: ChatPictureConfirmState = key(state.thread.conversationId) { rememberChatPictureConfirmState() },
) {
    val conversationId = state.thread.conversationId
    // One for the life of the screen: a picker opened in a conversation answers after another one took its place. A host
    // may keep one preview for all of them: it never stays open over another one.
    val confirmOf = remember { ShownIn(conversationId) }
    SideEffect {
        if (confirmOf.conversationId != conversationId) {
            confirmOf.conversationId = conversationId
            pictureConfirm.close()
        }
    }
    key(conversationId) {
        ConversationScreen(
            state, onIntent, onBack, modifier, snackbars, listState, voice, pictureConfirm,
            isCurrent = { confirmOf.conversationId == conversationId },
        )
    }
}

/** The conversation something hoisted was last shown in. */
private class ShownIn(var conversationId: String)

/** [ThreadScreen] of one conversation; [isCurrent] is false once another one took its place. */
@Composable
private fun ConversationScreen(
    state: ThreadViewState,
    onIntent: (ThreadIntent) -> Unit,
    onBack: (() -> Unit)?,
    modifier: Modifier,
    snackbars: StapelSnackbarHostState?,
    listState: LazyListState,
    voice: ChatVoiceState,
    pictureConfirm: ChatPictureConfirmState,
    isCurrent: () -> Boolean,
) {
    val clock = LocalChatClock.current
    val thread = state.thread
    val conversation = thread.conversation
    // Each line is composed always and chosen among afterwards. A composable call in the branch of an `if` behind `?:`
    // makes everything below it leave the composition when the branch changes: a recording is cancelled, the field loses focus.
    val transport = transportWord(thread.stream, state.realtime)
    val typing = typingLine(state)
    val presence = presenceLine(conversation, state.viewer, clock)
    // Before the first load the row is the list's: it names the conversation, its presence may be old.
    val subtitle = transport ?: typing ?: presence.takeIf { thread.shown }
    var viewing by remember { mutableStateOf<String?>(null) }
    val images = LocalStapelImages.current
    val reach = remember(images) { FileReach(images) }
    // What the viewer shows and what did not load in it; the thread behind it may have loaded another size.
    val viewerReach = remember(reach, viewing != null) { FileReach(images, known = reach) }
    // Decided when the viewer opens: a picture found to be gone while it is open is not taken from under the finger.
    val leftOut = remember(reach, viewing != null) {
        Snapshot.withoutReadObservation {
            threadPictures(state.items, state.localPictures).filter { it.id != viewing && reach.isGone(it.image) }.map { it.id }.toSet()
        }
    }
    val pictures = remember(state.items, state.localPictures, leftOut) { threadPictures(state.items, state.localPictures).filter { it.id !in leftOut } }
    val start = viewing?.let { id -> pictures.indexOfFirst { it.id == id } } ?: -1
    // The open picture left the thread (deleted, or its message got another id): the viewer is closed with it.
    SideEffect { if (start < 0) viewing = null }
    val title = conversationTitle(conversation, state.viewer)
    val navigation = onBack?.let { IconButtonSpec(StapelIconIds.ArrowBack, stapelString(ChatUiStrings.Back), it, event = ChatUiEvents.ThreadClosed) }
    val ownAvatar = LocalChatThreadSlots.current.headerAvatar?.invoke(conversation)
    val roomGlyph = conversation != null && conversation.kind != ConversationResponseKind.Direct && conversation.counterpart(state.viewer) == null
    val usualAvatar = conversationAvatar(conversation, state.viewer, AvatarSize.Medium, ChatTestTags.HEADER_AVATAR, roomGlyph)
    val avatar = ownAvatar ?: usualAvatar.takeIf { conversation != null }
    val renderer = LocalChatImageEditRenderer.current
    val confirmOpen = renderer != null && pictureConfirm.isOpen && isCurrent()
    val viewerOpen = start >= 0 || confirmOpen
    val reportViewer = LocalChatViewerShown.current
    val screenScope = rememberCoroutineScope()
    DisposableEffect(viewerOpen, reportViewer) {
        reportViewer(viewerOpen)
        onDispose { if (viewerOpen) reportViewer(false) }
    }
    CompositionLocalProvider(LocalStapelImages provides reach, LocalFileReach provides reach) {
    Box(modifier) {
        StapelPage(
            modifier = Modifier.fillMaxSize(),
            title = title,
            subtitle = subtitle,
            avatar = avatar,
            navigation = navigation,
            actions = LocalChatThreadSlots.current.headerActions?.invoke(conversation).orEmpty(),
            scrollable = false,
            edgeToEdge = true,
            snackbars = snackbars,
            // The bottom stays with the composer: the messages run under the home indicator and the keyboard's edge.
            insets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
        ) {
            // Floating top chrome lies over the thread: the messages scroll under it, the banner sits below it.
            val topRoom = LocalStapelTopChromeInset.current
            val degradation: @Composable () -> Unit = { DegradationLine(thread.stream, state.realtime, "thread") { onIntent(ThreadIntent.Reconnect) } }
            if (topRoom == 0.dp) degradation()
            Box(Modifier.weight(1f).fillMaxWidth()) {
                val palette = chatSkin().palette()
                when {
                    !thread.shown && thread.error != null -> Box(Modifier.fillMaxSize().background(palette.background).padding(top = topRoom).padding(16.dp)) {
                        ErrorState(
                            thread.error!!,
                            retry = TrackedAction({ onIntent(ThreadIntent.Reload) }, ChatUiEvents.ThreadReloadTapped),
                            testTag = ChatTestTags.THREAD_ERROR,
                        )
                    }
                    thread.access == ThreadAccess.Ended(ChatKickReason.AccessRevoked) -> Box(
                        Modifier.fillMaxSize().background(palette.background).padding(top = topRoom).padding(16.dp).testTag(ChatTestTags.ENDED),
                        contentAlignment = Alignment.Center,
                    ) {
                        EmptyState(stapelString(ChatStrings.TransportRevoked))
                    }
                    !thread.shown -> Box(Modifier.fillMaxSize().background(palette.background).padding(top = topRoom), contentAlignment = Alignment.Center) {
                        StapelProgress(label = stapelString(ChatStrings.ThreadLoading))
                    }
                    else -> CompositionLocalProvider(LocalOpenPicture provides { id -> viewing = id }) {
                        ThreadBody(state, onIntent, listState, voice, pictureConfirm.takeIf { renderer != null }, isCurrent, covered = viewerOpen)
                    }
                }
                if (topRoom > 0.dp) Box(Modifier.fillMaxWidth().padding(top = topRoom)) { degradation() }
            }
        }
        if (start >= 0) CompositionLocalProvider(LocalStapelImages provides viewerReach) {
            StapelMediaViewer(
                images = pictures.map { it.image },
                initialIndex = start,
                onDismiss = { viewing = null },
                names = pictures.map {
                    stapelString(
                        when {
                            viewerReach.isGone(it.image) -> ChatUiStrings.AttachmentUnavailable
                            viewerReach.hasFailed(it.image) -> ChatUiStrings.AttachmentFailed
                            else -> ChatStrings.AttachmentImageAlt
                        },
                    )
                },
                closeLabel = stapelString(ChatUiStrings.ViewerClose),
                position = viewerPosition(),
                testTag = ChatTestTags.VIEWER,
            )
        }
        if (renderer != null && confirmOpen) PictureConfirm(pictureConfirm, renderer, screenScope, onIntent)
    }
    }
}

@Composable
private fun viewerPosition(): (Int, Int) -> String {
    val template = stapelString(ChatUiStrings.ViewerPosition, "index" to "{index}", "count" to "{count}")
    return remember(template) { { i, n -> template.replace("{index}", (i + 1).toString()).replace("{count}", n.toString()) } }
}

@Composable
private fun ThreadBody(
    state: ThreadViewState,
    onIntent: (ThreadIntent) -> Unit,
    listState: LazyListState,
    voice: ChatVoiceState,
    confirm: ChatPictureConfirmState?,
    isCurrent: () -> Boolean,
    covered: Boolean,
) {
    val audio = LocalChatAudio.current
    val playback = rememberVoicePlayback(audio.players)
    val latestIntent by rememberUpdatedState(onIntent)
    val track = rememberTrack()
    BindVoice(voice, audio, { latestIntent(ThreadIntent.SendVoice(it)) }, { latestIntent(ThreadIntent.StageVoice(it)) })
    // The microphone is on only while its panel is in sight: what takes the panel's place ends the recording as the draft.
    val recording = voice.active
    val phase = voice.phase
    val overlaid = LocalChatThreadCovered.current
    val hidden = covered || overlaid || state.editing != null || !state.thread.access.canWrite
    SideEffect { if (hidden && phase != VoicePhase.Idle) voice.keep() }
    // An edit takes the composer: the draft waits under it.
    val draft = state.voiceDraft.takeIf { state.editing == null }
    val explains = state.editing != null && voice.hint != null
    val composerVoice = if (recording || explains || draft != null || (audio.recorder.available && state.canRecord)) {
        ComposerVoice(
            voice, draft,
            onSendDraft = {
                track(ChatUiEvents.VoiceSent, mapOf("via" to "draft"))
                onIntent(ThreadIntent.SendVoiceDraft)
            },
            onDiscardDraft = { onIntent(ThreadIntent.DiscardVoiceDraft) },
            onOpenSettings = audio.onOpenSettings,
        )
    } else {
        null
    }
    CompositionLocalProvider(LocalVoicePlayback provides playback) { ThreadContent(state, onIntent, listState, composerVoice, confirm, isCurrent) }
}

@Composable
private fun ThreadContent(
    state: ThreadViewState,
    onIntent: (ThreadIntent) -> Unit,
    listState: LazyListState,
    composerVoice: ComposerVoice?,
    confirm: ChatPictureConfirmState?,
    isCurrent: () -> Boolean,
) {
    val skin = chatSkin()
    val palette = skin.palette()
    val clock = LocalChatClock.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val track = rememberTrack()
    val topRoom = LocalStapelTopChromeInset.current
    val thread = state.thread
    val rows = remember(state.items, clock.zone, thread.hasOlder) { threadRows(state.items, clock.zone, thread.hasOlder) }
    val newestFirst = remember(rows) { rows.asReversed() }
    var highlighted by remember { mutableStateOf<String?>(null) }
    val flash = remember { Animatable(0f) }
    var seen by remember { mutableLongStateOf(0L) }
    val group = state.thread.conversation?.let { it.kind == ConversationResponseKind.Group || it.others(state.viewer).size > 1 } == true
    val latestRows by rememberUpdatedState(newestFirst)
    val latestState by rememberUpdatedState(state)
    val still = LocalStapelReduceMotion.current

    fun indexOf(messageId: String): Int = latestRows.indexOfFirst { it.isMessage(messageId) }

    /** Scrolls to [messageId], paging older history until it is there, and flashes it; nothing when it is not found. */
    suspend fun reveal(messageId: String) {
        var index = indexOf(messageId)
        var pages = 0
        while (index < 0 && pages < QUOTE_JUMP_MAX_PAGES && latestState.thread.hasOlder) {
            val before = latestRows.size
            onIntent(ThreadIntent.LoadOlder)
            pages++
            withTimeoutOrNull(8_000) {
                snapshotFlow { latestState.thread.loadingOlder to latestRows.size }.first { (loading, size) -> !loading && size != before }
            } ?: break
            index = indexOf(messageId)
        }
        if (index < 0) return
        if (still) listState.scrollToItem(index) else listState.animateScrollToItem(index)
        highlighted = messageId
        flash.snapTo(1f)
        kotlinx.coroutines.delay(700)
        flash.animateTo(0f, tween(500))
        highlighted = null
    }

    fun jumpTo(messageId: String) {
        scope.launch { reveal(messageId) }
    }

    // A message a link names: the presenter brings it into the thread, this scrolls to it once its row is
    // there and the list is laid out (its first layout may still scroll).
    val focus = state.focus
    LaunchedEffect(focus) {
        if (focus == null) return@LaunchedEffect
        snapshotFlow { latestRows.any { it.isMessage(focus) } && listState.layoutInfo.totalItemsCount > 0 }.first { it }
        repeat(2) { withFrameNanos { } }
        reveal(focus)
        onIntent(ThreadIntent.MessageShown)
    }

    // Follow the newest row only from the bottom; an own send always goes down. "At the bottom" is the
    // row that was newest when the list last sat there, by key: the list keeps its position by key, so a
    // burst arriving between two layouts moves the first visible index by more than one, and an index
    // test would drop the follow halfway through the burst.
    val bottomKey = remember { mutableStateOf<Any?>(null) }
    LaunchedEffect(listState) {
        snapshotFlow { if (listState.firstVisibleItemIndex == 0) listState.layoutInfo.visibleItemsInfo.firstOrNull()?.key else null }
            .collect { key -> if (key != null) bottomKey.value = key }
    }
    val newestKey = newestFirst.firstOrNull()?.key
    LaunchedEffect(newestKey) {
        // Decide on the layout that holds the new rows: before it, the list still reports the old position.
        val size = newestFirst.size
        snapshotFlow { listState.layoutInfo.totalItemsCount }.first { it == size }
        // That emission is born in a measure pass and may resume inside it; `scrollToItem` forces a
        // remeasure, which Compose forbids there ("performMeasureAndLayout called during measure layout").
        // A frame callback runs before the frame's measure, never inside one.
        withFrameNanos { }
        val newest = newestFirst.firstOrNull()
        val anchor = newestFirst.indexOfFirst { it.key == bottomKey.value }.coerceAtLeast(0)
        val follow = listState.firstVisibleItemIndex <= anchor + 1 || (newest as? ThreadRow.Bubble)?.item is ThreadItem.Pending
        // Already on the newest row (a thread that just opened): nothing to scroll, so nothing waits for a layout.
        val atNewest = listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0
        if (!follow) bottomKey.value = null
        // Rows arriving while a linked message is being brought into view do not pull the list away from it.
        if (follow && !atNewest && latestState.focus == null) listState.scrollToItem(0)
    }
    // Once per screen (kept across a width change and a configuration change): land on the oldest unread.
    // Done in the list's own measure pass, not in an effect: the landing is a function of the measured
    // rows, never of when a coroutine happens to run.
    val landed = rememberSaveable { mutableStateOf(false) }
    val landing = remember { UnreadLanding() }
    val margin = with(density) { UNREAD_LANDING_MARGIN.toPx() }
    val landingTarget by rememberUpdatedState(state.firstUnreadSeq.takeIf { state.focus == null })
    val landOnUnread = Modifier.layout { measurable, constraints ->
        val placeable = measurable.measure(constraints)
        Snapshot.withoutReadObservation {
            if (!landed.value && latestRows.isNotEmpty()) {
                if (landing.step(listState, latestRows, landingTarget, margin)) landed.value = true
            }
        }
        layout(placeable.width, placeable.height) { placeable.place(0, 0) }
    }
    // Delivered / read up to the newest visible message. Visible rows are matched by key: the layout's
    // indices belong to the last measured list, and rows that just arrived shift them.
    val seqByKey = remember(newestFirst) {
        newestFirst.mapNotNull { r -> (r as? ThreadRow.Bubble)?.message?.seq?.let { seq -> r.key to seq } }.toMap()
    }
    val latestSeqByKey by rememberUpdatedState(seqByKey)
    LaunchedEffect(listState) {
        snapshotFlow {
            val seqs = latestSeqByKey
            listState.layoutInfo.visibleItemsInfo.maxOfOrNull { info -> seqs[info.key] ?: 0L } ?: 0L
        }.distinctUntilChanged().collect { seq ->
            if (seq > seen) {
                seen = seq
                onIntent(ThreadIntent.Viewed(seq))
            }
        }
    }
    // Older history near the top.
    LaunchedEffect(listState) {
        snapshotFlow {
            val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            last >= listState.layoutInfo.totalItemsCount - 4
        }.distinctUntilChanged().collect { nearTop ->
            if (nearTop && latestState.thread.hasOlder && !latestState.thread.loadingOlder) onIntent(ThreadIntent.LoadOlder)
        }
    }
    val awayFromBottom by remember { derivedStateOf { listState.firstVisibleItemIndex > 1 } }
    // Newer than the newest row seen is below the viewport (the newest rows are at the bottom).
    val unreadBelow by remember(newestFirst) {
        derivedStateOf {
            newestFirst.count { r -> r is ThreadRow.Bubble && !r.mine && (r.message?.seq ?: 0L) > seen }
        }
    }
    val strip = when {
        state.editing != null -> thread.messages.firstOrNull { it.id == state.editing }?.let { ComposerStrip(true, null, previewOf(it)) }
        state.replyTo != null -> (state.items.firstOrNull { it is ThreadItem.Message && it.message.id == state.replyTo } as ThreadItem.Message?)
            ?.let { ComposerStrip(false, authorOf(it), previewOf(it.message)) }
        else -> null
    }
    val picker = LocalStapelImagePicker.current
    // One picture opens the preview (when the app can edit pictures); several are staged as they are.
    val room = (state.attachmentRoom ?: MAX_PICK).coerceAtMost(MAX_PICK)
    val picked: (List<PickedImage>) -> Unit = { all ->
        val pictures = all.take(room)
        when {
            // Picked for a conversation that is no longer here: never staged in another one.
            pictures.isEmpty() || !isCurrent() -> Unit
            pictures.size == 1 && confirm != null -> confirm.openPicked(pictures.single().toPictureToSend())
            else -> onIntent(ThreadIntent.Attach(pictures.map { it.toPictureToSend() }))
        }
    }
    val attach = picker.rememberLauncher(room.coerceAtLeast(1), picked)
    val offersPictures = picker.available && state.canAttach
    val canPick = offersPictures && room > 0
    // Pictures dropped on the window or pasted into it (the browser picker) go where picked ones go.
    val latestPicked by rememberUpdatedState(picked)
    // The picker opens within the tap (a browser allows it only there), unless this screen still has every file.
    val chooseAgain: (OutboxEntry) -> Unit = { entry ->
        onIntent(ThreadIntent.ChooseAgain(entry.clientMsgId))
        val held = entry.attachments.isNotEmpty() && entry.attachments.all { attachmentKey(it) in state.sentPictures }
        // An edit offers no pictures; it ends with this choice.
        val afterEdit = state.editing != null && picker.available && room > 0 && (state.maxAttachments ?: 0) > 0
        if ((canPick || afterEdit) && !held) {
            composerVoice?.state?.keep()
            attach()
        }
    }
    val latestRoom by rememberUpdatedState(room)
    LaunchedEffect(picker, canPick) {
        if (canPick) {
            picker.arrivals.collect { arrived ->
                val pictures = arrived.pictures.take(latestRoom)
                track(ChatUiEvents.PicturesArrived, mapOf("via" to arrived.via.name.lowercase(), "count" to pictures.size.toString()))
                latestPicked(pictures)
            }
        }
    }
    // The composer is measured first and the list is laid out under it in the same pass: its bottom
    // padding is a function of this frame's composer, never of a height remembered from an earlier one.
    // The skin's chrome host: under a glass skin the message area is captured once and the composer, the
    // strips and the round button drawn over it sample it; under docked chrome this is the layout as it is.
    StapelTheme.skin.extension(SkinChromeKey).Host { contentArea ->
    SubcomposeLayout(Modifier.fillMaxSize()) { constraints ->
        val readOnly = readOnlyKey(thread.access)
        val composer = subcompose(ThreadSlot.Composer) {
            if (readOnly != null) {
                ReadOnlyBar(stapelString(readOnly), Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)))
            } else Composer(
                state.composer,
                strip,
                { onIntent(ThreadIntent.ComposerChanged(it)) },
                {
                    if (state.editing != null) {
                        track(ChatUiEvents.EditSaved)
                    } else {
                        track(
                            ChatUiEvents.MessageSent,
                            mapOf("kind" to if (state.staged.isEmpty()) "text" else "pictures", "reply" to (state.replyTo != null).toString()),
                        )
                    }
                    onIntent(ThreadIntent.Send)
                },
                {
                    if (state.editing != null) {
                        track(ChatUiEvents.EditCancelled)
                        onIntent(ThreadIntent.StartEdit(null))
                    } else {
                        track(ChatUiEvents.ReplyCancelled)
                        onIntent(ThreadIntent.ReplyTo(null))
                    }
                },
                Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)),
                ComposerPictures(
                    staged = state.staged,
                    onAttach = if (offersPictures) attach else null,
                    onRetry = { onIntent(ThreadIntent.RetryUpload(it)) },
                    onRemove = { onIntent(ThreadIntent.RemoveUpload(it)) },
                    onPaste = if (canPick) ({ scope.launch { picked(picker.fromClipboard()) } }) else null,
                    onOpen = confirm?.takeIf { state.canAttach }?.let { c -> { staged -> c.openStaged(staged) } },
                    limit = if (offersPictures && room == 0) state.maxAttachments else null,
                ),
                canSend = state.canSend,
                voice = composerVoice,
                maxLength = state.maxBodyLength,
            )
        }.map { it.measure(constraints.copy(minHeight = 0)) }
        val composerPx = composer.maxOfOrNull { it.height } ?: 0
        val composerHeight = composerPx.toDp()
        val body = subcompose(ThreadSlot.Body) {
            skin.Backdrop(Modifier.fillMaxSize().then(contentArea).background(palette.background)) {
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val maxBubble = bubbleMaxWidth(maxWidth)
                    if (rows.isEmpty()) {
                        Box(Modifier.fillMaxSize().padding(bottom = composerHeight), contentAlignment = Alignment.Center) {
                            EmptyState(stapelString(ChatStrings.ThreadEmpty))
                        }
                    }
                    LazyColumn(
                        Modifier.fillMaxSize().then(landOnUnread).testTag(ChatTestTags.THREAD),
                        state = listState,
                        reverseLayout = true,
                        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 8.dp + topRoom, bottom = composerHeight + 4.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.Bottom),
                    ) {
                        items(newestFirst, key = { it.key }) { row ->
                            when (row) {
                                is ThreadRow.Day -> ThreadChip(dayLabel(row.day, clock))
                                is ThreadRow.System -> ThreadChip(
                                    systemLineText(row.message.body),
                                    onClick = LocalChatThreadSlots.current.systemLineAction?.invoke(row.message.body),
                                    pillTag = ChatTestTags.systemLine(row.message.id),
                                )
                                is ThreadRow.Bubble -> BubbleRow(row, state, onIntent, group, maxBubble, if (highlighted != null && row.message?.id == highlighted) flash.value else 0f, ::jumpTo, chooseAgain)
                            }
                        }
                        if (thread.loadingOlder) {
                            item(key = "older") {
                                Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) { StapelProgress() }
                            }
                        }
                    }
                }
            }
        }.map { it.measure(constraints) }
        val latest = subcompose(ThreadSlot.Latest) {
            Box(Modifier.fillMaxSize()) {
                AnimatedVisibility(
                    visible = awayFromBottom,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(end = 10.dp, bottom = composerHeight + 4.dp),
                    enter = fadeIn(),
                    exit = fadeOut(),
                ) {
                    LatestButton(unreadBelow) { scope.launch { if (still) listState.scrollToItem(0) else listState.animateScrollToItem(0) } }
                }
            }
        }.map { it.measure(constraints) }
        layout(constraints.maxWidth, constraints.maxHeight) {
            body.forEach { it.place(0, 0) }
            latest.forEach { it.place(0, 0) }
            composer.forEach { it.place(0, constraints.maxHeight - it.height) }
        }
    }
    }
}

/**
 * Lands a freshly opened thread on its oldest unread row, from inside the list's measure pass: the row
 * is asked to be at the start (the bottom of the reversed list), lifted by the room left above it so
 * it sits [UNREAD_LANDING_MARGIN] below the top when the rows below fill the screen. A row not measured
 * yet is first asked for alone; its size is known on the next pass.
 */
private class UnreadLanding {
    private var asked = false

    /** One pass; true when the landing is finished (or there is nothing to land on). */
    fun step(list: LazyListState, rows: List<ThreadRow>, seq: Long?, margin: Float): Boolean {
        seq ?: return true
        val index = rows.indexOfFirst { it is ThreadRow.Bubble && it.message?.seq == seq }
        if (index <= 0) return true
        val info = list.layoutInfo
        val item = info.visibleItemsInfo.firstOrNull { it.index == index }
        if (item == null) {
            if (asked) return true
            asked = true
            list.requestScrollToItem(index)
            return false
        }
        val room = info.viewportSize.height - info.beforeContentPadding - info.afterContentPadding - item.size - margin
        // Already on the newest row with the unread one low enough to read from its start: there is
        // nowhere to go (asking anyway moves the reported position for a frame).
        if (!list.canScrollBackward && item.offset <= room) return true
        // The reversed list starts at the bottom: a negative offset lifts the row toward the top.
        list.requestScrollToItem(index, if (room > 0f) -room.toInt() else 0)
        return true
    }
}

/** Whether this row draws the committed message [id]. */
private fun ThreadRow.isMessage(id: String): Boolean = when (this) {
    is ThreadRow.Bubble -> message?.id == id
    is ThreadRow.System -> message.id == id
    is ThreadRow.Day -> false
}

/** The parts of the thread body, measured composer first. */
private enum class ThreadSlot { Composer, Body, Latest }

@Composable
private fun BubbleRow(
    row: ThreadRow.Bubble,
    state: ThreadViewState,
    onIntent: (ThreadIntent) -> Unit,
    group: Boolean,
    maxBubble: androidx.compose.ui.unit.Dp,
    highlight: Float,
    jumpTo: (String) -> Unit,
    onChooseAgain: (OutboxEntry) -> Unit,
) {
    val palette = chatSkin().palette()
    val copy = rememberCopy()
    Box(Modifier.padding(top = if (row.groupedAbove) 0.dp else 4.dp)) {
        when (val item = row.item) {
            is ThreadItem.Pending -> PendingBubble(
                row, item.entry, quoteOf(item.entry.replyTo, state.items, state.thread.hasOlder, jumpTo, state.thread.purged), maxBubble,
                { onIntent(ThreadIntent.Retry(item.entry.clientMsgId)) },
                { onIntent(ThreadIntent.Discard(item.entry.clientMsgId)) },
                state.localPictures,
                item.entry.body.takeIf { it.isNotBlank() }?.let { body -> { copy(body) } },
                { onChooseAgain(item.entry) },
            )
            is ThreadItem.Message -> {
                val message = item.message
                // A hidden message offers nothing; a read-only thread offers only what writes nothing.
                val writable = state.thread.access.canWrite && message.replyable
                val reply = { onIntent(ThreadIntent.ReplyTo(message.id)) }
                val actions = BubbleActions(
                    onReply = reply.takeIf { writable },
                    onCopy = message.body.takeIf { it.isNotBlank() && !message.hidden }?.let { body -> { copy(body) } },
                    onEdit = if (writable && item.mine && message.body.isNotBlank()) ({ onIntent(ThreadIntent.StartEdit(message.id)) }) else null,
                    onDelete = if (writable && item.mine) ({ onIntent(ThreadIntent.Delete(message.id)) }) else null,
                    custom = LocalChatThreadSlots.current.messageActions.filter { it.visible(message, item.mine) }.map { a ->
                        MenuItemSpec(
                            a.label, { a.onClick(message) }, icon = a.icon, destructive = a.destructive, testTag = ChatTestTags.menuAction(a.id),
                            event = ChatUiEvents.MessageActionChosen.with("action" to a.id),
                        )
                    },
                )
                val introduced = group && !item.mine && row.firstOfRun
                val author = if (introduced) item.message.senderId?.let { LocalChatPeople.current.person(it) } else null
                val name = if (introduced) author?.name ?: stapelString(ChatStrings.PersonSomeone) else null
                SwipeToReply(enabled = writable, accent = palette.accent, onReply = reply, testTag = ChatTestTags.swipeReply(message.id)) {
                    MessageBubble(
                        row, message, item.readByAll, name, quoteOf(message.replyTo, state.items, state.thread.hasOlder, jumpTo, state.thread.purged),
                        actions, maxBubble, highlight, localVoice = message.clientMsgId?.let { state.localVoices[it] },
                        senderSubtitle = author?.subtitle,
                    )
                }
            }
        }
    }
}

/** The line in the composer's place for [access], or null while the viewer can write. */
internal fun readOnlyKey(access: ThreadAccess): StringKey? = when (access) {
    ThreadAccess.Writable -> null
    ThreadAccess.RoomClosed -> ChatUiStrings.ReadOnlyClosed
    ThreadAccess.WriteForbidden -> ChatUiStrings.ReadOnlyForbidden
    is ThreadAccess.Ended -> when (access.reason) {
        ChatKickReason.AccessRevoked -> ChatStrings.TransportRevoked
        ChatKickReason.LeftConversation -> ChatUiStrings.EndedLeft
        ChatKickReason.RemovedFromConversation -> ChatUiStrings.EndedRemoved
        else -> ChatUiStrings.EndedOther
    }
}

/** What replaces the composer while the thread is read-only: the reason, on the composer's floating surface. */
@Composable
private fun ReadOnlyBar(text: String, modifier: Modifier = Modifier) {
    val skin = chatSkin()
    Box(modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp)) {
        skin.Floating(RoundedCornerShape(ComposerMetrics.Corner), Modifier.fillMaxWidth().testTag(ChatTestTags.READ_ONLY)) {
            StapelText(
                text,
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                style = StapelTheme.type.caption,
                color = StapelTheme.colors.textMuted,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** The round "to the latest" button with the count of unread messages below the viewport. */
@Composable
private fun LatestButton(unread: Int, onClick: () -> Unit) {
    val tap = tracked(ChatUiEvents.LatestTapped.with("unread" to unread.toString())) { onClick() }
    val skin = chatSkin()
    val colors = stapel.ui.StapelTheme.colors
    val label = stapelString(ChatUiStrings.Latest)
    StapelBadge(count = unread.takeIf { it > 0 }, tone = StapelTone.Info, size = BadgeSize.Medium) {
        skin.Floating(CircleShape, Modifier.size(46.dp)) {
            Box(
                Modifier.size(46.dp).clip(CircleShape).clickable(role = Role.Button, onClick = tap)
                    .semantics { contentDescription = label }.testTag(ChatTestTags.LATEST),
                contentAlignment = Alignment.Center,
            ) { ChatGlyph(ChatIconIds.ArrowDown, colors.textMuted) }
        }
    }
}

/** "typing…" for the other person of a direct conversation, "{name} is typing…" in a group; null when nobody is. */
@Composable
private fun typingLine(state: ThreadViewState): String? {
    val typing = state.thread.activity.firstOrNull { it.state == "typing" } ?: return null
    val direct = state.thread.conversation?.counterpart(state.viewer) != null
    if (direct) return stapelString(ChatUiStrings.Typing)
    val name = LocalChatPeople.current.person(typing.userId)?.name ?: stapelString(ChatStrings.PersonSomeone)
    return stapelString(ChatUiStrings.TypingNamed, "name" to name)
}

/**
 * The named silence as a line under the header: a refused stream's verdict, or the aggregate's
 * degradation, with "Reconnect" where trying again can help. Nothing while live updates work.
 */
@Composable
internal fun DegradationLine(stream: stapel.realtime.StreamStatus?, realtime: stapel.realtime.RealtimeState, screen: String, onReconnect: () -> Unit) {
    val key = degradationKey(stream, realtime) ?: return
    val refused = stream?.state == StreamState.Refused || realtime.degradation?.kind == RealtimeDegradation.Kind.Refused
    StapelBanner(
        tone = if (refused) StapelTone.Error else StapelTone.Warning,
        message = stapelString(key),
        modifier = Modifier.padding(horizontal = stapel.ui.StapelTheme.layout.pageGutter).fillMaxWidth(),
        action = if (refused) null else ButtonSpec(
            stapelString(ChatUiStrings.Reconnect), onReconnect, variant = ButtonVariant.Secondary,
            event = ChatUiEvents.Reconnected.with("screen" to screen),
        ),
        testTag = ChatTestTags.DEGRADED,
    )
}

/** Writes text to the clipboard (the common clipboard API takes a platform entry; the text one is the portable path). */
@Suppress("DEPRECATION")
@Composable
private fun rememberCopy(): (String) -> Unit {
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    return remember(clipboard) { { text: String -> clipboard.setText(androidx.compose.ui.text.AnnotatedString(text)) } }
}
