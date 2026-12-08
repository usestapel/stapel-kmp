package stapel.chat.ui.demo

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import stapel.chat.api.error.ChatApiError
import stapel.chat.model.Activity
import stapel.chat.presentation.ConversationListState
import stapel.chat.ui.ChatUiBundle
import stapel.image.editor.ImageEditorBundle
import stapel.chat.ui.ConversationListScreen
import stapel.chat.ui.LocalChatClock
import stapel.chat.ui.LocalChatPeople
import stapel.chat.ui.ThreadScreen
import stapel.chat.ui.chatErrorCatalogs
import stapel.realtime.RealtimeDegradation
import stapel.realtime.RealtimeRefusal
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
import stapel.ui.LocalStapelImages
import stapel.ui.StapelImages
import stapel.ui.LocalStapelImagePicker
import stapel.ui.PickedImage
import stapel.ui.StapelImagePicker
import stapel.ui.StapelImageState
import stapel.ui.StapelTheme
import stapel.image.ImageRequest
import stapel.chat.upload.StagePhase
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.graphics.painter.Painter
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

/** Stories also recorded under the glass skin (its floating bar and composer over the thread). */
private val GLASS = setOf("Glass")

private val ru = listOf(StoryState.Default, StoryState("ru", "Russian", locale = "ru"))

private val S = ChatSamples

private val chatStories: List<Story> = listOf(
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
    chat("thread.revoked", "Thread, access revoked", "Thread", "Thread") {
        ThreadScreen(
            S.thread(stream = StreamStatus("chat:conv:c-ana", StreamState.Refused, refusal = RealtimeRefusal.Revoked)),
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
    chat("thread.empty", "Thread, no messages yet", "Thread", "Thread", ru) {
        ThreadScreen(S.thread(messages = emptyList()), { event(it.toString()) }, { event("back") })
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
