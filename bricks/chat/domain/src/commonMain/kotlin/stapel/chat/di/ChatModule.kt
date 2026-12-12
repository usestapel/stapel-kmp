package stapel.chat.di

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import org.koin.core.module.Module
import org.koin.dsl.module
import stapel.audio.AudioStorage
import stapel.cache.ManagedStapelCache
import stapel.chat.ChatConfig
import stapel.chat.ChatDependencies
import stapel.chat.StapelChat
import stapel.chat.api.ChatApi
import stapel.chat.api.ChatApiClient
import stapel.chat.presentation.ConversationListPresenter
import stapel.chat.presentation.ThreadPresenter
import stapel.chat.upload.ChatUploadsFactory
import stapel.chat.upload.MediaUploaderQueue
import stapel.config.StapelEnvironment
import stapel.di.StapelQualifiers
import stapel.mvi.PresenterContext
import stapel.network.ActiveWorkspace
import stapel.realtime.RealtimeClient
import stapel.runtime.IdGenerator
import stapel.session.SessionManager
import stapel.session.SessionState
import stapel.wire.ApiTransport
import stapel.wire.MediaUploader
import kotlin.time.Clock
import stapel.di.requiresSession

/**
 * The chat library's Koin module: [ChatApi] on the authenticated [ApiTransport], [StapelChat] (socket URLs
 * beside the environment's `chat` endpoint, the viewer read from the [SessionManager]) and both presenters
 * as factories taking a [PresenterContext] ([ThreadPresenter] also takes the conversation id).
 *
 * The composer's pictures: a bound [ChatUploadsFactory] wins; else, when a [MediaUploader] is bound
 * (stapel-cdn's `cdnModule()`), a [MediaUploaderQueue] over it; else pictures cannot be attached.
 * Voice messages are uploaded through the bound [MediaUploader] (`MediaPurpose.Audio`); without one they
 * cannot be sent.
 *
 * Never binds the cache to the session: the app (or the auth brick) does that once. Needs
 * `runtimeModule()`, `networkModule()`, `sessionModule()`, `realtimeModule()` and a [ManagedStapelCache].
 */
public fun chatModule(pageSize: Int = 50): Module = module {
    single<ChatApi> { ChatApiClient(get<ApiTransport>()) }
    requiresSession("stapel-chat")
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
                media = getOrNull<MediaUploader>(),
                recordings = getOrNull<AudioStorage>(),
            ),
            ChatConfig(
                socketBaseUrl = { environment.endpoint("chat").baseUrl },
                viewer = { sessions.value.accountId() },
                pageSize = pageSize,
                workspace = { getOrNull<ActiveWorkspace>()?.current() },
            ),
        )
    }
    factory { (ctx: PresenterContext) -> ConversationListPresenter(get(), ctx) }
    factory { (ctx: PresenterContext, conversationId: String) ->
        val uploads = getOrNull<ChatUploadsFactory>()
            ?: getOrNull<MediaUploader>()?.let { uploader -> ChatUploadsFactory { scope -> MediaUploaderQueue(uploader, scope) } }
        ThreadPresenter(get(), conversationId, ctx, uploads)
    }
}

private fun SessionState.accountId(): String? = when (this) {
    is SessionState.Authenticated -> accountId
    is SessionState.Anonymous -> accountId
    else -> null
}
