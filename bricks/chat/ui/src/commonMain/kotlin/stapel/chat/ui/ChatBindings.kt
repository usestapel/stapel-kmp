package stapel.chat.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import kotlinx.datetime.TimeZone
import stapel.chat.StapelChat
import stapel.chat.presentation.ConversationListEffect
import stapel.chat.presentation.ConversationListPresenter
import stapel.chat.presentation.ThreadEffect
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
import stapel.navigation.compose.DisableSwipeBack
import stapel.navigation.compose.LocalPaneLayout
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
 * composer's picture queue (null = pictures cannot be attached).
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
 * `chat.conversations` bound to [chat]: the list, or the thread of [route]'s conversation. A tapped row
 * opens its thread as a new entry drilled from the list, so the host's two-pane split puts it in the
 * detail pane beside the list (tablet and up) or over the list (phone); opening another conversation
 * beside the list replaces the open thread instead of stacking it. The list highlights the thread open
 * beside it; the thread shows a back arrow by the pane rule (none as the first screen of the detail
 * pane), and the host's swipe back is off while its picture viewer is open. Failed edits and deletes
 * are reported in the thread's snackbar with the error's text; while one shows, the permissions layer
 * ([ChatAudio.permissions]) holds its prompts back. [uploads] is the composer's picture queue
 * (null = pictures cannot be attached).
 */
@Composable
public fun ScreenScope.ChatConversations(chat: StapelChat, route: ChatRoute, uploads: ChatUploadsFactory? = null) {
    ProvideChatPresenters(chat, uploads) {
        val screens = LocalChatScreens.current
        val panes = LocalPaneLayout.current
        val currentPanes by rememberUpdatedState(panes)
        val id = route.conversationId
        if (id == null) {
            val presenter = rememberPresenter<ConversationListPresenter>()
            // A presenter kept in its store across a stopped inbox (a session or membership that ended) loads
            // again once the list is shown: showing the list starts the inbox (idempotent).
            LaunchedEffect(chat) { chat.inbox.start() }
            val state by presenter.collectState()
            presenter.CollectEffects { effect ->
                when (effect) {
                    is ConversationListEffect.OpenConversation -> openThread(navigator, currentPanes, effect.conversationId)
                }
            }
            screens.ConversationList(state, presenter::dispatch, openBeside(panes))
        } else {
            key(id) {
                val presenter = rememberPresenter<ThreadPresenter>(id)
                val state by presenter.collectState()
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
                            val text = errors.describe(effect.error, LocaleTag(strings.locale.value)).message
                            snackbars.show(SnackbarSpec(text, StapelTone.Error))
                        }
                    }
                }
                val onBack = if (panes.showsBack) ({ navigator.back(); Unit }) else null
                CompositionLocalProvider(LocalChatViewerShown provides { viewerOpen = it }) {
                    screens.Thread(state, presenter::dispatch, onBack, snackbars)
                }
            }
        }
    }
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
