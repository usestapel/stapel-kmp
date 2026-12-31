package stapel.chat.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalWindowInfo
import kotlinx.coroutines.delay
import kotlinx.datetime.TimeZone
import stapel.chat.StapelChat
import stapel.chat.model.SendRefusal
import stapel.chat.people.ChatPeopleDirectory
import stapel.chat.presentation.ConversationListEffect
import stapel.chat.presentation.ConversationListPresenter
import stapel.chat.presentation.DirectOpenEffect
import stapel.chat.presentation.DirectOpenPresenter
import stapel.chat.presentation.PeoplePickerEffect
import stapel.chat.presentation.PeoplePickerIntent
import stapel.chat.presentation.PeoplePickerPresenter
import stapel.chat.presentation.ThreadEffect
import stapel.chat.presentation.ThreadIntent
import stapel.chat.presentation.ThreadPresenter
import stapel.chat.upload.ChatUploadsFactory
import stapel.result.text.LocaleTag
import stapel.mvi.Presenter
import stapel.mvi.PresenterContext
import stapel.mvi.compose.LocalPresenterFactory
import stapel.mvi.compose.PresenterFactory
import stapel.mvi.compose.CollectEffects
import stapel.mvi.compose.collectState
import stapel.mvi.compose.rememberPresenter
import stapel.navigation.Navigator
import stapel.navigation.PaneLayout
import stapel.navigation.StackEntry
import stapel.navigation.compose.DisableSwipeBack
import stapel.navigation.compose.LocalPaneLayout
import stapel.navigation.compose.NavBackInterceptor
import stapel.navigation.compose.ScreenScope
import stapel.runtime.TimeZoneProvider
import stapel.ui.LocalStapelErrorText
import stapel.ui.LocalStapelStrings
import stapel.ui.StapelSnackbarHostState
import stapel.ui.StapelTone
import stapel.ui.skin.SnackbarSpec
import kotlin.reflect.KClass
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds

/**
 * Creates this library's presenters for `rememberPresenter` from one [StapelChat]; other types go to
 * [next]. [ThreadPresenter] takes the conversation id as its one argument and [uploads] as the
 * composer's picture queue (null = pictures cannot be attached); [DirectOpenPresenter] takes the person's id
 * and [PeoplePickerPresenter] the [ChatPeopleDirectory].
 */
public class ChatPresenterFactory(
    private val chat: StapelChat,
    private val next: PresenterFactory? = null,
    private val uploads: ChatUploadsFactory? = null,
) : PresenterFactory {
    /** The chat presenter of [type], or [next]'s for any other type. */
    @Suppress("UNCHECKED_CAST")
    override fun <P : Presenter<*, *, *>> create(type: KClass<P>, context: PresenterContext, args: List<Any?>): P = when (type) {
        ConversationListPresenter::class -> ConversationListPresenter(chat, context)
        ThreadPresenter::class -> ThreadPresenter(chat, args[0] as String, context, uploads)
        DirectOpenPresenter::class -> DirectOpenPresenter(chat, args[0] as String, context)
        PeoplePickerPresenter::class -> PeoplePickerPresenter(chat, args[0] as ChatPeopleDirectory, context)
        else -> next?.create(type, context, args) ?: error("ChatPresenterFactory cannot create ${type.simpleName}")
    } as P
}

/**
 * Provides a [ChatPresenterFactory] over [chat] and [uploads] (chained to the factory already provided)
 * to [content].
 */
@Composable
public fun ProvideChatPresenters(chat: StapelChat, uploads: ChatUploadsFactory? = null, content: @Composable () -> Unit) {
    val outer = LocalPresenterFactory.current
    val factory = remember(chat, outer, uploads) { ChatPresenterFactory(chat, outer, uploads) }
    CompositionLocalProvider(LocalPresenterFactory provides factory, content = content)
}

/**
 * Provides [LocalChatClock] from the app's [clock] and time zone: the moment is refreshed every
 * 30 seconds (enough for "Today" and last-seen lines), the zone follows the device.
 */
@Composable
public fun ProvideChatClock(clock: Clock, zones: TimeZoneProvider, content: @Composable () -> Unit) {
    val zoneId by zones.timeZoneId.collectAsState()
    var now by remember(clock) { mutableStateOf(clock.now()) }
    LaunchedEffect(clock) {
        while (true) {
            delay(30.seconds)
            now = clock.now()
        }
    }
    val zone = remember(zoneId) {
        try {
            TimeZone.of(zoneId)
        } catch (_: IllegalArgumentException) {
            TimeZone.UTC
        }
    }
    CompositionLocalProvider(LocalChatClock provides ChatClock(now, zone), content = content)
}

/**
 * `chat.conversations` bound to [chat]: the list, the thread of [route]'s conversation, or the direct
 * conversation with [route]'s person, which is opened first and then replaces the entry. "New message" (with a
 * [LocalChatPeopleDirectory]) shows the people picker in the list's place. A thread is announced as viewed
 * ([ThreadIntent.OnScreen]) only while it is the topmost screen of a focused window. A tapped row
 * opens its thread as a new entry drilled from the list, so the host's two-pane split puts it in the
 * detail pane beside the list (tablet and up) or over the list (phone); opening another conversation
 * beside the list replaces the open thread instead of stacking it. The list highlights the thread open
 * beside it; the thread shows a back arrow by the pane rule (none as the first screen of the detail
 * pane), and the host's swipe back is off while its picture viewer is open. Failed edits and deletes
 * are reported in the thread's snackbar with the error's text; while one shows, the permissions layer
 * ([ChatAudio.permissions]) holds its prompts back. A linked message that cannot be found is said the same
 * way. When another account takes over ([StapelChat.accountChanges]) the list, the thread and the picker
 * start anew. [uploads] is the composer's picture queue
 * (null = pictures cannot be attached).
 */
@Composable
public fun ScreenScope.ChatConversations(chat: StapelChat, route: ChatRoute, uploads: ChatUploadsFactory? = null) {
    ProvideChatPresenters(chat, uploads) {
        val screens = LocalChatScreens.current
        val panes = LocalPaneLayout.current
        val currentPanes by rememberUpdatedState(panes)
        val id = route.conversationId
        val person = route.userId
        // Screens and presenters of one account are not reused for the next one.
        val account by chat.accountChanges.collectAsState()
        if (id == null && person != null) {
            key(person) { DirectOpening(person, route.messageId) }
        } else if (id == null) {
            val directory = LocalChatPeopleDirectory.current
            var choosing by rememberSaveable { mutableStateOf(false) }
            if (choosing && directory != null) {
                key(account) { PeoplePicking(directory, account) { choosing = false } }
                return@ProvideChatPresenters
            }
            val presenter = rememberPresenter<ConversationListPresenter>(key = "$account")
            // A presenter kept in its store across a stopped inbox (a session or membership that ended) loads
            // again once the list is shown: showing the list starts the inbox (idempotent).
            LaunchedEffect(chat) { chat.inbox.start() }
            val state by presenter.collectState()
            presenter.CollectEffects { effect ->
                when (effect) {
                    is ConversationListEffect.OpenConversation -> openThread(navigator, currentPanes, effect.conversationId)
                    ConversationListEffect.ShowPeople -> choosing = true
                }
            }
            screens.ConversationList(state, presenter::dispatch, openBeside(panes))
        } else {
            key(id, account) {
                val presenter = rememberPresenter<ThreadPresenter>(id, key = "$account")
                val state by presenter.collectState()
                AnnounceOnScreen(presenter, panes)
                var linked by rememberSaveable { mutableStateOf(route.messageId) }
                LaunchedEffect(presenter) {
                    linked?.let { presenter.dispatch(ThreadIntent.ShowMessage(it)) }
                    linked = null
                }
                val snackbars = remember { StapelSnackbarHostState() }
                val strings = LocalStapelStrings.current
                val errors = LocalStapelErrorText.current
                var viewerOpen by remember { mutableStateOf(false) }
                DisableSwipeBack(viewerOpen)
                // A message on screen holds the permissions layer's prompts back until it is gone.
                val layer = LocalChatAudio.current.permissions
                val messageShown = snackbars.currentSpec != null
                DisposableEffect(layer, messageShown) {
                    val hold = if (layer != null && messageShown) layer.hold() else null
                    onDispose { hold?.close() }
                }
                presenter.CollectEffects { effect ->
                    when (effect) {
                        is ThreadEffect.Failed -> {
                            // The one refusal that names no reason has the brick's neutral words.
                            val text = if (effect.error.code.value == SendRefusal.REST_SEND_REFUSED) {
                                strings.t(ChatUiStrings.EditRefused)
                            } else {
                                errors.describe(effect.error, LocaleTag(strings.locale.value)).message
                            }
                            snackbars.show(SnackbarSpec(text, StapelTone.Error))
                        }
                        ThreadEffect.LinkedMessageMissing ->
                            snackbars.show(SnackbarSpec(strings.t(ChatUiStrings.MessageNotFound), StapelTone.Neutral))
                    }
                }
                val onBack = if (panes.showsBack) ({ navigator.back(); Unit }) else null
                val audio = LocalChatAudio.current
                val conversationAudio = remember(chat, audio, route.conversationId) {
                    audio.recordingWith(chat.recorder(audio.recorder, route.conversationId))
                }
                CompositionLocalProvider(
                    LocalChatViewerShown provides { viewerOpen = it },
                    LocalChatAudio provides conversationAudio,
                    LocalChatThreadCovered provides panes.covers(entry),
                ) {
                    screens.Thread(state, presenter::dispatch, onBack, snackbars)
                }
            }
        }
    }
}

/** The people picker in the list's place; back (the button or the platform's) returns to the list. */
@Composable
private fun ScreenScope.PeoplePicking(directory: ChatPeopleDirectory, account: Int, onDone: () -> Unit) {
    val panes by rememberUpdatedState(LocalPaneLayout.current)
    val presenter = rememberPresenter<PeoplePickerPresenter>(directory, key = "$account")
    // The presenter outlives the picker in the entry's store: a pick left behind must open nothing later.
    var left by remember { mutableStateOf(false) }
    val close = {
        left = true
        presenter.dispatch(PeoplePickerIntent.Leave)
        onDone()
    }
    val state by presenter.collectState()
    var opened by rememberSaveable { mutableStateOf<String?>(null) }
    NavBackInterceptor(enabled = true, onBack = close)
    DisableSwipeBack(true)
    presenter.CollectEffects { effect ->
        when (effect) {
            is PeoplePickerEffect.Opened -> if (!left) opened = effect.conversationId
        }
    }
    OnceInFront(opened) { conversationId ->
        opened = null
        close()
        openThread(navigator, panes, conversationId)
    }
    LocalChatScreens.current.PeoplePicker(state, presenter::dispatch, close)
}

/** A link to [userId]: opens the direct conversation, whose thread then takes this entry's place. */
@Composable
private fun ScreenScope.DirectOpening(userId: String, messageId: String?) {
    val panes = LocalPaneLayout.current
    val presenter = rememberPresenter<DirectOpenPresenter>(userId)
    val state by presenter.collectState()
    var opened by rememberSaveable { mutableStateOf<String?>(null) }
    presenter.CollectEffects { effect ->
        when (effect) {
            is DirectOpenEffect.Opened -> opened = effect.conversationId
        }
    }
    OnceInFront(opened) { conversationId ->
        opened = null
        navigator.replace(ChatRoute(conversationId, messageId = messageId), panes.twoPane)
    }
    val onBack: (() -> Unit)? = if (panes.showsBack) ({ navigator.back() }) else null
    LocalChatScreens.current.DirectOpen(state, presenter::dispatch, onBack)
}

/**
 * Calls [open] with [conversationId] as soon as this screen is in front: the server can answer while a dialog
 * covers it, and what it asks of the navigator then is dropped. [open] forgets the id.
 */
@Composable
private fun ScreenScope.OnceInFront(conversationId: String?, open: (String) -> Unit) {
    val stack by navigator.state.collectAsState()
    val twoPane = LocalPaneLayout.current.twoPane
    val latest by rememberUpdatedState(open)
    LaunchedEffect(conversationId, stack, twoPane) {
        if (conversationId != null && navigator.isInFront) latest(conversationId)
    }
}

/**
 * Tells [presenter] whether its thread is what the person sees: this entry is on top of its pane with
 * nothing over it (a screen still leaving is not), and the window has the focus. Leaving the composition
 * (another tab, a screen above) counts as off screen.
 */
@Composable
private fun ScreenScope.AnnounceOnScreen(presenter: ThreadPresenter, panes: PaneLayout) {
    val shown = panes.shows(entry) && LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(presenter, shown) { presenter.dispatch(ThreadIntent.OnScreen(shown)) }
    DisposableEffect(presenter) { onDispose { presenter.dispatch(ThreadIntent.OnScreen(false)) } }
}

/** Whether [entry] is the topmost screen of the layout (true outside a navigation host, where nothing can cover it). */
internal fun PaneLayout.shows(entry: StackEntry): Boolean {
    val top = above.lastOrNull() ?: detail.lastOrNull() ?: list.lastOrNull() ?: return true
    return top.uid == entry.uid
}

/** Whether a screen of the host (a dialog, a sheet) lies over the thread. Internal: the binding tells the screen. */
internal val LocalChatThreadCovered: ProvidableCompositionLocal<Boolean> = compositionLocalOf { false }

/** Whether a dialog, a sheet or a cover lies over [entry]. Another pane beside it does not cover it, nor is an entry that left covered. */
internal fun PaneLayout.covers(entry: StackEntry): Boolean {
    val at = above.indexOfFirst { it.uid == entry.uid }
    if (at >= 0) return at < above.lastIndex
    return above.isNotEmpty() && (list + detail).any { it.uid == entry.uid }
}

/** The conversation open in the detail pane beside the list, or null (a phone, or nothing open). */
internal fun openBeside(panes: PaneLayout): String? = (panes.selected?.route as? ChatRoute)?.conversationId

/**
 * Opens [conversationId]'s thread from the list. In two panes the thread replaces whatever the detail
 * pane holds, as one fresh entry in one step (`Navigator.replace`; back from it returns to the list, not
 * to the previous conversation); the conversation already open alone is left as it is. On a phone the
 * list is not visible under a thread, so this is a plain push.
 */
internal fun openThread(navigator: Navigator, panes: PaneLayout, conversationId: String) {
    if (panes.twoPane) {
        if (openBeside(panes) == conversationId && panes.detail.size == 1) return
        navigator.replace(ChatRoute(conversationId), twoPane = true)
    } else {
        navigator.navigate(ChatRoute(conversationId))
    }
}
