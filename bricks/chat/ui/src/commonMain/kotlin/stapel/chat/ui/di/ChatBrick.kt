package stapel.chat.ui.di

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import org.koin.core.module.Module
import stapel.app.di.BrickContext
import stapel.app.di.StapelBrick
import stapel.chat.StapelChat
import stapel.chat.di.chatModule
import stapel.chat.ui.ChatConversations
import stapel.chat.ui.ChatPeople
import stapel.chat.ui.ChatPresenterFactory
import stapel.chat.ui.ChatScreens
import stapel.chat.ui.ChatThreadSlots
import stapel.chat.ui.ChatUiBundle
import stapel.chat.ui.DefaultChatScreens
import stapel.chat.ui.LocalChatPeople
import stapel.chat.ui.LocalChatScreens
import stapel.chat.ui.LocalChatThreadSlots
import stapel.chat.ui.ProvideChatClock
import stapel.chat.ui.chatErrorCatalogs
import stapel.chat.ui.chatNavContribution
import stapel.chat.ui.generated.StapelBuildInfo
import stapel.i18n.I18nBundle
import stapel.mvi.compose.PresenterFactory
import stapel.navigation.compose.NavContribution
import stapel.realtime.RealtimeConfig
import stapel.realtime.di.realtimeModule
import stapel.result.text.ErrorCatalog
import stapel.runtime.TimeZoneProvider
import kotlin.time.Clock

/**
 * The chat brick, for `stapelApp { bricks(AuthBrick(), ChatBrick()) }`: [chatModule] (and the realtime
 * client it runs on, unless the app installs its own), the `chat.conversations` destination bound to
 * the app's [StapelChat], the chat strings and error texts, and the chat presenters. It owns no
 * session: install it with a sign-in owner (the auth brick).
 *
 * @param people names the participants (the chat backend knows ids only); without one every name is
 *   "Name unavailable".
 * @param slots what the thread leaves to the app (attach and voice buttons, other attachments, a
 *   picture viewer, system line words).
 * @param realtime the realtime client's tuning; null when the app installs `realtimeModule()` itself.
 * @param pageSize messages per history page.
 * @param screens the screen table (replace single screens by delegation to [DefaultChatScreens]).
 */
public class ChatBrick(
    private val people: ChatPeople = ChatPeople.None,
    private val slots: ChatThreadSlots = ChatThreadSlots.None,
    private val realtime: RealtimeConfig? = RealtimeConfig(),
    private val pageSize: Int = 50,
    private val screens: ChatScreens = DefaultChatScreens,
) : StapelBrick {
    /** `chat`, the backend library key. */
    override val key: String = "chat"

    /** [ChatUiBundle] (en, ru). */
    override val strings: List<I18nBundle> = listOf(ChatUiBundle)

    /** The contract's English texts ([chatErrorCatalogs]). */
    override val errorCatalogs: List<ErrorCatalog> = chatErrorCatalogs()

    /** `realtimeModule(realtime)` (unless null) and `chatModule(pageSize)`. */
    override fun modules(): List<Module> = listOfNotNull(realtime?.let { realtimeModule(it) }, chatModule(pageSize))

    /** `chat.conversations` over the app's [StapelChat], drawn through [screens]. */
    override fun navigation(context: BrickContext): NavContribution = chatNavContribution(StapelBuildInfo.VERSION) { route ->
        val chat = remember(context) { context.koin.get<StapelChat>() }
        val clock = remember(context) { context.koin.get<Clock>() }
        val zones = remember(context) { context.koin.get<TimeZoneProvider>() }
        CompositionLocalProvider(LocalChatScreens provides screens, LocalChatPeople provides people, LocalChatThreadSlots provides slots) {
            ProvideChatClock(clock, zones) { ChatConversations(chat, route) }
        }
    }

    /** [ChatPresenterFactory] over the app's [StapelChat], chained before [next]. */
    override fun presenters(context: BrickContext, next: PresenterFactory): PresenterFactory =
        ChatPresenterFactory(context.koin.get<StapelChat>(), next)
}
