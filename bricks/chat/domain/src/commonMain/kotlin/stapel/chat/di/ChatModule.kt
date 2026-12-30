package stapel.chat.di

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import org.koin.core.module.Module
import org.koin.dsl.module
import stapel.audio.AccountAudioStorage
import stapel.audio.AudioStorage
import stapel.cache.ManagedStapelCache
import stapel.chat.ChatConfig
import stapel.chat.ChatDependencies
import stapel.chat.StapelChat
import stapel.chat.api.ChatApi
import stapel.chat.api.ChatApiClient
import stapel.chat.people.ChatPeopleDirectory
import stapel.chat.presentation.ConversationListPresenter
import stapel.chat.presentation.DirectOpenPresenter
import stapel.chat.presentation.PeoplePickerPresenter
import stapel.chat.presentation.ThreadPresenter
import stapel.chat.upload.ChatUploadsFactory
import stapel.config.StapelEnvironment
import stapel.di.StapelQualifiers
import stapel.mvi.PresenterContext
import stapel.network.ActiveWorkspace
import stapel.realtime.RealtimeClient
import stapel.runtime.AppLifecycle
import stapel.runtime.Connectivity
import stapel.runtime.IdGenerator
import stapel.session.LogoutHook
import stapel.session.SessionEnd
import stapel.session.SessionManager
import stapel.session.SessionState
import stapel.wire.ActiveAccount
import stapel.wire.ApiTransport
import stapel.wire.MediaUploader
import kotlin.concurrent.Volatile
import kotlin.time.Clock
import kotlin.time.Duration
import stapel.di.contribute
import stapel.di.requiresSession

/**
 * The chat library's Koin module: [ChatApi] on the authenticated [ApiTransport], [StapelChat] (socket URLs
 * beside the environment's `chat` endpoint, the viewer read from the [SessionManager]) and the presenters
 * as factories taking a [PresenterContext] ([ThreadPresenter] also takes the conversation id,
 * [DirectOpenPresenter] the person's id, [PeoplePickerPresenter] the app's [ChatPeopleDirectory]).
 *
 * The composer's pictures: a bound [ChatUploadsFactory] wins; else, when a [MediaUploader] is bound
 * (stapel-cdn's `cdnModule()`), [ChatUploadsFactory.over] it; else pictures cannot be attached.
 * Voice messages are uploaded through the bound [MediaUploader] (`MediaPurpose.Audio`); without one they
 * cannot be sent.
 *
 * [sendPictures] and [sendVoice] switch the sending off whatever is bound ([ChatConfig.sendPictures],
 * [ChatConfig.sendVoice]); what others send is still shown and played. [attachmentRetryLimit] is
 * [ChatConfig.attachmentRetryLimit].
 *
 * A sign-out deletes the account's recordings and drafts as the cache deletes its unsent messages; where the messages
 * are kept ([SessionManager.keepsUnsent]) so are the recordings. Drafts live in memory and end with the session.
 *
 * Never binds the cache to the session: the app (or the auth brick) does that once. Needs
 * `runtimeModule()`, `networkModule()`, `sessionModule()`, `realtimeModule()` and a [ManagedStapelCache].
 */
public fun chatModule(
    pageSize: Int = 50,
    sendPictures: Boolean = true,
    sendVoice: Boolean = true,
    attachmentRetryLimit: Duration = ChatConfig.DefaultAttachmentRetryLimit,
): Module = module {
    single<ChatApi> { ChatApiClient(get<ApiTransport>()) }
    requiresSession("stapel-chat")
    single {
        val sessions: StateFlow<SessionState> = get<SessionManager>().state
        val environment = get<StapelEnvironment>()
        val chat = StapelChat(
            ChatDependencies(
                api = get(),
                cache = get<ManagedStapelCache>(),
                realtime = get<RealtimeClient>(),
                scope = get<CoroutineScope>(StapelQualifiers.AppScope),
                clock = get<Clock>(),
                ids = get<IdGenerator>(),
                media = getOrNull<MediaUploader>(),
                recordings = getOrNull<AudioStorage>(),
                lifecycle = getOrNull<AppLifecycle>(),
                connectivity = getOrNull<Connectivity>(),
            ),
            ChatConfig(
                socketBaseUrl = { environment.endpoint("chat").baseUrl },
                viewer = { sessions.value.accountId() },
                pageSize = pageSize,
                workspace = { getOrNull<ActiveWorkspace>()?.current() },
                viewerChanges = sessions,
                sendPictures = sendPictures,
                sendVoice = sendVoice,
                attachmentRetryLimit = attachmentRetryLimit,
            ),
        )
        chat.also { get<BuiltChat>().chat = it }
    }
    single { BuiltChat() }
    contribute<LogoutHook>("chat.unsent") {
        object : LogoutHook {
            override suspend fun onSessionEnd(cause: SessionEnd) {
                // Resolved when a session ends: the session manager itself asks for the hooks.
                val session = get<SessionManager>()
                // Still published while the hooks run.
                val account = session.state.value.accountId()
                if (account != null && !session.keepsUnsent(cause)) onUnsentDiscarded(account)
            }

            override suspend fun onUnsentDiscarded(accountId: String) {
                get<BuiltChat>().chat?.forgetUnsent(accountId)
                (getOrNull<AudioStorage>() as? AccountAudioStorage)?.clear(accountId)
            }
        }
    }
    factory { (ctx: PresenterContext) -> ConversationListPresenter(get(), ctx) }
    factory { (ctx: PresenterContext, conversationId: String) ->
        val uploads = getOrNull<ChatUploadsFactory>()
            ?: getOrNull<MediaUploader>()?.let { ChatUploadsFactory.over(it, get<ActiveAccount>()) }
        ThreadPresenter(get(), conversationId, ctx, uploads)
    }
    factory { (ctx: PresenterContext, userId: String) -> DirectOpenPresenter(get(), userId, ctx) }
    factory { (ctx: PresenterContext, directory: ChatPeopleDirectory) -> PeoplePickerPresenter(get(), directory, ctx) }
}

/** The chat, once something asked for it: a session that ends without any builds none. */
private class BuiltChat {
    @Volatile
    var chat: StapelChat? = null
}

private fun SessionState.accountId(): String? = when (this) {
    is SessionState.Authenticated -> accountId
    is SessionState.Anonymous -> accountId
    else -> null
}
