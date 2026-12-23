package stapel.chat.presentation

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import stapel.chat.ConversationFilter
import stapel.chat.StapelChat
import stapel.chat.api.model.ChatCapabilitiesResponseChatKindsItem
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
 * @property filter the server-side narrowing in force ([ConversationFilter.None] = the whole list).
 * @property hasMore the server has more rows after the ones held (ask [ConversationListIntent.LoadMore]).
 * @property loadingMore the next page is being loaded.
 * @property canStartDirect the server has direct conversations: a screen with a people directory offers to
 *   start one. False until that is known.
 */
public data class ConversationListState(
    val conversations: List<ConversationResponse> = emptyList(),
    val loading: Boolean = true,
    val error: StapelError? = null,
    val realtime: RealtimeState = RealtimeState(),
    val viewer: String? = null,
    val filter: ConversationFilter = ConversationFilter.None,
    val hasMore: Boolean = false,
    val loadingMore: Boolean = false,
    val canStartDirect: Boolean = false,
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

    /** "New message" was asked for: choose a person to write to. */
    public data object ChoosePerson : ConversationListIntent

    /** The end of the held rows is near: append the next page when there is one. */
    public data object LoadMore : ConversationListIntent

    /** Narrow the list with the server's own filters (pinned, membership, unread, search). */
    public data class SetFilter(
        /** The filter; [ConversationFilter.None] clears it. */
        val filter: ConversationFilter,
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

    /** Show the people picker. */
    public data object ShowPeople : ConversationListEffect
}

/**
 * The conversation list: the cached page(s), live through the inbox stream (started here and by every
 * [ConversationListIntent.Refresh] / [ConversationListIntent.Reconnect]). It follows [stapel.chat.ChatInbox.running]:
 * when the inbox stops (a sign-out, a membership that ended) the rows held are dropped and the state returns
 * to empty, even while this presenter outlives the screen in its store; the list loads again once the inbox
 * is started again (the list screen starts it whenever it is shown).
 */
@OptIn(ExperimentalCoroutinesApi::class)
public class ConversationListPresenter(
    private val chat: StapelChat,
    context: PresenterContext,
) : Presenter<ConversationListState, ConversationListIntent, ConversationListEffect>(ConversationListState(), context) {
    private val filter = MutableStateFlow(ConversationFilter.None)

    init {
        chat.inbox.start()
        launch {
            chat.inbox.running.flatMapLatest { running ->
                if (running) filter.flatMapLatest { chat.inbox.conversations(it) } else flowOf(null)
            }.collect { resource ->
                when (resource) {
                    null -> reduce { ConversationListState(loading = false, realtime = this.realtime, filter = this.filter) }
                    Resource.Loading -> reduce { copy(loading = conversations.isEmpty()) }
                    is Resource.Ready -> reduce { copy(conversations = resource.data, loading = false, error = null, viewer = chat.viewer) }
                    is Resource.Failed -> reduce { copy(loading = false, error = resource.error) }
                }
            }
        }
        launch {
            chat.inbox.running.flatMapLatest { running ->
                if (running) filter.flatMapLatest { chat.inbox.paging(it) } else emptyFlow()
            }.collect { paging -> reduce { copy(hasMore = paging.hasMore, loadingMore = paging.loading) } }
        }
        launch {
            chat.inbox.running.flatMapLatest { running -> if (running) chat.capabilities else flowOf(null) }.collect { resource ->
                val kinds = (resource as? Resource.Ready)?.data?.chatKinds
                if (kinds != null || resource == null) {
                    reduce { copy(canStartDirect = kinds?.contains(ChatCapabilitiesResponseChatKindsItem.Direct) == true) }
                }
            }
        }
        launch { chat.realtimeState.collect { realtime -> reduce { copy(realtime = realtime) } } }
    }

    override suspend fun handle(intent: ConversationListIntent) {
        when (intent) {
            ConversationListIntent.Refresh -> {
                chat.inbox.start()
                chat.inbox.refresh()
            }
            is ConversationListIntent.Open -> emit(ConversationListEffect.OpenConversation(intent.conversationId))
            ConversationListIntent.ChoosePerson -> emit(ConversationListEffect.ShowPeople)
            ConversationListIntent.Reconnect -> {
                chat.inbox.start()
                chat.reconnect()
            }
            ConversationListIntent.LoadMore -> chat.inbox.loadMore(filter.value)
            is ConversationListIntent.SetFilter -> {
                reduce { copy(filter = intent.filter) }
                filter.value = intent.filter
            }
        }
    }
}
