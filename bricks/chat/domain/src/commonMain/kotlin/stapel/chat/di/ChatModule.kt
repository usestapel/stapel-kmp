package stapel.chat.di

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import org.koin.core.module.Module
import org.koin.dsl.module
import stapel.cache.ManagedStapelCache
import stapel.chat.ChatConfig
import stapel.chat.ChatDependencies
import stapel.chat.StapelChat
import stapel.chat.api.ChatApi
import stapel.chat.api.ChatApiClient
import stapel.chat.presentation.ConversationListPresenter
import stapel.chat.presentation.ThreadPresenter
import stapel.config.StapelEnvironment
import stapel.di.StapelQualifiers
import stapel.mvi.PresenterContext
import stapel.realtime.RealtimeClient
import stapel.runtime.IdGenerator
import stapel.session.SessionManager
import stapel.session.SessionState
import stapel.wire.ApiTransport
import kotlin.time.Clock

/**
 * The chat library's Koin module: [ChatApi] on the authenticated [ApiTransport], [StapelChat] (socket URLs
 * beside the environment's `chat` endpoint, the viewer read from the [SessionManager]) and both presenters
 * as factories taking a [PresenterContext] ([ThreadPresenter] also takes the conversation id).
 *
 * Never binds the cache to the session: the app (or the auth brick) does that once. Needs
 * `runtimeModule()`, `networkModule()`, `sessionModule()`, `realtimeModule()` and a [ManagedStapelCache].
 */
public fun chatModule(pageSize: Int = 50): Module = module {
    single<ChatApi> { ChatApiClient(get<ApiTransport>()) }
    single {
        val sessions: StateFlow<SessionState> = get<SessionManager>().state
        val environment = get<StapelEnvironment>()
        StapelChat(
            ChatDependencies(
                api = get(),
                cache = get<ManagedStapelCache>(),
                realtime = get<RealtimeClient>(),
                scope = get<CoroutineScope>(StapelQualifiers.AppScope),
                clock = get<Clock>(),
                ids = get<IdGenerator>(),
            ),
            ChatConfig(
                socketBaseUrl = { environment.endpoint("chat").baseUrl },
                viewer = { sessions.value.accountId() },
                pageSize = pageSize,
            ),
        )
    }
    factory { (ctx: PresenterContext) -> ConversationListPresenter(get(), ctx) }
    factory { (ctx: PresenterContext, conversationId: String) -> ThreadPresenter(get(), conversationId, ctx) }
}

private fun SessionState.accountId(): String? = when (this) {
    is SessionState.Authenticated -> accountId
    is SessionState.Anonymous -> accountId
    else -> null
}
