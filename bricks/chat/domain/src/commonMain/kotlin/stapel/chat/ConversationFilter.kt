package stapel.chat

import stapel.chat.api.ChatApi
import stapel.chat.api.model.ListConversationsMembership
import stapel.chat.api.model.PaginatedConversationResponseList
import stapel.chat.api.error.ListConversationsError
import stapel.result.StapelResult
import stapel.result.map

/**
 * The server's own narrowing of the conversation list (`GET /conversations`); every field is a query
 * parameter of that operation and null means "no filter on it".
 *
 * @property pinned `true`: only pinned rooms; `false`: only unpinned.
 * @property membership [ListConversationsMembership.Scope]: only rooms; [ListConversationsMembership.Explicit]: only participant threads.
 * @property unread `true`: only conversations with unread messages.
 * @property search a case-insensitive substring over the row's counterpart name, subject title and last line;
 *   blank is no search.
 */
public data class ConversationFilter(
    val pinned: Boolean? = null,
    val membership: ListConversationsMembership? = null,
    val unread: Boolean? = null,
    val search: String? = null,
) {
    /** True when nothing narrows the list. */
    internal val isEmpty: Boolean get() = pinned == null && membership == null && unread != true && search.isNullOrBlank()

    /** The cache path segment of this filter's first page ("all" for none); stable across runs. */
    internal val storageSegment: String
        get() = if (isEmpty) {
            "all"
        } else {
            listOf(
                "p=${pinned ?: ""}", "m=${membership?.wire ?: ""}", "u=${if (unread == true) "1" else ""}", "q=${search?.trim().orEmpty()}",
            ).joinToString("&")
        }

    /** The unfiltered list. */
    public companion object {
        /** No filter. */
        public val None: ConversationFilter = ConversationFilter()
    }
}

/**
 * Paging of one inbox list.
 *
 * @property hasMore the server has rows after the ones held.
 * @property loading a load of the next page is running.
 */
public data class InboxPaging(val hasMore: Boolean = false, val loading: Boolean = false)

internal class InboxPage(val items: List<stapel.chat.api.model.ConversationResponse>, val next: String?)

internal suspend fun ChatApi.listPage(filter: ConversationFilter, limit: Int, anchor: String?): StapelResult<InboxPage, ListConversationsError> =
    listConversations(
        anchor = anchor,
        limit = limit,
        membership = filter.membership,
        pinned = filter.pinned,
        search = filter.search?.takeIf { it.isNotBlank() },
        unread = filter.unread.takeIf { it == true },
    ).map { InboxPage(it.items, it.nextAnchor.takeIf { _ -> it.hasNext }) }
