package stapel.chat.ui

import stapel.chat.api.model.ParticipantResponseRole
import stapel.chat.api.model.MessageResponseKind
import stapel.chat.api.model.LastMessageResponseKind
import stapel.chat.api.model.ConversationResponseKind
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.navigationevent.DirectNavigationEventInput
import androidx.navigationevent.NavigationEvent
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import stapel.cache.StapelCache
import stapel.cache.StapelCacheConfig
import stapel.chat.ChatConfig
import stapel.chat.ChatDependencies
import stapel.chat.StapelChat
import stapel.chat.api.ChatApiClient
import stapel.chat.api.model.AttachmentResponse
import stapel.chat.api.model.ConversationResponse
import stapel.chat.api.model.LastMessageResponse
import stapel.chat.api.model.MessageResponse
import stapel.chat.api.model.PaginatedConversationResponseList
import stapel.chat.api.model.PaginatedMessageResponseList
import stapel.chat.api.model.ParticipantResponse
import stapel.chat.api.model.ChatCapabilitiesResponse
import stapel.chat.api.model.ChatCapabilitiesResponseAttachmentMetadata
import stapel.chat.api.model.ChatCapabilitiesResponseChatKindsItem
import stapel.chat.people.ChatPeopleDirectory
import stapel.navigation.DestinationId
import stapel.navigation.NavIcons
import stapel.navigation.PathCodec
import stapel.navigation.Presentation
import stapel.navigation.Route
import stapel.navigation.Surface
import stapel.navigation.compose.navContribution
import kotlinx.serialization.Serializable
import stapel.i18n.CoreUiBundle
import stapel.i18n.StapelStrings
import stapel.image.ImageRequest
import stapel.navigation.ExternalUris
import stapel.navigation.DeepLinkConfig
import stapel.navigation.NavAuthSource
import stapel.navigation.NavAuthState
import stapel.navigation.NavPolicy
import stapel.navigation.StapelNavigator
import stapel.navigation.WidthClass
import stapel.navigation.compose.StapelNavHost
import stapel.navigation.compose.rememberStapelNavigator
import stapel.network.CredentialOrigins
import stapel.network.RequestAuthenticator
import stapel.realtime.RealtimeClient
import stapel.realtime.RealtimeDependencies
import stapel.realtime.testing.FakeRealtimeServer
import stapel.result.text.ErrorTextResolver
import stapel.runtime.IdGenerator
import stapel.testing.FakeAnswer
import stapel.testing.FakeApiTransport
import stapel.tokens.StapelDefaultTokens
import stapel.tokens.ThemeMode
import stapel.ui.LocalStapelErrorText
import stapel.ui.LocalStapelImages
import stapel.ui.StapelImageState
import stapel.ui.StapelImages
import stapel.ui.StapelTheme
import stapel.ui.skin.FoundationSkin
import stapel.ui.stapelLayout
import stapel.wire.ApiTransport
import stapel.wire.OperationCall
import stapel.wire.OperationSpec
import stapel.wire.WireJson
import stapel.result.StapelError
import stapel.result.StapelResult
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes

private const val BO = "u-bo"

/** Long enough to scroll: 40 messages, the viewer's read marker at 15 (Ana's 16..20 are the oldest unread). */
private const val LONG = 40
private const val READ_AT = 15

/** c2's message carrying a voice attachment. */
private const val VOICE_SEQ = LONG - 1

private fun participants(peer: String, myRead: Int) =
    listOf(ParticipantResponse(ME, ParticipantResponseRole.Member, myRead), ParticipantResponse(peer, ParticipantResponseRole.Member, LONG))

private fun row(id: String, peer: String, unread: Int = 0, myRead: Int = LONG) = ConversationResponse(
    id = id, kind = ConversationResponseKind.Direct, scopeKey = "t", supportStatus = "", lastSeq = LONG, unreadCount = unread,
    createdAt = NOW - 90.minutes, updatedAt = NOW - 5.minutes, streamKey = "chat:conv:$id", socketPath = "/ws/chat/$id",
    lastMessage = LastMessageResponse(seq = LONG, kind = LastMessageResponseKind.Text, createdAt = NOW - 5.minutes, senderId = peer, bodyPreview = "line $LONG"),
    participants = participants(peer, myRead),
)

private val conversations = listOf(row("c1", ANA, unread = LONG - READ_AT, myRead = READ_AT), row("c2", BO), row("c3", ANA))

private fun picture(n: Int) =
    AttachmentResponse(key = "image/p$n", type = "image", href = "https://cdn.test/p$n.jpg", width = 800, height = 600, aspect = 4.0 / 3.0)

/** `c<id>`: messages 1..40, Ana and the viewer in turn of five; c3's newest carries two pictures. */
private fun history(conversation: String): List<MessageResponse> = (1..LONG).map { seq ->
    val sender = if ((seq - 1) / 5 % 2 == 0) ME else conversations.first { it.id == conversation }.participants.orEmpty()[1].userId
    MessageResponse(
        id = "$conversation-m$seq", conversationId = conversation, seq = seq, revSeq = seq, kind = MessageResponseKind.Text,
        body = "$conversation line $seq", createdAt = NOW - (LONG - seq).minutes, senderId = sender,
        attachments = when {
            conversation == "c3" && seq == LONG -> listOf(picture(1), picture(2))
            conversation == "c2" && seq == VOICE_SEQ -> listOf(AttachmentResponse(key = "audio/v1", type = "audio", href = "https://cdn.test/v1.m4a", durationMs = 10_000))
            else -> emptyList()
        },
    )
}

private object Gray : StapelImages {
    private val painter = androidx.compose.ui.graphics.painter.ColorPainter(androidx.compose.ui.graphics.Color.Gray)

    @Composable
    override fun painter(source: String) = painter

    @Composable
    override fun load(request: ImageRequest): StapelImageState = StapelImageState.Ready(painter)
}

@Serializable
internal data object TestLoginRoute : Route

@Serializable
internal data object TestDialogRoute : Route

/** What the scripted server supports: direct threads, and the `viewing` frame with a ten second lease. */
internal fun capabilities() = ChatCapabilitiesResponse(
    attachmentTypes = emptyList(), activityStates = emptyList(), chatKinds = ChatCapabilitiesResponseChatKindsItem.known, attachments = true,
    locationAttachments = false, attachmentMetadata = ChatCapabilitiesResponseAttachmentMetadata.Cdn, maxAttachments = 10,
    maxGroupParticipants = 50, blocksEnforced = true, maxPreviewB64Bytes = 1024, maxBodyLength = 4000, editWindowS = 0,
    subjectTypes = emptyList(), moderationTargetType = "", directMessagePush = true, viewingLeaseS = 10,
)

private class StoreOwner : ViewModelStoreOwner {
    override val viewModelStore: ViewModelStore = ViewModelStore()
}

/**
 * The chat destination in a real navigation host over the real presenters: a `StapelChat` on a
 * scripted REST transport (every conversation answers [history]) and a socket server that never
 * answers (the threads stay "connecting", which is fine here).
 */
/** A media service that stores every file at once, as `image/<name>`. */
internal class InstantUploader : stapel.wire.MediaUploader {
    val files = mutableListOf<String>()

    override suspend fun upload(
        purpose: stapel.wire.MediaPurpose,
        file: stapel.wire.FilePart,
        onProgress: ((sent: Long, total: Long?) -> Unit)?,
    ): stapel.result.StapelResult<stapel.wire.StoredMedia, stapel.result.StapelError> {
        files += file.fileName
        return stapel.result.StapelResult.Ok(stapel.wire.StoredMedia("image/${file.fileName}", "cdn"))
    }
}

/** A picker that answers one picture at once. */
private object OnePick : stapel.ui.StapelImagePicker {
    override val available: Boolean get() = true

    @Composable
    override fun rememberLauncher(max: Int, onPicked: (List<stapel.ui.PickedImage>) -> Unit): () -> Unit =
        { onPicked(listOf(stapel.ui.PickedImage(pickedFile("p.jpg"), "file:///p.jpg", 400, 300))) }
}

@OptIn(ExperimentalTestApi::class)
internal class ChatHost(
    private val test: ComposeUiTest,
    private val pictures: Boolean = false,
    private val overlayHost: Boolean = false,
    /** What the picker looks people up in; null = the app gives none. */
    private val directory: ChatPeopleDirectory? = null,
    private val slots: ChatThreadSlots = ChatThreadSlots(),
    /** Adds a sign-in screen, for links opened without a session. */
    private val signIn: Boolean = false,
    /** Draws the destination as this descriptor binds it, over a graph with every media seam ([recorder] when given). */
    private val brick: stapel.chat.ui.di.ChatBrick? = null,
    private val recorder: stapel.audio.AudioRecorder? = null,
    /** The storage bound for recordings: the chat is `chatModule()`'s then, over a session of [ME]. */
    recordings: stapel.audio.AudioStorage? = null,
    /** Touch or pointer; null = the platform's own (a pointer on desktop). */
    private val input: stapel.ui.StapelInput? = null,
) {
    /**
     * The app's main dispatcher as the runtime provides it. It has to be `immediate`: on iOS the test itself
     * occupies the main thread, so a resumption queued on the main queue (a gate completed or a socket accepted
     * by the test) is not run while the test waits.
     */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val api = FakeApiTransport()

    /** The next call of an operation is answered only once its gate completes, even to a caller that left. */
    val holds = mutableMapOf<String, CompletableDeferred<Unit>>()
    private val gated = object : ApiTransport by api {
        override suspend fun <B, T, E : StapelError> execute(spec: OperationSpec<B, T, E>, call: OperationCall<B>): StapelResult<T, E> {
            holds.remove(spec.id)?.let { gate -> withContext(NonCancellable) { gate.await() } }
            return api.execute(spec, call)
        }
    }
    private val cache = StapelCache(StapelCacheConfig(json = WireJson, scope = scope, clock = Clock.System))
    val server = FakeRealtimeServer()
    private val realtime = RealtimeClient(RealtimeDependencies(server, RequestAuthenticator.None, CredentialOrigins(setOf("https://api.test")), scope, Clock.System, Random(1)))
    private var ids = 0
    val uploader = InstantUploader()

    /** The signed-in account; [switchTo] hands the app to another one without a sign-out. */
    private var viewer = ME
    val chat = recordings?.let(::graphChat) ?: StapelChat(
        ChatDependencies(ChatApiClient(gated), cache, realtime, scope, Clock.System, IdGenerator { "cid-${++ids}" }, media = uploader.takeIf { brick != null }, recordings = fakeStorage),
        ChatConfig(socketBaseUrl = { "https://api.test/" }, viewer = { viewer }),
    )

    private fun graphChat(recordings: stapel.audio.AudioStorage): StapelChat {
        val claims = kotlin.io.encoding.Base64.UrlSafe.encode("{\"user_id\":\"$ME\",\"exp\":4102444800}".encodeToByteArray()).trimEnd('=')
        val stored = stapel.session.vault.StoredSession(stapel.session.TokenPair("e30.$claims.s", "refresh"), stapel.session.SessionKind.Authenticated)
        val session = stapel.session.SessionManager(
            stapel.session.SessionDependencies(stapel.session.vault.InMemoryTokenVault(stored), scope, Clock.System),
            stapel.session.TokenRefresher { stapel.session.RefreshOutcome.Transient("tests") },
            stapel.session.SessionConfig(mode = stapel.network.SessionMode.BearerTokens),
        )
        scope.launch { session.restore() }
        val bound = org.koin.dsl.module {
            single<ApiTransport> { gated }
            single<stapel.cache.ManagedStapelCache> { cache }
            single { realtime }
            single<CoroutineScope>(stapel.di.StapelQualifiers.AppScope) { scope }
            single<Clock> { Clock.System }
            single<IdGenerator> { IdGenerator { "gid-${++ids}" } }
            single<stapel.wire.MediaUploader> { uploader }
            single<stapel.audio.AudioStorage> { recordings }
            single { stapel.testing.testEnvironment() }
            single { session }
        }
        return org.koin.dsl.koinApplication { modules(bound, stapel.chat.di.chatModule()) }.koin.get()
    }
    var width by mutableStateOf(WidthClass.Phone)

    /** Whether the window has the focus (a test's own window never does). */
    var focused by mutableStateOf(true)
    private val windowInfo = object : androidx.compose.ui.platform.WindowInfo {
        override val isWindowFocused: Boolean get() = focused
    }
    val players = FakePlayers()
    val renderer = FakeRenderer()
    private val uploads = stapel.chat.upload.ChatUploadsFactory { scope -> stapel.chat.upload.MediaUploaderQueue(uploader, scope, { stapel.wire.CallAccount("u1") }) }
    private val contribution = brick?.navigation(stapel.app.di.BrickContext(graph(), scope))
        ?: chatNavContribution("0") { route -> ChatConversations(chat, route, if (pictures) uploads else null) }

    private fun graph() = org.koin.dsl.koinApplication {
        modules(
            org.koin.dsl.module {
                single { chat }
                single<Clock> { Clock.System }
                single<stapel.runtime.TimeZoneProvider> {
                    object : stapel.runtime.TimeZoneProvider {
                        override val timeZoneId = MutableStateFlow("UTC")
                    }
                }
                single<stapel.audio.AudioPlayers> { players }
                recorder?.let { bound -> single<stapel.audio.AudioRecorder> { bound } }
                single { uploads }
            },
        )
    }.koin
    lateinit var navigator: StapelNavigator
    private var back: DirectNavigationEventInput? = null
    private val strings = StapelStrings { initialLocale = "en"; register(CoreUiBundle); register(ChatUiBundle) }
    private val store = StoreOwner()
    private val login = navContribution("test:login", "0") {
        destination<TestLoginRoute>(
            id = "test.login", path = "/login", labelKey = "login", icon = NavIcons.Login, codec = PathCodec.constant(TestLoginRoute),
            surface = Surface.Public,
        ) { BasicText("sign in", Modifier.testTag("login")) }
        destination<TestDialogRoute>(
            id = "test.dialog", path = "/dialog", labelKey = "dialog", icon = NavIcons.Login, codec = PathCodec.constant(TestDialogRoute),
            surface = Surface.Public, presentation = Presentation.Dialog,
        ) { BasicText("dialog", Modifier.testTag("dialog")) }
    }
    private val contributions = if (signIn) listOf(contribution, login) else listOf(contribution)
    private val policy = NavPolicy(signIn = if (signIn) DestinationId("test.login") else null, home = ChatNavIds.Conversations)
    val member = MutableStateFlow(NavAuthState.Member)
    private val auth = NavAuthSource { member }

    init {
        api.on("chat_api_v1_capabilities_retrieve") { FakeAnswer.Value(capabilities()) }
        api.on("chat_api_v1_conversations_create") { FakeAnswer.Value(conversations.first { it.id == "c2" }) }
        api.on("chat_api_v1_conversations_list") { FakeAnswer.Value(PaginatedConversationResponseList(conversations, hasNext = false, hasPrev = false, count = 3)) }
        api.on("chat_api_v1_conversations_retrieve") { call -> FakeAnswer.Value(conversations.first { it.id == call.pathParams.first() }) }
        api.on("chat_api_v1_conversations_messages_list") { call ->
            FakeAnswer.Value(PaginatedMessageResponseList(history(call.pathParams.first()).reversed(), hasNext = false, hasPrev = false, count = LONG))
        }
        api.on("chat_api_v1_conversations_messages_retrieve") { call ->
            FakeAnswer.Value(history(call.pathParams.first()).first { it.id == call.pathParams.last() })
        }
        api.on("chat_api_v1_conversations_read_create") { FakeAnswer.Value(stapel.chat.api.model.MarkReadResponse(updated = true, delivered = true)) }
        api.on("chat_api_v1_conversations_activity_create") { FakeAnswer.Failure(stapel.result.TransportFailure.Offline()) }
        api.on("chat_api_v1_conversations_messages_create") { FakeAnswer.Failure(stapel.result.TransportFailure.Offline()) }
        scope.launch { cache.setAccount(ME) }
    }

    suspend fun start(deepLinks: DeepLinkConfig? = null, awaitTag: String = ChatTestTags.row("c1")) {
        test.setContent {
            val layout = if (input == null) {
                stapelLayout(StapelDefaultTokens, 1000.dp, platformTouchFloor = 48.dp)
            } else {
                stapelLayout(StapelDefaultTokens, 1000.dp, input = input, platformTouchFloor = 48.dp)
            }
            CompositionLocalProvider(
                LocalViewModelStoreOwner provides store,
                LocalStapelErrorText provides ErrorTextResolver(chatErrorCatalogs()),
                LocalChatPeople provides people,
                LocalChatClock provides ChatClock(NOW, TimeZone.UTC),
                LocalStapelImages provides Gray,
                LocalChatAudio provides ChatAudio(players = players),
                LocalChatImageEditRenderer provides renderer.takeIf { pictures },
                LocalChatPeopleDirectory provides directory,
                androidx.compose.ui.platform.LocalWindowInfo provides windowInfo,
                LocalChatThreadSlots provides slots,
                stapel.ui.LocalStapelImagePicker provides if (pictures || brick != null) OnePick else stapel.ui.StapelImagePicker.None,
            ) {
                StapelTheme(skin = FoundationSkin, mode = ThemeMode.Light, strings = strings, layout = layout) {
                    val n = rememberStapelNavigator(contributions, policy, auth, deepLinks)
                    navigator = n
                    val dispatcher = LocalNavigationEventDispatcherOwner.current!!.navigationEventDispatcher
                    if (back == null) back = DirectNavigationEventInput().also { dispatcher.addInput(it) }
                    val window: @Composable (@Composable () -> Unit) -> Unit = { inner ->
                        if (overlayHost) stapel.ui.StapelOverlayHost(Modifier.testTag("window")) { inner() } else Box(Modifier.testTag("window")) { inner() }
                    }
                    window {
                    Box(Modifier.size(if (width == WidthClass.Phone) 390.dp else 1000.dp, 760.dp)) {
                        StapelNavHost(
                            navigator = n,
                            contributions = contributions,
                            unavailable = { _, _ -> BasicText("unavailable") },
                            waiting = { BasicText("waiting") },
                            width = width,
                            windowWidth = 1000.dp,
                            detailPlaceholder = { BasicText("pick a conversation", Modifier.testTag("placeholder")) },
                        )
                    }
                    }
                }
            }
        }
        test.awaitUntil(5_000) { test.onAllNodes(hasTestTag(awaitTag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
    }

    fun close() = scope.cancel()

    fun switchTo(account: String) {
        viewer = account
        scope.launch { cache.setAccount(account) }
        test.waitForIdle()
    }

    fun routes(): List<Any> = navigator.state.value.visible.map { it.route }

    fun node(tag: String): SemanticsNodeInteraction = test.onNodeWithTag(tag, useUnmergedTree = true)

    fun exists(tag: String) = test.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    fun showsText(text: String) = test.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    fun hasBack() = test.onAllNodes(hasContentDescription("Back"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    /** Taps a row and waits for its thread's messages. */
    suspend fun open(conversation: String) {
        node(ChatTestTags.row(conversation)).performClick()
        awaitThread(conversation)
    }

    suspend fun awaitThread(conversation: String) {
        test.awaitUntil(5_000) { exists(ChatTestTags.bubble("$conversation-m$LONG")) || exists(ChatTestTags.bubble("$conversation-m${READ_AT + 1}")) }
        test.waitForIdle()
    }

    /** The platform back action (Android back, the iOS edge swipe, Esc), through the dispatcher. */
    fun systemBack() {
        test.runOnIdle {
            back!!.backStarted(NavigationEvent())
            back!!.backCompleted()
        }
        test.waitForIdle()
    }

    /** The click action of [tag], once it exists. */
    suspend fun tap(tag: String) {
        test.awaitUntil(5_000) { exists(tag) }
        node(tag).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        test.waitForIdle()
    }

    /** A finger drag from the centre of [tag] by [dx] in ten steps. */
    fun swipe(tag: String, dx: Dp) {
        node(tag).performTouchInput {
            down(center)
            repeat(10) { moveBy(Offset(dx.toPx() / 10, 0f)) }
            up()
        }
        test.waitForIdle()
    }
}

@OptIn(ExperimentalTestApi::class)
class PanesTest {
    private var host: ChatHost? = null

    @AfterTest
    fun tearDown() {
        host?.close()
    }

    private suspend fun ComposeUiTest.chat(width: WidthClass, deepLinks: DeepLinkConfig? = null, pictures: Boolean = false, overlayHost: Boolean = false): ChatHost =
        ChatHost(this, pictures, overlayHost).also { host = it; it.width = width; it.start(deepLinks) }

    @Test
    fun onATabletTheThreadOpensBesideTheListWhichKeepsItsFixedWidth() = runComposeUiTest {
        val h = chat(WidthClass.Tablet)
        h.node("placeholder").assertIsDisplayed()
        h.open("c2")
        h.node(ChatTestTags.LIST).assertIsDisplayed()
        val list = h.node(ChatTestTags.LIST).getUnclippedBoundsInRoot()
        val thread = h.node(ChatTestTags.THREAD).getUnclippedBoundsInRoot()
        assertEquals(350.dp, list.right, "the list pane is 350 dp wide")
        assertTrue(thread.left >= list.right, "the thread is beside the list, not over it")
        assertEquals(listOf<Any>(ChatRoute(), ChatRoute("c2")), h.routes())
    }

    @Test
    fun onAPhoneTheThreadIsPushedOverTheList() = runComposeUiTest {
        val h = chat(WidthClass.Phone)
        h.open("c2")
        assertTrue(!h.exists(ChatTestTags.LIST), "the list is not drawn under a phone's thread")
        assertTrue(h.hasBack(), "a phone's thread goes back to the list")
        h.systemBack()
        h.node(ChatTestTags.LIST).assertIsDisplayed()
    }

    @Test
    fun theOpenRowIsHighlightedOnlyInTwoPanes() = runComposeUiTest {
        val h = chat(WidthClass.Tablet)
        h.open("c2")
        h.node(ChatTestTags.row("c2")).assertIsSelected()
        h.node(ChatTestTags.row("c1")).assertIsNotSelected()
        h.width = WidthClass.Phone
        waitForIdle()
        h.systemBack()
        h.node(ChatTestTags.row("c2")).assertIsNotSelected()
    }

    @Test
    fun anotherRowReplacesTheThreadInsteadOfStackingIt() = runComposeUiTest {
        val h = chat(WidthClass.Tablet)
        h.open("c2")
        h.open("c3")
        assertEquals(listOf<Any>(ChatRoute(), ChatRoute("c3")), h.routes(), "replaced, not stacked")
        h.node(ChatTestTags.row("c3")).assertIsSelected()
        h.node(ChatTestTags.row("c2")).assertIsNotSelected()
        h.node(ChatTestTags.row("c3")).performClick()
        waitForIdle()
        assertEquals(listOf<Any>(ChatRoute(), ChatRoute("c3")), h.routes(), "the open row again changes nothing")
        h.systemBack()
        h.node("placeholder").assertIsDisplayed()
        assertEquals(listOf<Any>(ChatRoute()), h.routes(), "back from the replaced thread returns to the list alone")
    }

    @Test
    fun theThreadHeaderShowsBackByThePaneRule() = runComposeUiTest {
        val h = chat(WidthClass.Tablet)
        h.open("c2")
        assertTrue(!h.hasBack(), "the first detail screen beside the list has no back arrow")
        h.width = WidthClass.Phone
        waitForIdle()
        assertTrue(h.hasBack(), "the same thread on a phone has one")
        h.node(ChatTestTags.HEADER_AVATAR).assertIsDisplayed()
    }

    private suspend fun ComposeUiTest.linkOpensTheThread(width: WidthClass) {
        val h = chat(width, DeepLinkConfig(schemes = setOf("demo"), hosts = setOf("demo.example")))
        ExternalUris.offer("demo://app/chat?c=c2")
        awaitUntil(5_000) { h.navigator.state.value.top?.route == ChatRoute("c2") }
        h.awaitThread("c2")
        h.node(ChatTestTags.THREAD).assertIsDisplayed()
        val state = h.navigator.state.value
        assertEquals(listOf<Any>(ChatRoute(), ChatRoute("c2")), state.selectedStack.map { it.route }, "the link opens [list, thread] in the conversations tab")
        assertTrue(state.root.isEmpty(), "nothing above the tab host")
    }

    @Test
    fun aDeepLinkOpensTheThreadOnAPhone() = runComposeUiTest {
        linkOpensTheThread(WidthClass.Phone)
        assertTrue(host!!.hasBack(), "a linked thread goes back")
        host!!.systemBack()
        host!!.node(ChatTestTags.LIST).assertIsDisplayed()
    }

    @Test
    fun aDeepLinkOpensTheThreadInTheDetailPaneOnATablet() = runComposeUiTest {
        linkOpensTheThread(WidthClass.Tablet)
        assertTrue(host!!.node(ChatTestTags.THREAD).getUnclippedBoundsInRoot().left >= 350.dp, "in the detail pane")
    }

    @Test
    fun crossingTheBreakpointKeepsTheThreadItsScrollAndItsDraft() = runComposeUiTest {
        val h = chat(WidthClass.Phone)
        h.open("c3")
        h.node(ChatTestTags.COMPOSER).performTextInput("half a thought")
        h.node(ChatTestTags.THREAD).performScrollToIndex(30)
        waitForIdle()
        val oldTag = ChatTestTags.bubble("c3-m8")
        assertTrue(h.exists(oldTag), "scrolled up to an old message")
        repeat(3) {
            h.width = WidthClass.Tablet
            waitForIdle()
            h.node(ChatTestTags.LIST).assertIsDisplayed()
            h.width = WidthClass.Phone
            waitForIdle()
        }
        assertEquals(listOf<Any>(ChatRoute(), ChatRoute("c3")), h.routes())
        assertTrue(h.exists(oldTag), "the scroll position survived the flips")
        assertTrue(!h.exists(ChatTestTags.bubble("c3-m$LONG")), "still away from the newest")
        assertTrue(h.showsText("half a thought"), "the draft survived the flips")
    }

    @Test
    fun swipeToReplyAndSwipeBackBothWorkOnTheSameThreadOnAPhone() = runComposeUiTest {
        val h = chat(WidthClass.Phone)
        h.open("c2")
        val bubble = ChatTestTags.swipeReply("c2-m${LONG - 2}")
        h.swipe(bubble, (-80).dp)
        awaitUntil(3_000) { h.exists(ChatTestTags.REPLY_STRIP) }
        assertEquals(listOf<Any>(ChatRoute(), ChatRoute("c2")), h.routes(), "a pull toward the start replies, it does not go back")
        h.swipe(bubble, 140.dp)
        assertEquals(listOf<Any>(ChatRoute()), h.routes(), "a swipe toward the end on the same bubble goes back")
    }

    @Test
    fun theViewerTurnsSwipeBackOffAndPlatformBackClosesItFirst() = runComposeUiTest {
        val h = chat(WidthClass.Phone)
        h.open("c3")
        h.node(ChatTestTags.picture("c3-m$LONG")).performClick()
        awaitUntil(3_000) { h.exists(ChatTestTags.VIEWER) }
        h.swipe(ChatTestTags.VIEWER, 140.dp)
        assertTrue(h.exists(ChatTestTags.VIEWER), "a sideways swipe in the viewer does not close it")
        // Started on the viewer's own back button no pager consumes the drag: only the opt-out keeps it from the host.
        h.swipe("${ChatTestTags.VIEWER}.back", 140.dp)
        assertTrue(h.exists(ChatTestTags.VIEWER), "the host's swipe back is off while the viewer is open")
        assertEquals(listOf<Any>(ChatRoute(), ChatRoute("c3")), h.routes(), "nor go back")
        h.systemBack()
        assertTrue(!h.exists(ChatTestTags.VIEWER), "platform back closes the viewer")
        assertEquals(listOf<Any>(ChatRoute(), ChatRoute("c3")), h.routes(), "and only the viewer")
        h.swipe(ChatTestTags.bubble("c3-m${LONG - 2}"), 140.dp)
        assertEquals(listOf<Any>(ChatRoute()), h.routes(), "with the viewer closed the swipe goes back again")
    }

    @Test
    fun aThreadOpensOnTheOldestUnreadMessage() = runComposeUiTest {
        val h = chat(WidthClass.Phone)
        h.open("c1")
        waitForIdle()
        val first = ChatTestTags.bubble("c1-m${READ_AT + 1}")
        assertTrue(h.exists(first), "the oldest unread message is on screen")
        val top = h.node(first).getUnclippedBoundsInRoot().top
        val thread = h.node(ChatTestTags.THREAD).getUnclippedBoundsInRoot()
        assertTrue(top < thread.top + (thread.bottom - thread.top) / 2, "it sits in the upper half, newer ones follow below")
        assertTrue(!h.exists(ChatTestTags.bubble("c1-m$LONG")), "the newest is below the fold: no jump to the bottom")
    }

    private fun ChatHost.progress(tag: String): Float =
        node(tag).fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.ProgressBarRangeInfo].current

    @Test
    fun aDragOnTheWaveformSeeksAndNeitherRepliesNorGoesBack() = runComposeUiTest {
        val h = chat(WidthClass.Phone)
        h.open("c2")
        val wave = ChatTestTags.voiceWave("m:c2-m$VOICE_SEQ#0")
        assertEquals(0f, h.progress(wave))
        h.swipe(wave, (-80).dp)
        assertTrue(!h.exists(ChatTestTags.REPLY_STRIP), "a pull toward the start on the waveform does not reply")
        h.swipe(wave, 140.dp)
        assertEquals(listOf<Any>(ChatRoute(), ChatRoute("c2")), h.routes(), "a swipe toward the end on the waveform does not go back")
        assertEquals(1f, h.progress(wave), "the drag sought: to the end, where the finger left it")
        // The same bubble outside the waveform still replies.
        h.swipe(ChatTestTags.voicePlay("m:c2-m$VOICE_SEQ#0"), (-80).dp)
        awaitUntil(3_000) { h.exists(ChatTestTags.REPLY_STRIP) }
    }

    @Test
    fun aPlayedPositionSurvivesScrollingTheBubbleAway() = runComposeUiTest {
        val h = chat(WidthClass.Phone)
        h.open("c2")
        val id = "m:c2-m$VOICE_SEQ#0"
        // The click action rather than a synthetic tap: the test's input mode focuses a tapped control, and a
        // focused item is pinned by the list (it would never leave the composition).
        h.node(ChatTestTags.voicePlay(id)).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        waitForIdle()
        h.node(ChatTestTags.voiceWave(id)).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(0.5f) }
        waitForIdle()
        assertEquals(0.5f, h.progress(ChatTestTags.voiceWave(id)))
        h.node(ChatTestTags.THREAD).performScrollToIndex(30)
        waitForIdle()
        assertTrue(!h.exists(ChatTestTags.voice(id)), "scrolled away")
        h.node(ChatTestTags.THREAD).performScrollToIndex(0)
        waitForIdle()
        assertEquals(0.5f, h.progress(ChatTestTags.voiceWave(id)), "the position survived")
        assertEquals(1, h.players.created.size, "one player for the message, kept while it was off screen")
    }

    @Test
    fun thePicturePreviewCoversTheWholeWindowAtTabletWidth() = runComposeUiTest {
        val h = chat(WidthClass.Tablet, pictures = true, overlayHost = true)
        h.open("c2")
        h.tap(ChatTestTags.ATTACH)
        h.node(ChatTestTags.PICTURE_CONFIRM).assertIsDisplayed()
        val window = h.node("window").getUnclippedBoundsInRoot()
        val preview = h.node(ChatTestTags.PICTURE_CONFIRM).getUnclippedBoundsInRoot()
        assertEquals(window, preview, "both panes and the chrome are under the preview")
        val list = h.node(ChatTestTags.LIST).getUnclippedBoundsInRoot()
        assertTrue(preview.left <= list.left && preview.top <= list.top, "the list pane is covered too")
        assertTrue(preview.right >= 1000.dp && preview.bottom >= 760.dp, "the thread pane and the bars are covered: $preview")
    }

    @Test
    fun theCaptionTravelsWithAConfirmedPicture() = runComposeUiTest {
        val h = chat(WidthClass.Phone, pictures = true)
        h.open("c2")
        h.node(ChatTestTags.COMPOSER).performTextInput("the receipt")
        h.tap(ChatTestTags.ATTACH)
        h.tap(stapel.image.editor.ImageConfirmTags.PRIMARY)
        val send = "chat_api_v1_conversations_messages_create"
        awaitUntil(5_000) { h.api.calls.any { it.first == send } }
        val body = h.api.calls.last { it.first == send }.second.body as stapel.chat.api.model.SendMessageRequest
        assertEquals("the receipt", body.body, "the composer's text is the caption")
        assertEquals(1, body.attachments?.size)
        assertEquals(listOf("p.jpg"), h.uploader.files, "the unedited pick is uploaded as it was picked")
    }

    @Test
    fun platformBackClosesThePreviewFirstAndTheGesturesWorkAgainAfter() = runComposeUiTest {
        val h = chat(WidthClass.Phone, pictures = true, overlayHost = true)
        h.open("c2")
        h.tap(ChatTestTags.ATTACH)
        h.tap(stapel.image.editor.ImageConfirmTags.CROP)
        h.tap("stapel.image_editor.rotate.right")
        h.systemBack()
        assertTrue(h.exists(ChatTestTags.PICTURE_CONFIRM), "back with an unsaved edit asks before discarding: the editor stays")
        assertEquals(listOf<Any>(ChatRoute(), ChatRoute("c2")), h.routes())
        h.tap(stapel.image.editor.ImageEditorTags.DONE)
        h.swipe(ChatTestTags.PICTURE_CONFIRM, 140.dp)
        assertTrue(h.exists(ChatTestTags.PICTURE_CONFIRM), "the host's swipe back is off under the preview")
        assertEquals(listOf<Any>(ChatRoute(), ChatRoute("c2")), h.routes())
        h.systemBack()
        assertTrue(!h.exists(ChatTestTags.PICTURE_CONFIRM), "platform back closes the preview")
        assertEquals(listOf<Any>(ChatRoute(), ChatRoute("c2")), h.routes(), "and only the preview")
        assertTrue(h.uploader.files.isEmpty(), "nothing was staged")

        val bubble = ChatTestTags.swipeReply("c2-m${LONG - 2}")
        h.swipe(bubble, (-80).dp)
        awaitUntil(3_000) { h.exists(ChatTestTags.REPLY_STRIP) }
        h.swipe(bubble, 140.dp)
        assertEquals(listOf<Any>(ChatRoute()), h.routes(), "with the preview closed the swipe goes back again")
    }
}
