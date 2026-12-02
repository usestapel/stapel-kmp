package stapel.chat.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import kotlinx.datetime.TimeZone
import stapel.chat.StapelChat
import stapel.chat.presentation.ConversationListEffect
import stapel.chat.presentation.ConversationListPresenter
import stapel.chat.presentation.ThreadEffect
import stapel.chat.presentation.ThreadPresenter
import stapel.result.text.LocaleTag
import stapel.mvi.Presenter
import stapel.mvi.PresenterContext
import stapel.mvi.compose.LocalPresenterFactory
import stapel.mvi.compose.PresenterFactory
import stapel.mvi.compose.CollectEffects
import stapel.mvi.compose.collectState
import stapel.mvi.compose.rememberPresenter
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
 * [next]. [ThreadPresenter] takes the conversation id as its one argument.
 */
public class ChatPresenterFactory(private val chat: StapelChat, private val next: PresenterFactory? = null) : PresenterFactory {
    /** The chat presenter of [type], or [next]'s for any other type. */
    @Suppress("UNCHECKED_CAST")
    override fun <P : Presenter<*, *, *>> create(type: KClass<P>, context: PresenterContext, args: List<Any?>): P = when (type) {
        ConversationListPresenter::class -> ConversationListPresenter(chat, context)
        ThreadPresenter::class -> ThreadPresenter(chat, args[0] as String, context)
        else -> next?.create(type, context, args) ?: error("ChatPresenterFactory cannot create ${type.simpleName}")
    } as P
}

/** Provides a [ChatPresenterFactory] over [chat] (chained to the factory already provided) to [content]. */
@Composable
public fun ProvideChatPresenters(chat: StapelChat, content: @Composable () -> Unit) {
    val outer = LocalPresenterFactory.current
    val factory = remember(chat, outer) { ChatPresenterFactory(chat, outer) }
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
 * opens its thread as a new entry; back returns to the list. Failed edits and deletes are reported in
 * the thread's snackbar with the error's text.
 */
@Composable
public fun ScreenScope.ChatConversations(chat: StapelChat, route: ChatRoute) {
    ProvideChatPresenters(chat) {
        val screens = LocalChatScreens.current
        val id = route.conversationId
        if (id == null) {
            val presenter = rememberPresenter<ConversationListPresenter>()
            val state by presenter.collectState()
            presenter.CollectEffects { effect ->
                when (effect) {
                    is ConversationListEffect.OpenConversation -> navigator.navigate(ChatRoute(effect.conversationId))
                }
            }
            screens.ConversationList(state, presenter::dispatch)
        } else {
            key(id) {
                val presenter = rememberPresenter<ThreadPresenter>(id)
                val state by presenter.collectState()
                val snackbars = remember { StapelSnackbarHostState() }
                val strings = LocalStapelStrings.current
                val errors = LocalStapelErrorText.current
                presenter.CollectEffects { effect ->
                    when (effect) {
                        is ThreadEffect.Failed -> {
                            val text = errors.describe(effect.error, LocaleTag(strings.locale.value)).message
                            snackbars.show(SnackbarSpec(text, StapelTone.Error))
                        }
                    }
                }
                screens.Thread(state, presenter::dispatch, { if (!navigator.back()) navigator.navigate(ChatRoute()) }, snackbars)
            }
        }
    }
}
