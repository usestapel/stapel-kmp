package stapel.chat.people

import stapel.image.StapelImage
import stapel.result.StapelError

/**
 * A person someone can start a direct conversation with, as a directory names them.
 *
 * @property userId the account id ([stapel.chat.StapelChat.openDirect] takes it).
 * @property name the display name.
 * @property subtitle a short line under the name (a role, a handle), or null.
 * @property avatar their picture, or null (initials are drawn).
 */
public data class ChatContact(
    val userId: String,
    val name: String,
    val subtitle: String? = null,
    val avatar: StapelImage? = null,
)

/** What a [ChatPeopleDirectory] answers. */
public sealed interface ChatPeopleAnswer {
    /**
     * People that match, in the order to show them.
     *
     * @property people this page; empty with no [next] = nobody (more) matches.
     * @property next the cursor of the following page, passed back as it is; null = this is the last page.
     */
    public data class Page(val people: List<ChatContact>, val next: String? = null) : ChatPeopleAnswer

    /** The viewer may not look people up here; the picker says so and offers no retry. */
    public data object NoPermission : ChatPeopleAnswer

    /**
     * The lookup failed; the picker shows the error and offers to try again.
     *
     * @property error what went wrong.
     */
    public data class Failed(val error: StapelError) : ChatPeopleAnswer
}

/**
 * Where the people picker finds people. The chat backend knows user ids only and lists nobody, so the app
 * answers from whatever owns people (a profiles library, a company directory).
 *
 * The contract of [find]:
 * - `query` is trimmed; an empty one asks for the people to show before anything is typed.
 * - `cursor` is null for the first page, then the previous page's [ChatPeopleAnswer.Page.next] of the same
 *   query, unchanged. A cursor is never reused with another query.
 * - The call is suspending and cancellable. A new query cancels the call of the previous one; an
 *   implementation lets the cancellation through (it does not catch `CancellationException`). An answer
 *   that still arrives for a superseded query is ignored.
 * - Failures are returned, not thrown.
 * - The viewer and repeated people may be in a page: the picker leaves them out.
 */
public fun interface ChatPeopleDirectory {
    /** The page of people matching [query] that starts at [cursor]. */
    public suspend fun find(query: String, cursor: String?): ChatPeopleAnswer
}
