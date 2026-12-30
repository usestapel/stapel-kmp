package stapel.chat.ui.demo

import stapel.result.ErrorEnvelope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import stapel.chat.api.error.ChatApiError
import stapel.chat.api.model.AttachmentResponse
import stapel.chat.api.model.ConversationResponseState
import stapel.chat.model.Activity
import stapel.chat.model.ChatKickReason
import stapel.chat.model.SendRefusal
import stapel.chat.model.ThreadAccess
import stapel.chat.presentation.ConversationListState
import stapel.chat.people.ChatPeopleAnswer
import stapel.chat.people.ChatPeopleDirectory
import stapel.chat.presentation.DirectOpenState
import stapel.chat.presentation.PeoplePickerState
import stapel.chat.ui.ChatThreadSlots
import stapel.chat.ui.ChatUiBundle
import stapel.chat.ui.DirectOpenScreen
import stapel.chat.ui.LocalChatPeopleDirectory
import stapel.chat.ui.LocalChatThreadSlots
import stapel.chat.ui.PeoplePickerScreen
import stapel.ui.StapelIconIds
import stapel.runtime.Untracked
import stapel.ui.skin.IconButtonSpec
import stapel.image.editor.ImageEditorBundle
import stapel.chat.ui.ConversationListScreen
import stapel.chat.ui.LocalChatClock
import stapel.chat.ui.LocalChatPeople
import stapel.chat.ui.ThreadScreen
import stapel.chat.ui.chatErrorCatalogs
import stapel.realtime.RealtimeDegradation
import stapel.realtime.RealtimeState
import stapel.realtime.StreamState
import stapel.realtime.StreamStatus
import stapel.result.TransportFailure
import stapel.result.text.ErrorTextResolver
import stapel.showcase.Story
import stapel.showcase.StoryCatalog
import stapel.showcase.StoryEnvironment
import stapel.showcase.StoryKind
import stapel.showcase.StoryScope
import stapel.showcase.StoryState
import stapel.showcase.StoryTarget
import stapel.ui.LocalStapelErrorText
import androidx.compose.ui.graphics.painter.Painter
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import stapel.image.ImageError
import stapel.image.ImageRequest
import stapel.ui.LocalStapelImages
import stapel.ui.StapelImages
import stapel.ui.LocalStapelImagePicker
import stapel.ui.PickedImage
import stapel.ui.StapelImagePicker
import stapel.ui.StapelImageState
import stapel.ui.StapelTheme
import stapel.chat.upload.StagePhase
import androidx.compose.ui.graphics.painter.ColorPainter
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private fun chat(
    id: String,
    title: String,
    group: String,
    screen: String,
    states: List<StoryState> = emptyList(),
    skins: Set<String> = emptySet(),
    content: @Composable StoryScope.() -> Unit,
): Story = Story(id, title, group, StoryKind.Screen, states = states, covers = setOf(StoryTarget.Screen(screen)), skins = skins, content = content)

private fun picker(id: String, title: String, state: PeoplePickerState, states: List<StoryState> = emptyList(), skins: Set<String> = emptySet()): Story =
    chat(id, title, "People", "PeoplePicker", states, skins) { PeoplePickerScreen(state, { event(it.toString()) }, { event("back") }) }

/** Stories also recorded under the glass skin (its floating bar and composer over the thread). */
private val GLASS = setOf("Glass")

private val ru = listOf(StoryState.Default, StoryState("ru", "Russian", locale = "ru"))

private val S = ChatSamples

/** Files by name, and attachments the server gives no link to. */
private val linkless = run {
    fun none(type: String, name: String?) = AttachmentResponse(key = "$type/none", type = type, name = name, metaReason = "not_authorized", variants = emptyList())
    listOf(
        S.message(1, S.ANA, "The signed copy", S.now - 40.minutes, attachments = listOf(AttachmentResponse(key = "file/a", type = "file", name = "contract.pdf", href = "https://cdn.example/a.pdf"))),
        S.message(2, S.ANA, "", S.now - 35.minutes, attachments = listOf(none("image", "receipt.jpg"))),
        S.message(3, S.ME, "Photos and a video", S.now - 30.minutes, attachments = listOf(none("image", null), none("video", "tour.mp4"))),
        S.message(4, S.ANA, "", S.now - 20.minutes, attachments = listOf(none("audio", null).copy(durationMs = 14_000))),
        S.message(5, S.ME, "", S.now - 10.minutes, attachments = listOf(none("file", "estimate-2026.xlsx"))),
    )
}

/** A loader whose files are gone (`gone` in the address) or not to be had just now. */
private val Failing: StapelImages = object : StapelImages {
    @Composable
    override fun painter(source: String): Painter? = null

    @Composable
    override fun load(request: ImageRequest): StapelImageState = StapelImageState.Failed(ImageError.Http(if ("gone" in request.url) 404 else 503))
}

private val notLoaded = listOf(
    S.message(1, S.ANA, "Before and after", S.now - 40.minutes, attachments = listOf("gone", "later").map { name ->
        AttachmentResponse(key = "image/$name", type = "image", name = "$name.jpg", href = "https://cdn.example/$name.jpg", width = 800, height = 600)
    }),
)

/** What a thread opened again shows of sends that did not go. */
private val unsent = listOf(
    S.outbox("p-wait", "", attachments = listOf("image/a"), retryAt = S.now + 1.minutes),
    S.outbox("p-gone", "The receipt", attachments = listOf("image/b"), failure = "error.403.chat_attachment_not_owned"),
    S.outbox("p-cut", "The other side", failure = stapel.chat.model.OutboxEntry.UPLOAD_INTERRUPTED)
        .copy(attachments = listOf(JsonObject(mapOf("type" to JsonPrimitive("image"), "name" to JsonPrimitive("IMG_2.jpg"))))),
    S.outbox("p-odd", "See you at noon", failure = stapel.chat.model.OutboxEntry.UNREADABLE),
)

private val chatStories: List<Story> = listOf(
    chat("thread.unsent_narrow", "Thread, sends that did not go, on a 320 dp phone", "Thread", "Thread", listOf(StoryState("default", "320 dp", width = 320.dp))) {
        ThreadScreen(S.thread(pending = unsent), { event(it.toString()) }, { event("back") })
    },
    chat("thread.pictures_not_loaded_large_text", "Thread, a picture that is gone and one that did not load, text at 150 %", "Thread", "Thread") {
        val base = LocalDensity.current
        CompositionLocalProvider(LocalStapelImages provides Failing, LocalDensity provides Density(base.density, base.fontScale * 1.5f)) {
            ThreadScreen(S.thread(messages = notLoaded), { event(it.toString()) }, { event("back") })
        }
    },
    chat("thread.pictures_not_loaded", "Thread, a picture that is gone and one that did not load", "Thread", "Thread", ru) {
        CompositionLocalProvider(LocalStapelImages provides Failing) {
            ThreadScreen(S.thread(messages = notLoaded), { event(it.toString()) }, { event("back") })
        }
    },
    chat("thread.attachments_unavailable", "Thread, files by name and attachments without a link", "Thread", "Thread", ru) {
        ThreadScreen(S.thread(messages = linkless), { event(it.toString()) }, { event("back") })
    },
    chat("thread.refused_attachment", "Thread, a send refused because of its attachment", "Thread", "Thread", ru) {
        val refused = S.outbox("p-file", "Here is the estimate", failure = "error.403.chat_attachment_not_owned").copy(failureParams = mapOf("index" to "0"))
        ThreadScreen(S.thread(pending = listOf(refused)), { event(it.toString()) }, { event("back") })
    },
    chat("thread.unsent_reopened", "Thread, reopened: a picture waiting to be sent, a refused one, one not uploaded and a message an update could not read", "Thread", "Thread", ru) {
        ThreadScreen(S.thread(pending = unsent), { event(it.toString()) }, { event("back") })
    },
    chat("list.ready", "Conversations", "Conversations", "ConversationList", ru, GLASS) {
        ConversationListScreen(ConversationListState(S.conversations, loading = false, viewer = S.ME), { event(it.toString()) })
    },
    chat("list.selected", "Conversations, one open beside the list", "Conversations", "ConversationList") {
        ConversationListScreen(ConversationListState(S.conversations, loading = false, viewer = S.ME), { event(it.toString()) }, selected = "c-trip")
    },
    chat("list.loading", "Conversations, loading", "Conversations", "ConversationList") {
        ConversationListScreen(ConversationListState(), { event(it.toString()) })
    },
    chat("list.empty", "Conversations, none yet", "Conversations", "ConversationList") {
        ConversationListScreen(ConversationListState(loading = false, viewer = S.ME), { event(it.toString()) })
    },
    chat("list.offline", "Conversations, first load failed", "Conversations", "ConversationList") {
        ConversationListScreen(
            ConversationListState(loading = false, error = ChatApiError.Transport(TransportFailure.Offline("demo")), viewer = S.ME),
            { event(it.toString()) },
        )
    },
    chat("list.never_connected", "Conversations, live updates never connected", "Conversations", "ConversationList") {
        ConversationListScreen(
            ConversationListState(
                S.conversations, loading = false, viewer = S.ME,
                realtime = RealtimeState(degradation = RealtimeDegradation(RealtimeDegradation.Kind.NeverConnected, S.now - 1.minutes, 3)),
            ),
            { event(it.toString()) },
        )
    },
    chat("list.start_direct", "Conversations, with \"New message\"", "Conversations", "ConversationList", ru, GLASS) {
        CompositionLocalProvider(LocalChatPeopleDirectory provides ChatPeopleDirectory { _, _ -> ChatPeopleAnswer.Page(S.contacts) }) {
            ConversationListScreen(ConversationListState(S.conversations, loading = false, viewer = S.ME, canStartDirect = true), { event(it.toString()) })
        }
    },
    picker("picker.ready", "People picker", PeoplePickerState(people = S.contacts, loading = false), ru, GLASS),
    picker("picker.loading", "People picker, looking people up", PeoplePickerState()),
    picker("picker.empty", "People picker, nobody to show", PeoplePickerState(loading = false), ru),
    picker("picker.nothing_found", "People picker, nobody matches", PeoplePickerState(query = "Zoe", loading = false)),
    picker(
        "picker.error", "People picker, the lookup failed",
        PeoplePickerState(loading = false, error = ChatApiError.Transport(TransportFailure.Offline("demo"))),
    ),
    picker("picker.no_permission", "People picker, not allowed to look people up", PeoplePickerState(loading = false, noPermission = true), ru),
    picker("picker.opening", "People picker, a conversation opening", PeoplePickerState(people = S.contacts, loading = false, opening = S.BEN)),
    picker("picker.refused", "People picker, the conversation was refused", PeoplePickerState(people = S.contacts, loading = false, openError = S.refused), ru, GLASS),
    chat("direct.opening", "A link to a person, the conversation opening", "People", "DirectOpen", ru) {
        DirectOpenScreen(DirectOpenState(S.ANA), { event(it.toString()) }, { event("back") })
    },
    chat("direct.refused", "A link to a person, refused", "People", "DirectOpen", ru) {
        DirectOpenScreen(DirectOpenState("u-unknown", S.refused), { event(it.toString()) }, { event("back") })
    },
    chat("direct.offline", "A link to a person, no connection", "People", "DirectOpen") {
        DirectOpenScreen(DirectOpenState(S.ANA, ChatApiError.Transport(TransportFailure.Offline("demo"))), { event(it.toString()) }, { event("back") })
    },
    chat("thread.header_actions", "Thread, the app's own buttons in the header", "Thread", "Thread", skins = GLASS) {
        val slots = ChatThreadSlots(headerActions = {
            listOf(IconButtonSpec(StapelIconIds.Search, "Search", { event("search") }, event = Untracked("a story")))
        })
        CompositionLocalProvider(LocalChatThreadSlots provides slots) {
            ThreadScreen(S.thread(), { event(it.toString()) }, { event("back") })
        }
    },
    chat("thread.refused", "Thread, a send refused without a reason", "Thread", "Thread", ru) {
        ThreadScreen(
            S.thread(pending = listOf(S.outbox("p1", "Are you there?", failure = SendRefusal.REST_SEND_REFUSED))),
            { event(it.toString()) }, { event("back") },
        )
    },
    chat("thread.waiting", "Thread, a send waiting to be retried", "Thread", "Thread", ru) {
        ThreadScreen(
            S.thread(pending = listOf(S.outbox("p1", "On my way", retryAt = S.now + 5.seconds))),
            { event(it.toString()) }, { event("back") },
        )
    },
    chat("thread.ready", "Thread", "Thread", "Thread", ru, GLASS) {
        ThreadScreen(S.thread(), { event(it.toString()) }, { event("back") })
    },
    chat("thread.unread", "Thread, opened on the oldest unread message", "Thread", "Thread") {
        ThreadScreen(S.thread(messages = S.catchUpMessages).copy(firstUnreadSeq = 8), { event(it.toString()) }, { event("back") })
    },
    chat("thread.detail_pane", "Thread, first screen of the detail pane (no back arrow)", "Thread", "Thread") {
        ThreadScreen(S.thread(), { event(it.toString()) }, null)
    },
    chat("thread.sending", "Thread, a message sending and one refused", "Thread", "Thread") {
        ThreadScreen(
            S.thread(pending = listOf(S.outbox("p1", "On my way"), S.outbox("p2", "Running five minutes late, sorry!", failure = "error.403.chat_not_participant"))),
            { event(it.toString()) }, { event("back") },
        )
    },
    chat("thread.replying", "Thread, replying", "Thread", "Thread", ru, GLASS) {
        ThreadScreen(S.thread().copy(replyTo = "m7", composer = "Great, I'll be there"), { event(it.toString()) }, { event("back") })
    },
    chat("thread.editing", "Thread, editing a message", "Thread", "Thread") {
        ThreadScreen(S.thread().copy(editing = "m6", composer = S.directMessages[5].body), { event(it.toString()) }, { event("back") })
    },
    chat("thread.typing", "Thread, the other person typing", "Thread", "Thread", ru) {
        ThreadScreen(S.thread(activity = listOf(Activity(S.ANA, "typing", S.now + 5.seconds))), { event(it.toString()) }, { event("back") })
    },
    chat("thread.reconnecting", "Thread, reconnecting", "Thread", "Thread") {
        ThreadScreen(S.thread(stream = StreamStatus("chat:conv:c-ana", StreamState.Reconnecting, attempt = 2)), { event(it.toString()) }, { event("back") })
    },
    chat("thread.revoked", "Thread, access revoked (nothing of it is kept)", "Thread", "Thread", ru) {
        val ended = S.thread(messages = emptyList(), stream = StreamStatus("chat:conv:c-ana", StreamState.Closed))
        ThreadScreen(
            // What the domain holds after access_revoked: no messages, no row, the stream let go.
            ended.copy(thread = ended.thread.copy(conversation = null, access = ThreadAccess.Ended(ChatKickReason.AccessRevoked))),
            { event(it.toString()) }, { event("back") },
        )
    },
    chat("thread.left", "Thread, ended after leaving it (history kept, read-only)", "Thread", "Thread") {
        val ended = S.thread(stream = StreamStatus("chat:conv:c-ana", StreamState.Closed))
        ThreadScreen(
            ended.copy(thread = ended.thread.copy(access = ThreadAccess.Ended(ChatKickReason.LeftConversation))),
            { event(it.toString()) }, { event("back") },
        )
    },
    chat("thread.hidden", "Thread, a message hidden by a moderator and a reply quoting it", "Thread", "Thread", ru) {
        val messages = S.directMessages.take(5) + listOf(
            S.message(8, S.ANA, "", S.now - 30.minutes).copy(hidden = true, hiddenAt = S.now - 10.minutes),
            S.message(9, S.ME, "What did it say?", S.now - 9.minutes, replyTo = "m8"),
        )
        ThreadScreen(S.thread(messages = messages, peerRead = 9), { event(it.toString()) }, { event("back") })
    },
    chat("thread.closed", "Thread, the room is closed (read-only)", "Thread", "Thread", ru, GLASS) {
        val closed = S.group.copy(state = ConversationResponseState.Closed)
        val state = S.thread(messages = S.groupMessages, conversation = closed, peerRead = 20)
        ThreadScreen(state.copy(thread = state.thread.copy(access = ThreadAccess.of(closed))), { event(it.toString()) }, { event("back") })
    },
    chat("thread.write_forbidden", "Thread, the viewer may read but not post", "Thread", "Thread") {
        val readOnly = S.group.copy(canPost = false)
        val state = S.thread(messages = S.groupMessages, conversation = readOnly, peerRead = 20)
        ThreadScreen(state.copy(thread = state.thread.copy(access = ThreadAccess.of(readOnly))), { event(it.toString()) }, { event("back") })
    },
    chat("thread.refused_room", "Thread, sends refused: the room closed, no right to post", "Thread", "Thread", ru) {
        ThreadScreen(
            S.thread(
                pending = listOf(
                    S.outbox("p1", "Is it still on?", failure = SendRefusal.REST_ROOM_CLOSED),
                    S.outbox("p2", "Hello?", failure = "write_forbidden"),
                ),
            ),
            { event(it.toString()) }, { event("back") },
        )
    },
    chat("thread.refused_reason", "Thread, sends refused: the server's own text, and a code nothing describes", "Thread", "Thread", ru) {
        ThreadScreen(
            S.thread(
                pending = listOf(
                    S.outbox("p1", "The whole story, from the beginning", failure = "too_long"),
                    S.outbox("p2", "Hello?", failure = "from_a_newer_server"),
                ),
            ),
            { event(it.toString()) }, { event("back") },
        )
    },
    chat("thread.group", "Thread, a group", "Thread", "Thread") {
        ThreadScreen(S.thread(messages = S.groupMessages, conversation = S.group, peerRead = 20), { event(it.toString()) }, { event("back") })
    },
    chat("thread.picture", "Thread, a picture", "Thread", "Thread") {
        val messages = S.directMessages.take(4) + listOf(
            S.message(8, S.ANA, "", S.now - 30.minutes, attachments = listOf(S.picture)),
            S.message(9, S.ANA, "This is the one from the ad", S.now - 29.minutes, attachments = listOf(S.picture)),
        )
        ThreadScreen(S.thread(messages = messages), { event(it.toString()) }, { event("back") })
    },
    chat("thread.pictures", "Thread, pictures: a stack, one sending, one with a caption", "Thread", "Thread") {
        val messages = S.directMessages.take(3) + listOf(
            S.message(8, S.ANA, "", S.now - 30.minutes, attachments = listOf(S.picture, S.portrait)),
            S.message(9, S.ME, "", S.now - 20.minutes, attachments = listOf(S.portrait)),
        )
        val pending = listOf(S.outbox("p1", "", attachments = listOf("image/new1")), S.outbox("p2", "And the receipt", attachments = listOf("image/new2")))
        LocalPictures {
            ThreadScreen(
                S.thread(messages = messages, pending = pending, peerRead = 9).copy(localPictures = mapOf("image/new1" to S.local(1), "image/new2" to S.local(2, 900, 1200))),
                { event(it.toString()) }, { event("back") },
            )
        }
    },
    chat("thread.attaching", "Thread, pictures staged: uploading, failed, ready", "Thread", "Thread", ru) {
        val staged = listOf(
            S.staged(1, StagePhase.Done("image/a", "image")),
            S.staged(2, StagePhase.Uploading(420_000, 1_000_000)),
            S.staged(3, StagePhase.Failed(TransportFailure.Offline("demo"), retryable = true)),
            S.staged(4, StagePhase.Preparing),
        )
        LocalPictures {
            ThreadScreen(S.thread().copy(canAttach = true, staged = staged, composer = "Here are the photos"), { event(it.toString()) }, { event("back") })
        }
    },
    chat("thread.attach_ready", "Thread, pictures ready to send", "Thread", "Thread") {
        LocalPictures {
            ThreadScreen(
                S.thread().copy(canAttach = true, staged = listOf(S.staged(1, StagePhase.Done("image/a", "image")), S.staged(2, StagePhase.Done("image/b", "image")))),
                { event(it.toString()) }, { event("back") },
            )
        }
    },
    chat("thread.attach_full", "Thread, as many pictures as one message takes", "Thread", "Thread", ru) {
        LocalPictures {
            ThreadScreen(
                S.thread().copy(canAttach = true, maxAttachments = 2, staged = listOf(S.staged(1, StagePhase.Done("image/a", "image")), S.staged(2, StagePhase.Done("image/b", "image")))),
                { event(it.toString()) }, { event("back") },
            )
        }
    },
    chat("thread.empty", "Thread, no messages yet", "Thread", "Thread", ru) {
        ThreadScreen(S.thread(messages = emptyList()), { event(it.toString()) }, { event("back") })
    },
    chat("thread.load_failed", "Thread, first load failed", "Thread", "Thread", ru) {
        val none = S.thread(messages = emptyList(), shown = false, stream = null)
        ThreadScreen(
            none.copy(thread = none.thread.copy(conversation = null, error = ChatApiError.Transport(TransportFailure.ServerFault(ErrorEnvelope.synthesized(500, "req-demo"))))),
            { event(it.toString()) }, { event("back") },
        )
    },
    chat("thread.load_failed_named", "Thread, first load failed, the conversation known from the list", "Thread", "Thread") {
        val none = S.thread(messages = emptyList(), shown = false, stream = null)
        ThreadScreen(
            none.copy(thread = none.thread.copy(error = ChatApiError.Transport(TransportFailure.ServerFault(ErrorEnvelope.synthesized(500, "req-demo"))))),
            { event(it.toString()) }, { event("back") },
        )
    },
    chat("thread.room_of_two", "Thread, a room with two people in it", "Thread", "Thread") {
        val room = S.group.copy(title = "Garage", participants = S.direct(online = true).participants)
        ThreadScreen(S.thread(messages = S.groupMessages, conversation = room, peerRead = 20), { event(it.toString()) }, { event("back") })
    },
    chat("thread.near_limit", "Thread, a text near the length limit", "Thread", "Thread") {
        ThreadScreen(S.thread().copy(composer = "See you at nine. ".repeat(5) + "Bye bye", maxBodyLength = 100), { event(it.toString()) }, { event("back") })
    },
    chat("thread.too_long", "Thread, a text over the length limit", "Thread", "Thread", ru) {
        ThreadScreen(S.thread().copy(composer = "See you at nine. ".repeat(8), maxBodyLength = 100), { event(it.toString()) }, { event("back") })
    },
    chat("thread.loading", "Thread, loading", "Thread", "Thread") {
        ThreadScreen(S.thread(messages = emptyList(), shown = false, stream = null), { event(it.toString()) }, { event("back") })
    },
)

/** A loader that never finishes: pictures stay on their inline preview (no network in stories). */
private val PreviewOnly: StapelImages = StapelImages { null }

/** A picker that offers pictures but opens nothing (stories have no platform picker). */
private object StoryPicker : StapelImagePicker {
    override val available: Boolean get() = true

    @Composable
    override fun rememberLauncher(max: Int, onPicked: (List<PickedImage>) -> Unit): () -> Unit = {}
}

/** Pictures picked on this device (`local://`) drawn as a role colour; everything else stays on its preview; a picker is wired. */
@Composable
internal fun LocalPictures(content: @Composable () -> Unit) {
    val local = ColorPainter(StapelTheme.colors.info)
    val images = object : StapelImages {
        @Composable
        override fun painter(source: String): Painter? = if (source.startsWith("local://")) local else null

        @Composable
        override fun load(request: ImageRequest): StapelImageState =
            if (request.url.startsWith("local://")) StapelImageState.Ready(local) else StapelImageState.Loading
    }
    CompositionLocalProvider(LocalStapelImages provides images, LocalStapelImagePicker provides StoryPicker, content = content)
}

/** What every chat story needs around it: strings, error texts, names, a fixed clock (UTC), en and ru. */
val chatStoryEnvironment: StoryEnvironment = StoryEnvironment(
    bundles = listOf(ChatUiBundle, ImageEditorBundle),
    locales = listOf("en", "ru"),
    provide = { content ->
        CompositionLocalProvider(
            LocalStapelErrorText provides ErrorTextResolver(chatErrorCatalogs()),
            LocalChatPeople provides S.people,
            LocalChatClock provides S.clock,
            LocalStapelImages provides PreviewOnly,
        ) { content() }
    },
)

/** The chat catalogue of the showcase gallery. */
val storyCatalog: StoryCatalog = StoryCatalog("chat", "Chat", chatStories + pictureStories + voiceStories + shellStories, chatStoryEnvironment)
