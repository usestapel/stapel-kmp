package stapel.chat.presentation

import stapel.chat.StapelChat
import stapel.chat.api.model.ConversationResponse
import stapel.mvi.Presenter
import stapel.mvi.PresenterContext
import stapel.realtime.RealtimeState
import stapel.result.StapelError
import stapel.result.state.Resource

/**
 * The conversation list screen's state.
 *
 * @property conversations the rows, newest activity first (the last held ones while a refresh runs).
 * @property loading the first load has not settled.
 * @property error the last failed load (rows stay shown when some were held).
 * @property realtime the transport's state: a list that cannot go live says so, it does not poll.
 * @property viewer the signed-in account id (who "you" are in a row's participants), or null.
 */
public data class ConversationListState(
    val conversations: List<ConversationResponse> = emptyList(),
    val loading: Boolean = true,
    val error: StapelError? = null,
    val realtime: RealtimeState = RealtimeState(),
    val viewer: String? = null,
)

/** What the conversation list screen can ask. */
public sealed interface ConversationListIntent {
    /** Pull to refresh. */
    public data object Refresh : ConversationListIntent

    /** A row was tapped. */
    public data class Open(
        /** The conversation id. */
        val conversationId: String,
    ) : ConversationListIntent

    /** The "reconnect" action beside a refused or degraded indicator. */
    public data object Reconnect : ConversationListIntent
}

/** One-shot outcomes for the conversation list screen. */
public sealed interface ConversationListEffect {
    /** Open the thread of [conversationId] (the UI decides how). */
    public data class OpenConversation(
        /** The conversation id. */
        val conversationId: String,
    ) : ConversationListEffect
}

/** The conversation list: the cached page, live through the inbox stream (started here). */
public class ConversationListPresenter(
    private val chat: StapelChat,
    context: PresenterContext,
) : Presenter<ConversationListState, ConversationListIntent, ConversationListEffect>(ConversationListState(), context) {
    init {
        chat.inbox.start()
        launch {
            chat.inbox.conversations.collect { resource ->
                when (resource) {
                    Resource.Loading -> reduce { copy(loading = conversations.isEmpty()) }
                    is Resource.Ready -> reduce { copy(conversations = resource.data, loading = false, error = null, viewer = chat.viewer) }
                    is Resource.Failed -> reduce { copy(loading = false, error = resource.error) }
                }
            }
        }
        launch { chat.realtimeState.collect { realtime -> reduce { copy(realtime = realtime) } } }
    }

    override suspend fun handle(intent: ConversationListIntent) {
        when (intent) {
            ConversationListIntent.Refresh -> chat.inbox.refresh()
            is ConversationListIntent.Open -> emit(ConversationListEffect.OpenConversation(intent.conversationId))
            ConversationListIntent.Reconnect -> chat.reconnect()
        }
    }
}
